package com.example.risk

import com.example.core.ActivePosition
import com.example.core.CapitalSnapshot
import com.example.core.EngineConfig
import com.example.core.EngineType
import com.example.core.HyperliquidAssetMeta
import com.example.core.MarketRegime
import com.example.core.OrderProposal
import com.example.core.OrderSide

data class AllocationDecision(
    val approved: Boolean,
    val proposal: OrderProposal,
    val assetMeta: HyperliquidAssetMeta,
    val sizing: SizingResult? = null,
    val cancelConflictingGridSide: OrderSide? = null,
    val rejectionReason: String? = null
)

/**
 * Layer 4: Capital Allocator, Circuit Breaker Enforcer & Conflict Arbitrator.
 * - Budget: 20% Untouchable Reserve | 40% Liquidity (max 4 x 10%) | 25% Grid | 15% Latency.
 * - Priority 1: Latency (IOC) > Liquidity (Alo) > Grid (Alo).
 * - Anti-Duplication: blocks duplicate symbol + side entries within 10 minutes.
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
        if (proposals.isEmpty()) return emptyList()

        val sorted = proposals.sortedBy { priorityRank(it.engine) }
        val decisions = ArrayList<AllocationDecision>(sorted.size)
        val simulatedPositions = activePositions.toMutableList()
        var priority1DirectionForSymbol: OrderSide? = null

        for (proposal in sorted) {
            // 0. Circuit Breaker Check (4-hour lockout per engine or 2.5% global daily drawdown)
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

            // 1. Conflict against Priority 1 signal in the same cycle
            if (proposal.engine == EngineType.GRID && priority1DirectionForSymbol != null &&
                priority1DirectionForSymbol != proposal.side
            ) {
                conflictsResolvedCount++
                decisions.add(
                    AllocationDecision(
                        approved = false,
                        proposal = proposal,
                        assetMeta = assetMeta,
                        rejectionReason = "Conflicto resuelto: Prioridad 1 disparó ${priority1DirectionForSymbol.label} (Grilla ${proposal.side.label} bloqueada)"
                    )
                )
                continue
            }

            // 2. Grid only permitted in RANGE regime
            if (proposal.engine == EngineType.GRID && regime != MarketRegime.RANGE) {
                decisions.add(
                    AllocationDecision(
                        approved = false,
                        proposal = proposal,
                        assetMeta = assetMeta,
                        rejectionReason = "Motor Grillas Alo solo opera en régimen RANGO"
                    )
                )
                continue
            }

            // 3. Anti-Duplication rule (10-minute cooldown per symbol + direction)
            val dupKey = "${proposal.symbol.name}:${proposal.side.name}"
            val lastTs = lastEntryTimestamps[dupKey]
            if (!bypassAntiDup && lastTs != null && (nowMs - lastTs) < ANTI_DUP_WINDOW_MS) {
                val remainSec = ((ANTI_DUP_WINDOW_MS - (nowMs - lastTs)) / 1000L).toInt()
                decisions.add(
                    AllocationDecision(
                        approved = false,
                        proposal = proposal,
                        assetMeta = assetMeta,
                        rejectionReason = "Anti-Duplicación: ${proposal.symbol.hyperliquidCoin} ${proposal.side.label} (${remainSec}s)"
                    )
                )
                continue
            }

            val cap = computeCapitalSnapshot(config, simulatedPositions, atrPercent1h, assetMeta.maxLeverage)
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
                atrPercent1h = atrPercent1h,
                precision = assetMeta.precision
            )

            val sizing = rawSizing?.copy(leverage = rawSizing.leverage.coerceAtMost(assetMeta.maxLeverage.coerceAtLeast(1)))
            if (sizing == null) {
                decisions.add(
                    AllocationDecision(
                        approved = false,
                        proposal = proposal,
                        assetMeta = assetMeta,
                        rejectionReason = "Tamaño inferior al stepSize L1 (${assetMeta.precision.stepSize})"
                    )
                )
                continue
            }

            val cancelGridSide: OrderSide? = if (proposal.engine == EngineType.LATENCY || proposal.engine == EngineType.LIQUIDITY) {
                priority1DirectionForSymbol = proposal.side
                conflictsResolvedCount++
                if (proposal.side == OrderSide.SHORT) OrderSide.LONG else OrderSide.SHORT
            } else null

            lastEntryTimestamps[dupKey] = nowMs
            simulatedPositions.add(
                ActivePosition(
                    id = proposal.id,
                    symbol = proposal.symbol,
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

    private fun priorityRank(engine: EngineType): Int = when (engine) {
        EngineType.LATENCY -> 1
        EngineType.LIQUIDITY -> 2
        EngineType.GRID -> 3
    }

    companion object {
        const val RESERVE_PCT = 0.20
        const val LIQUIDITY_MAX_PCT = 0.40
        const val GRID_MAX_PCT = 0.25
        const val LATENCY_MAX_PCT = 0.15
        const val ANTI_DUP_WINDOW_MS = 600_000L
    }
}
