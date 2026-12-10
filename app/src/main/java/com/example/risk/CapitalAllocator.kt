package com.example.risk

import com.example.core.ActivePosition
import com.example.core.CapitalSnapshot
import com.example.core.EngineConfig
import com.example.core.EngineType
import com.example.core.HyperliquidAssetMeta
import com.example.core.MarketRegime
import com.example.core.OrderProposal
import com.example.core.OrderSide

data class MultiAssetCandidate(
    val proposal: OrderProposal,
    val assetMeta: HyperliquidAssetMeta,
    val regime: MarketRegime,
    val atrPercent1h: Double
)

data class AllocationDecision(
    val approved: Boolean,
    val proposal: OrderProposal,
    val assetMeta: HyperliquidAssetMeta,
    val sizing: SizingResult? = null,
    val cancelConflictingGridSide: OrderSide? = null,
    val rejectionReason: String? = null
)

/**
 * Layer 4: Multi-Asset Capital Allocator, Circuit Breaker Enforcer & Conflict Arbitrator.
 * - Global Cap: MAX 4 simultaneous open positions across the entire account.
 * - Per-Token Cap: MAX 1 active position per token (strict anti-duplication) + 10m cooldown.
 * - Priority Queue: When signals exceed available slots, ranks by
 *   ((Signal Confidence * 0.55) + (P90 Percentile Score * 0.45)) * Historical Engine Profit Factor.
 * - Budget: 20% Untouchable Reserve | 40% Liquidity | 25% Grid | 15% Latency.
 * - Circuit Breaker: enforces 4-hour lockouts on 3 consecutive losses or 2.5% daily drawdown.
 */
class CapitalAllocator {

    private val lastEntryTimestamps = HashMap<String, Long>()
    private var conflictsResolvedCount: Int = 0

    fun resetHistory() {
        lastEntryTimestamps.clear()
        conflictsResolvedCount = 0
    }

    fun computeCapitalSnapshot(
        config: EngineConfig,
        activePositions: List<ActivePosition>,
        atrPercent1h: Double,
        maxAssetLeverage: Int = 15
    ): CapitalSnapshot {
        val equity = config.totalEquityUsd.coerceAtLeast(100.0)
        val reserve = equity * RESERVE_PCT
        val liqMax = equity * LIQUIDITY_MAX_PCT
        val gridMax = equity * GRID_MAX_PCT
        val latMax = equity * LATENCY_MAX_PCT

        val liqUsed = activePositions.filter { it.engine == EngineType.LIQUIDITY }.sumOf { it.marginAllocatedUsd }
        val gridUsed = activePositions.filter { it.engine == EngineType.GRID }.sumOf { it.marginAllocatedUsd }
        val latUsed = activePositions.filter { it.engine == EngineType.LATENCY }.sumOf { it.marginAllocatedUsd }

        val lev = SizingCalculator.calculateAdaptiveLeverage(atrPercent1h).coerceAtMost(maxAssetLeverage.coerceAtLeast(1))
        val riskUsd = equity * (config.riskPerTradePct / 100.0)

        return CapitalSnapshot(
            totalEquityUsd = equity,
            reserveUsd = reserve,
            liquidityUsedUsd = liqUsed,
            liquidityMaxUsd = liqMax,
            gridUsedUsd = gridUsed,
            gridMaxUsd = gridMax,
            latencyUsedUsd = latUsed,
            latencyMaxUsd = latMax,
            recommendedLeverage = lev,
            riskPerTradeUsd = riskUsd,
            activeConflictsResolved = conflictsResolvedCount
        )
    }

    /**
     * Backward-compatible single-asset entry point delegating to the Multi-Asset Arbitrator.
     */
    fun resolveAndAllocate(
        proposals: List<OrderProposal>,
        activePositions: List<ActivePosition>,
        regime: MarketRegime,
        config: EngineConfig,
        atrPercent1h: Double,
        assetMeta: HyperliquidAssetMeta,
        circuitBreaker: CircuitBreaker? = null,
        nowMs: Long = System.currentTimeMillis(),
        bypassAntiDup: Boolean = false
    ): List<AllocationDecision> {
        val candidates = proposals.map { p ->
            MultiAssetCandidate(
                proposal = p,
                assetMeta = assetMeta,
                regime = regime,
                atrPercent1h = atrPercent1h
            )
        }
        return resolveMultiAssetAllocations(
            candidates = candidates,
            activePositions = activePositions,
            config = config,
            engineProfitFactors = DEFAULT_PROFIT_FACTORS,
            circuitBreaker = circuitBreaker,
            nowMs = nowMs,
            bypassAntiDup = bypassAntiDup
        )
    }

