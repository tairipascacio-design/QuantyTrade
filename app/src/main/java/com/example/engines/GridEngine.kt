package com.example.engines

import com.example.core.EngineConfig
import com.example.core.EngineType
import com.example.core.GridLevel
import com.example.core.GridState
import com.example.core.MarketRegime
import com.example.core.MarketSnapshot
import com.example.core.OrderProposal
import com.example.core.OrderSide
import com.example.core.OrderTif
import com.example.core.RegimeDecision
import com.example.core.StateBuffer
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max

/**
 * Layer 3 — Engine 3: Adaptive Dynamic Grid Engine on Hyperliquid L1.
 * Executes strictly with Post-Only (Alo) orders across 8 weighted levels (4 BUY / 4 SELL).
 * - Bounds: MidPrice ± (1.6 * ATR(14)_15m).
 * - Step: max(0.28%, 0.45 * ATR(14)_5m / MidPrice).
 * - Breakout Breaker: 2 consecutive 5m closes outside range + ATR_Ratio > 1.25 -> cancel all & protect.
 */
class GridEngine {

    private var anchorMidPrice: Double = 0.0
    private var upperBound: Double = 0.0
    private var lowerBound: Double = 0.0
    private var currentLevels: List<GridLevel> = emptyList()
    private var lastTriggeredLevelIdx: Int? = null
    private var breakerTriggered: Boolean = false

    data class EvaluationResult(
        val state: GridState,
        val proposal: OrderProposal?,
        val cancelAllGridOrders: Boolean = false
    )

    fun reset() {
        anchorMidPrice = 0.0
        upperBound = 0.0
        lowerBound = 0.0
        currentLevels = emptyList()
        lastTriggeredLevelIdx = null
        breakerTriggered = false
    }

