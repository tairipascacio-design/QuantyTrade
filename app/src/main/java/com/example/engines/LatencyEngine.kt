package com.example.engines

import com.example.core.EngineConfig
import com.example.core.EngineType
import com.example.core.LatencyTelemetry
import com.example.core.MarketRegime
import com.example.core.MarketSnapshot
import com.example.core.OrderProposal
import com.example.core.OrderSide
import com.example.core.OrderTif
import com.example.core.RegimeDecision
import java.util.UUID
import kotlin.math.abs

/**
 * Layer 3 — Engine 2: 100% Native Hyperliquid L1 Microstructure Impulse & Oracle Dislocation Engine.
 * Zero external exchanges. Monitors real-time Oracle-vs-L2-Mid dislocation, DOM L2 orderbook imbalance,
 * tape velocity (<1500ms), P90 auto-calibrated thresholds (last 500 ticks), and Hourly Funding filter.
 * Executes exclusively with IOC (Immediate-Or-Cancel) aggressive limit inside Hyperliquid L1 book.
 */
class LatencyEngine {

    data class EvaluationResult(
        val telemetry: LatencyTelemetry,
        val proposal: OrderProposal?
    )

    fun evaluate(
        snapshot: MarketSnapshot,
        regime: RegimeDecision,
        config: EngineConfig
    ): EvaluationResult {
        val oraclePx = snapshot.oraclePrice
        val midPx = snapshot.midPrice
        val fundingPct = snapshot.fundingRateHourlyPct
        val imbalance = snapshot.dom.bookImbalanceRatio

        // Auto-calibrate dislocation threshold with P90 (last 500 ticks) when enabled
        val activeThresholdPct = if (config.p90AutoCalibrationEnabled && snapshot.p90.isCalibrated) {
            maxOf(0.08, snapshot.p90.p90DislocationPct)
        } else {
            config.latencySpreadMinPct
        }

        if (oraclePx <= 0.0 || midPx <= 0.0) {
            return EvaluationResult(
                telemetry = LatencyTelemetry(
                    activeThresholdPct = activeThresholdPct,
                    statusText = "Esperando Oracle & DOM L2 en Hyperliquid L1..."
                ),
                proposal = null
            )
        }

        val signedDislocationPct = ((oraclePx - midPx) / midPx) * 100.0
        val absDislocationPct = abs(signedDislocationPct)
        val dislocationBps = absDislocationPct * 100.0

        // Funding Filter: |Funding| >= 0.05%/h blocks opposing side unless dislocation > 0.35%
        val fundingExtreme = abs(fundingPct) >= config.fundingExtremePct
        val blockedSide: OrderSide? = when {
            fundingPct >= config.fundingExtremePct && absDislocationPct <= 0.35 -> OrderSide.LONG
            fundingPct <= -config.fundingExtremePct && absDislocationPct <= 0.35 -> OrderSide.SHORT
            else -> null
        }

        val desiredSide = if (signedDislocationPct > 0.0) OrderSide.LONG else OrderSide.SHORT
        val bookConfirms = (desiredSide == OrderSide.LONG && imbalance >= 0.20) ||
            (desiredSide == OrderSide.SHORT && imbalance <= -0.20)

        val dislocationTriggered = absDislocationPct >= activeThresholdPct
        val velocityConfirmed = snapshot.tapeImpulseActive || snapshot.indicators.volumeRatio5m >= 1.2 || bookConfirms
        val fundingAllows = blockedSide != desiredSide
        val regimeAllows = regime.regime != MarketRegime.CHAOS && regime.latencyEnabled && !snapshot.health.halted

        val statusText = when {
            snapshot.health.halted -> "HALTED: Bloqueado por latencia/WS Hyperliquid L1"
            regime.regime == MarketRegime.CHAOS -> "Pausado por CAOS (${regime.chaosLockRemainingSec}s)"
            dislocationTriggered && !fundingAllows ->
                "Desfase ${"%.3f".format(absDislocationPct)}% bloqueado por Funding (${"%.4f".format(fundingPct)}%/h)"
            dislocationTriggered && velocityConfirmed && regimeAllows ->
                "DISPARO IOC ${desiredSide.label}: Oracle/L2 ${"%.3f".format(absDislocationPct)}% (${"%.1f".format(dislocationBps)} bps)"
            fundingExtreme ->
                "Funding extremo (${"%.4f".format(fundingPct)}%/h) • Sesgo Delta-Neutral activo"
            else ->
                "L1 Oracle vs L2 Mid: ${"%.3f".format(absDislocationPct)}% / Umbral P90 ${"%.3f".format(activeThresholdPct)}% • IOC"
        }

        val telemetry = LatencyTelemetry(
            dislocationPct = signedDislocationPct,
            dislocationBps = dislocationBps,
            activeThresholdPct = activeThresholdPct,
            bookImbalanceRatio = imbalance,
            tapeVelocityMs = snapshot.tapeVelocityMs,
            fundingHourlyPct = fundingPct,
            fundingFilterBlockingSide = blockedSide,
            deltaNeutralOpportunity = fundingExtreme,
            statusText = statusText
        )

        if (!regimeAllows || !dislocationTriggered || !velocityConfirmed || !fundingAllows) {
            return EvaluationResult(telemetry, null)
        }

        // IOC Aggressive Limit inside Hyperliquid L1 book (crosses spread slightly for instant fill)
        val tick = snapshot.assetMeta.precision.tickSize
        val aggressiveEntry = when (desiredSide) {
            OrderSide.LONG -> (snapshot.dom.bestAsk.takeIf { it > 0.0 } ?: midPx) + (tick * 2.0)
            OrderSide.SHORT -> (snapshot.dom.bestBid.takeIf { it > 0.0 } ?: midPx) - (tick * 2.0)
        }

        val atr1m = snapshot.indicators.atr1m.takeIf { it > 0.0 } ?: (midPx * 0.002)
        val stopDist = maxOf(1.25 * atr1m, midPx * 0.0035)
        val stopLoss = if (desiredSide == OrderSide.LONG) aggressiveEntry - stopDist else aggressiveEntry + stopDist
        val tp1 = if (desiredSide == OrderSide.LONG) {
            oraclePx * (1.0 - CONVERGENCE_EXIT_PCT / 100.0)
        } else {
            oraclePx * (1.0 + CONVERGENCE_EXIT_PCT / 100.0)
        }

        val confidence = ((absDislocationPct / activeThresholdPct) * 0.55 + 0.30).coerceIn(0.60, 0.98)
        val p90Intensity = (absDislocationPct / activeThresholdPct.coerceAtLeast(0.05)).coerceIn(0.5, 2.0)

        val proposal = OrderProposal(
            id = "IOC-${UUID.randomUUID().toString().take(8)}",
            symbol = snapshot.symbol,
            coin = snapshot.coin,
            engine = EngineType.LATENCY,
            side = desiredSide,
            tif = OrderTif.IOC, // Aggressive IOC strictly for Latency/Impulse motor
            entryPrice = aggressiveEntry,
            stopLoss = stopLoss,
            takeProfit1 = tp1,
            takeProfit2Target = oraclePx,
            confidence = confidence,
            p90Score = p90Intensity,
            maxHoldingSeconds = MAX_HOLDING_SECONDS,
            rationale = "${snapshot.coin} L1 IOC Oracle/Mid ${"%.3f".format(absDislocationPct)}% | Imb ${"%+.2f".format(imbalance)} | P90 ${"%.3f".format(activeThresholdPct)}%"
        )

        return EvaluationResult(telemetry, proposal)
    }

    companion object {
        const val CONVERGENCE_EXIT_PCT = 0.03
        const val MAX_HOLDING_SECONDS = 45
    }
}