    /**
     * Multi-Asset Arbitrator across the Top 10 Hyperliquid L1 Radar tokens.
     * Enforces max 4 simultaneous positions account-wide, max 1 active position per token,
     * and prioritizes highest (Score + P90) × Historical Engine Profit Factor when slots are scarce.
     */
    fun resolveMultiAssetAllocations(
        candidates: List<MultiAssetCandidate>,
        activePositions: List<ActivePosition>,
        config: EngineConfig,
        engineProfitFactors: Map<EngineType, Double> = DEFAULT_PROFIT_FACTORS,
        circuitBreaker: CircuitBreaker? = null,
        nowMs: Long = System.currentTimeMillis(),
        bypassAntiDup: Boolean = false
    ): List<AllocationDecision> {
        if (candidates.isEmpty()) return emptyList()

        // Sort descending by composite multi-asset priority: (Confidence + P90 Score) * Historical Engine Profit Factor
        val sorted = candidates.sortedWith(
            compareByDescending<MultiAssetCandidate> { candidate ->
                computeCompositeRank(candidate.proposal, engineProfitFactors)
            }.thenBy { priorityRank(it.proposal.engine) }
        )

        val decisions = ArrayList<AllocationDecision>(sorted.size)
        val simulatedPositions = activePositions.toMutableList()
        val priority1DirectionByCoin = HashMap<String, OrderSide>()

        for (candidate in sorted) {
            val proposal = candidate.proposal
            val assetMeta = candidate.assetMeta
            val coinKey = proposal.coin.uppercase()

            // 0. Global Simultaneous Positions Cap (Max 4 positions account-wide)
            if (simulatedPositions.size >= MAX_SIMULTANEOUS_POSITIONS) {
                decisions.add(
                    AllocationDecision(
                        approved = false,
                        proposal = proposal,
                        assetMeta = assetMeta,
                        rejectionReason = "Tope global alcanzado: máximo $MAX_SIMULTANEOUS_POSITIONS posiciones simultáneas"
                    )
                )
                continue
            }

            // 1. Per-Token Anti-Duplication Cap (Max 1 active position per token)
            if (simulatedPositions.any { it.coin.equals(coinKey, ignoreCase = true) }) {
                conflictsResolvedCount++
                decisions.add(
                    AllocationDecision(
                        approved = false,
                        proposal = proposal,
                        assetMeta = assetMeta,
                        rejectionReason = "Anti-Duplicación: $coinKey ya tiene una posición activa (máx 1 por token)"
                    )
                )
                continue
            }

            // 2. Circuit Breaker Check (4-hour lockout per engine or 2.5% global daily drawdown)
            if (circuitBreaker != null && circuitBreaker.isBlocked(proposal.engine, nowMs)) {
                val mins = circuitBreaker.state.value.remainingMinutes(proposal.engine, nowMs)
                decisions.add(
                    AllocationDecision(
                        approved = false,
                        proposal = proposal,
                        assetMeta = assetMeta,
                        rejectionReason = "Circuit Breaker 4h activo para ${proposal.engine.label} (${mins}m restantes)"
                    )
                )
                continue
            }

            // 3. Conflict against Priority 1 signal on the same token in the same cycle
            val p1Dir = priority1DirectionByCoin[coinKey]
            if (proposal.engine == EngineType.GRID && p1Dir != null && p1Dir != proposal.side) {
                conflictsResolvedCount++
                decisions.add(
                    AllocationDecision(
                        approved = false,
                        proposal = proposal,
                        assetMeta = assetMeta,
                        rejectionReason = "Conflicto resuelto en $coinKey: Prioridad 1 disparó ${p1Dir.label} (Grilla ${proposal.side.label} bloqueada)"
                    )
                )
                continue
            }

            // 4. Grid only permitted in RANGE regime
            if (proposal.engine == EngineType.GRID && candidate.regime != MarketRegime.RANGE) {
                decisions.add(
                    AllocationDecision(
                        approved = false,
                        proposal = proposal,
                        assetMeta = assetMeta,
                        rejectionReason = "Motor Grillas Alo en $coinKey solo opera en régimen RANGO"
                    )
                )
                continue
            }

            // 5. Anti-Duplication temporal cooldown (10-minute cooldown per coin + direction)
            val dupKey = "$coinKey:${proposal.side.name}"
            val lastTs = lastEntryTimestamps[dupKey]
            if (!bypassAntiDup && lastTs != null && (nowMs - lastTs) < ANTI_DUP_WINDOW_MS) {
                val remainSec = ((ANTI_DUP_WINDOW_MS - (nowMs - lastTs)) / 1000L).toInt()
                decisions.add(
                    AllocationDecision(
                        approved = false,
                        proposal = proposal,
                        assetMeta = assetMeta,
                        rejectionReason = "Cooldown Anti-Duplicación: $coinKey ${proposal.side.label} (${remainSec}s)"
                    )
                )
                continue
            }

            val cap = computeCapitalSnapshot(config, simulatedPositions, candidate.atrPercent1h, assetMeta.maxLeverage)
            val totalUsed = cap.liquidityUsedUsd + cap.gridUsedUsd + cap.latencyUsedUsd
            val maxDeployable = cap.totalEquityUsd - cap.reserveUsd // 20% untouchable reserve

            if (totalUsed >= maxDeployable - 1.0) {
                decisions.add(
                    AllocationDecision(
                        approved = false,
                        proposal = proposal,
                        assetMeta = assetMeta,
                        rejectionReason = "Reserva Intocable 20% protegida"
                    )
                )
                continue
            }

            val availableEngineMargin = when (proposal.engine) {
                EngineType.LIQUIDITY -> {
                    val activeLiqCount = simulatedPositions.count { it.engine == EngineType.LIQUIDITY }
                    if (activeLiqCount >= 4) 0.0
                    else minOf(cap.liquidityMaxUsd - cap.liquidityUsedUsd, cap.totalEquityUsd * 0.10)
                }
                EngineType.GRID -> minOf(cap.gridMaxUsd - cap.gridUsedUsd, cap.gridMaxUsd / 4.0)
                EngineType.LATENCY -> cap.latencyMaxUsd - cap.latencyUsedUsd
            }.coerceAtMost(maxDeployable - totalUsed)

            if (availableEngineMargin < 15.0) {
                decisions.add(
                    AllocationDecision(
                        approved = false,
                        proposal = proposal,
                        assetMeta = assetMeta,
                        rejectionReason = "Margen agotado para ${proposal.engine.label}"
                    )
                )
                continue
            }

            val rawSizing = SizingCalculator.calculatePositionSizing(
                totalEquityUsd = cap.totalEquityUsd,
                riskPerTradePct = config.riskPerTradePct,
                entryPrice = proposal.entryPrice,
                stopLoss = proposal.stopLoss,
                takeProfit1 = proposal.takeProfit1,
                availableEngineMarginUsd = availableEngineMargin,
                atrPercent1h = candidate.atrPercent1h,
                precision = assetMeta.precision
            )

            val sizing = rawSizing?.copy(leverage = rawSizing.leverage.coerceAtMost(assetMeta.maxLeverage.coerceAtLeast(1)))
            if (sizing == null) {
                decisions.add(
                    AllocationDecision(
                        approved = false,
                        proposal = proposal,
                        assetMeta = assetMeta,
                        rejectionReason = "Tamaño inferior al stepSize L1 de $coinKey (${assetMeta.precision.stepSize})"
                    )
                )
                continue
            }

            val cancelGridSide: OrderSide? = if (proposal.engine == EngineType.LATENCY || proposal.engine == EngineType.LIQUIDITY) {
                priority1DirectionByCoin[coinKey] = proposal.side
                conflictsResolvedCount++
                if (proposal.side == OrderSide.SHORT) OrderSide.LONG else OrderSide.SHORT
            } else null

            lastEntryTimestamps[dupKey] = nowMs
            simulatedPositions.add(
                ActivePosition(
                    id = proposal.id,
                    symbol = proposal.symbol,
                    coin = coinKey,
                    assetIndex = assetMeta.assetIndex,
                    szDecimals = assetMeta.szDecimals,
                    engine = proposal.engine,
                    side = proposal.side,
                    tif = proposal.tif,
                    entryPrice = sizing.roundedEntry,
                    currentPrice = sizing.roundedEntry,
                    initialQuantity = sizing.quantity,
                    remainingQuantity = sizing.quantity,
                    leverage = sizing.leverage,
                    marginAllocatedUsd = sizing.marginRequiredUsd,
                    stopLoss = sizing.roundedStopLoss,
                    takeProfit1 = sizing.roundedTp1
                )
            )

            decisions.add(
                AllocationDecision(
                    approved = true,
                    proposal = proposal,
                    assetMeta = assetMeta,
                    sizing = sizing,
                    cancelConflictingGridSide = cancelGridSide
                )
            )
        }

        return decisions
    }