    fun evaluate(
        snapshot: MarketSnapshot,
        regime: RegimeDecision,
        stateBuffer: StateBuffer,
        config: EngineConfig
    ): EvaluationResult {
        val price = snapshot.midPrice.takeIf { it > 0.0 } ?: snapshot.markPrice
        val ind = snapshot.indicators

        if (price <= 0.0 || ind.atr15m <= 0.0 || ind.atr5m <= 0.0) {
            return EvaluationResult(
                state = GridState(statusText = "Esperando ATR(14) 5m/15m de Hyperliquid L1..."),
                proposal = null
            )
        }

        val atr5mPct = (ind.atr5m / price) * 100.0
        val stepPct = max(0.28, 0.45 * atr5mPct)

        val closed5m = stateBuffer.getCandles5m().filter { it.isClosed }.takeLast(2)
        val outsideCandles = if (upperBound > 0.0 && lowerBound > 0.0) {
            closed5m.count { it.close > upperBound || it.close < lowerBound }
        } else 0

        if (upperBound > 0.0 && outsideCandles >= 2 && ind.atrRatio > 1.25) {
            breakerTriggered = true
            val state = GridState(
                active = false,
                upperBound = upperBound,
                lowerBound = lowerBound,
                midPrice = anchorMidPrice,
                stepPct = stepPct,
                levels = currentLevels.map { it.copy(active = false) },
                outsideCandlesCount = outsideCandles,
                breakerTriggered = true,
                statusText = "FRENO DE RUPTURA: 2 velas 5m fuera + ATR Ratio ${"%.2f".format(ind.atrRatio)}. Cancelando Alo."
            )
            reset()
            return EvaluationResult(state = state, proposal = null, cancelAllGridOrders = true)
        }

        if (!regime.gridEnabled || regime.regime != MarketRegime.RANGE) {
            val previewHalfRange = 1.6 * ind.atr15m
            return EvaluationResult(
                state = GridState(
                    active = false,
                    upperBound = price + previewHalfRange,
                    lowerBound = price - previewHalfRange,
                    midPrice = price,
                    stepPct = stepPct,
                    levels = buildLevels(price, stepPct, active = false),
                    outsideCandlesCount = outsideCandles,
                    breakerTriggered = false,
                    statusText = when (regime.regime) {
                        MarketRegime.IMPULSE -> "CONGELADA: Régimen IMPULSO (sin grillas Alo)"
                        MarketRegime.CHAOS -> "PAUSADA: Bloqueo CAOS (${regime.chaosLockRemainingSec}s)"
                        else -> "EN ESPERA: Requiere ADX < ${config.adxRangeThreshold.toInt()} y ATR < ${"%.2f".format(config.atrRatioRangeMax)}"
                    }
                ),
                proposal = null,
                cancelAllGridOrders = regime.regime == MarketRegime.CHAOS
            )
        }

        val halfRange = 1.6 * ind.atr15m
        if (anchorMidPrice <= 0.0 || currentLevels.isEmpty()) {
            anchorMidPrice = price
            upperBound = price + halfRange
            lowerBound = price - halfRange
            currentLevels = buildLevels(anchorMidPrice, stepPct, active = true)
            breakerTriggered = false
        }

        var triggeredProposal: OrderProposal? = null
        val updatedLevels = currentLevels.map { lvl ->
            val hitBuy = lvl.side == OrderSide.LONG && price <= lvl.price && !lvl.filled
            val hitSell = lvl.side == OrderSide.SHORT && price >= lvl.price && !lvl.filled
            if ((hitBuy || hitSell) && lastTriggeredLevelIdx != lvl.index && triggeredProposal == null && !snapshot.health.halted) {
                lastTriggeredLevelIdx = lvl.index
                val slDist = max(1.25 * ind.atr5m, price * (stepPct / 100.0) * 1.6)
                val sl = if (lvl.side == OrderSide.LONG) lowerBound - (0.3 * ind.atr5m) else upperBound + (0.3 * ind.atr5m)
                val safeSl = if (lvl.side == OrderSide.LONG) minOf(sl, price - slDist) else maxOf(sl, price + slDist)
                val stepAbs = price * (stepPct / 100.0)
                val tp1 = if (lvl.side == OrderSide.LONG) price + stepAbs else price - stepAbs

                // Post-Only (Alo) passive maker price
                val makerPx = if (lvl.side == OrderSide.LONG) {
                    minOf(lvl.price, snapshot.dom.bestBid.takeIf { it > 0.0 } ?: lvl.price)
                } else {
                    maxOf(lvl.price, snapshot.dom.bestAsk.takeIf { it > 0.0 } ?: lvl.price)
                }

                val p90GridScore = if (snapshot.p90.p90AtrRatio > 0.0) {
                    (snapshot.p90.p90AtrRatio / ind.atrRatio.coerceAtLeast(0.4)).coerceIn(0.5, 1.4)
                } else 0.70

                triggeredProposal = OrderProposal(
                    id = "GRD-${UUID.randomUUID().toString().take(8)}",
                    symbol = snapshot.symbol,
                    coin = snapshot.coin,
                    engine = EngineType.GRID,
                    side = lvl.side,
                    tif = OrderTif.ALO, // Strictly Post-Only (Alo)
                    entryPrice = makerPx,
                    stopLoss = safeSl,
                    takeProfit1 = tp1,
                    takeProfit2Target = anchorMidPrice,
                    confidence = 0.78,
                    p90Score = p90GridScore,
                    rationale = "${snapshot.coin} Post-Only (Alo) Grilla N${lvl.index} (${lvl.weight}x) • Step ${"%.2f".format(stepPct)}%"
                )
                lvl.copy(filled = true)
            } else if (lvl.filled && abs(price - lvl.price) / price > (stepPct / 100.0) * 1.2) {
                lvl.copy(filled = false)
            } else {
                lvl
            }
        }
        currentLevels = updatedLevels

        val gridState = GridState(
            active = true,
            upperBound = upperBound,
            lowerBound = lowerBound,
            midPrice = anchorMidPrice,
            stepPct = stepPct,
            levels = currentLevels,
            outsideCandlesCount = outsideCandles,
            breakerTriggered = breakerTriggered,
            statusText = "ACTIVA Post-Only (Alo): 8 niveles (±1.6×ATR15m) | Step ${"%.2f".format(stepPct)}%"
        )

        return EvaluationResult(state = gridState, proposal = triggeredProposal)
    }

    private fun buildLevels(mid: Double, stepPct: Double, active: Boolean): List<GridLevel> {
        val weights = listOf(1.0, 1.1, 1.2, 1.3)
        val levels = ArrayList<GridLevel>(8)
        for (i in 4 downTo 1) {
            val px = mid * (1.0 + (stepPct / 100.0) * i)
            levels.add(GridLevel(index = i, side = OrderSide.SHORT, price = px, weight = weights[i - 1], active = active))
        }
        for (i in 1..4) {
            val px = mid * (1.0 - (stepPct / 100.0) * i)
            levels.add(GridLevel(index = -i, side = OrderSide.LONG, price = px, weight = weights[i - 1], active = active))
        }
        return levels
    }
}