    fun computeCompositeRank(
        proposal: OrderProposal,
        engineProfitFactors: Map<EngineType, Double>
    ): Double {
        val pf = (engineProfitFactors[proposal.engine] ?: DEFAULT_PROFIT_FACTORS[proposal.engine] ?: 1.2)
            .coerceIn(0.4, 5.0)
        val signalStrength = (proposal.confidence.coerceIn(0.0, 1.0) * 0.55) +
            (proposal.p90Score.coerceIn(0.0, 2.0) * 0.45)
        return signalStrength * pf
    }

    private fun priorityRank(engine: EngineType): Int = when (engine) {
        EngineType.LATENCY -> 1
        EngineType.LIQUIDITY -> 2
        EngineType.GRID -> 3
    }

    companion object {
        const val MAX_SIMULTANEOUS_POSITIONS = 4
        const val RESERVE_PCT = 0.20
        const val LIQUIDITY_MAX_PCT = 0.40
        const val GRID_MAX_PCT = 0.25
        const val LATENCY_MAX_PCT = 0.15
        const val ANTI_DUP_WINDOW_MS = 600_000L

        val DEFAULT_PROFIT_FACTORS = mapOf(
            EngineType.LATENCY to 1.45,
            EngineType.LIQUIDITY to 1.35,
            EngineType.GRID to 1.25
        )
    }
}
