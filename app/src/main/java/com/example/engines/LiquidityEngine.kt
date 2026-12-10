package com.example.engines

import com.example.core.EngineConfig
import com.example.core.EngineType
import com.example.core.LiquidityTelemetry
import com.example.core.MacroBias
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
 * Layer 3 — Engine 1: Hyperliquid L1 Liquidity Sweep & Absorption Engine.
 * Executes strictly with Post-Only (Alo) orders on Hyperliquid L1 to capture maker rebates
 * while fading retail stop sweeps + OI cascades + P90-calibrated delta absorptions.
 */
class LiquidityEngine {

    data class EvaluationResult(
        val telemetry: LiquidityTelemetry,
        val proposal: OrderProposal?
    )

    fun evaluate(
        snapshot: MarketSnapshot,
        regime: RegimeDecision,
        stateBuffer: StateBuffer,
        config: EngineConfig
    ): EvaluationResult {
        val ind = snapshot.indicators
        val price = snapshot.midPrice.takeIf { it > 0.0 } ?: snapshot.markPrice
        if (price <= 0.0 || ind.atr5m <= 0.0 || ind.recent20High5m <= 0.0 || ind.recent20Low5m <= 0.0) {
            return EvaluationResult(
                telemetry = LiquidityTelemetry(statusText = "Esperando velas 5m y DOM L2 de Hyperliquid..."),
                proposal = null
            )
        }

        val c1m = stateBuffer.getCandles1m().takeLast(3)
        val sweepMargin = 0.15 * ind.atr5m

        val recent1mMaxHigh = c1m.maxOfOrNull { it.high } ?: price
        val sweptHigh = recent1mMaxHigh >= ind.recent20High5m + sweepMargin && price < ind.recent20High5m

        val recent1mMinLow = c1m.minOfOrNull { it.low } ?: price
        val sweptLow = recent1mMinLow <= ind.recent20Low5m - sweepMargin && price > ind.recent20Low5m

        val sweepDetected = sweptHigh || sweptLow
        val sweepSide: OrderSide? = when {
            sweptLow -> OrderSide.LONG
            sweptHigh -> OrderSide.SHORT
            else -> null
        }

        val oiDropTriggered = ind.oiChange3mPct <= -config.oiDropCascadePct
        val volumeSpikeTriggered = ind.volumeRatio5m >= 2.5
        val oiCascadeDetected = oiDropTriggered && volumeSpikeTriggered

        // Delta absorption with optional P90 confirmation
        val deltaZ = ind.deltaZScore1m
        val p90DeltaConfirmed = !config.p90AutoCalibrationEnabled ||
            !snapshot.p90.isCalibrated ||
            abs(ind.cvd1m) >= snapshot.p90.p90DeltaAbs * 0.85

        val bullishAbsorption = deltaZ > 1.8 && p90DeltaConfirmed && (sweptLow || price <= ind.recent20Low5m + sweepMargin)
        val bearishAbsorption = deltaZ < -1.8 && p90DeltaConfirmed && (sweptHigh || price >= ind.recent20High5m - sweepMargin)
        val deltaAbsorptionDetected = bullishAbsorption || bearishAbsorption

        val bidWallNear = snapshot.dom.bidWallNearPrice != null
        val askWallNear = snapshot.dom.askWallNearPrice != null
        val nearWallDetected = bidWallNear || askWallNear

        var score = 0.0
        if (sweepDetected) score += 0.38
        if (oiCascadeDetected) score += 0.27 else if (oiDropTriggered || volumeSpikeTriggered) score += 0.12
        if (deltaAbsorptionDetected) score += 0.25 else if (abs(deltaZ) > 1.2) score += 0.08
        if (nearWallDetected) score += 0.10
        score = score.coerceIn(0.0, 1.0)

        val candidateSide: OrderSide? = when {
            sweptLow && (bullishAbsorption || bidWallNear || oiCascadeDetected) -> OrderSide.LONG
            sweptHigh && (bearishAbsorption || askWallNear || oiCascadeDetected) -> OrderSide.SHORT
            oiCascadeDetected && bullishAbsorption -> OrderSide.LONG
            oiCascadeDetected && bearishAbsorption -> OrderSide.SHORT
            else -> null
        }

        val isExtremeOverride = sweepDetected && (oiCascadeDetected || deltaAbsorptionDetected) && score >= 0.72
        val engineAllowed = regime.regime != MarketRegime.CHAOS && (regime.liquidityEnabled || isExtremeOverride)

        val macroAligned = when {
            candidateSide == null -> false
            regime.regime == MarketRegime.IMPULSE && !isExtremeOverride -> {
                (candidateSide == OrderSide.LONG && regime.macroBias != MacroBias.BEARISH) ||
                    (candidateSide == OrderSide.SHORT && regime.macroBias != MacroBias.BULLISH)
            }
            else -> true
        }

        val statusText = when {
            snapshot.health.halted -> "HALTED: Entradas Post-Only congeladas (RAM intacta)"
            regime.regime == MarketRegime.CHAOS -> "Bloqueado por CAOS (${regime.chaosLockRemainingSec}s)"
            candidateSide != null && engineAllowed && macroAligned && score >= 0.62 ->
                "DISPARO POST-ONLY (Alo) ${candidateSide.label}: Barrido + Absorción (${(score * 100).toInt()}%)"
            sweepDetected -> "Barrido L1 (${sweepSide?.label}); esperando absorción Delta/OI"
            deltaAbsorptionDetected -> "Absorción Delta activa (Z=${"%.2f".format(deltaZ)}); vigilando barrido"
            !regime.liquidityEnabled -> "En espera (${regime.regime.name}; solo barridos extremos)"
            else -> "Escaneando barridos 20v-5m, OI 3m y muros L2 (<0.3%) • Alo"
        }

        val telemetry = LiquidityTelemetry(
            sweepDetected = sweepDetected,
            sweepDirection = sweepSide,
            oiCascadeDetected = oiCascadeDetected,
            deltaAbsorptionDetected = deltaAbsorptionDetected,
            nearWallDetected = nearWallDetected,
            score = score,
            statusText = statusText
        )

        if (snapshot.health.halted || !engineAllowed || !macroAligned || candidateSide == null || score < 0.62) {
            return EvaluationResult(telemetry, null)
        }

        // Post-Only (Alo) Maker price: sit strictly on passive side of BBO so Hyperliquid Alo never crosses book
        val tick = snapshot.assetMeta.precision.tickSize
        val entry = when (candidateSide) {
            OrderSide.LONG -> snapshot.dom.bestBid.takeIf { it > 0.0 } ?: (price - tick)
            OrderSide.SHORT -> snapshot.dom.bestAsk.takeIf { it > 0.0 } ?: (price + tick)
        }

        val atrStopDist = max(1.25 * ind.atr5m, entry * 0.0035).coerceAtMost(entry * 0.012)
        val stopLoss = when (candidateSide) {
            OrderSide.LONG -> {
                val behindWick = recent1mMinLow - (0.2 * ind.atr1m)
                val atrSl = entry - atrStopDist
                minOf(behindWick, atrSl).coerceAtLeast(entry * 0.985)
            }
            OrderSide.SHORT -> {
                val behindWick = recent1mMaxHigh + (0.2 * ind.atr1m)
                val atrSl = entry + atrStopDist
                maxOf(behindWick, atrSl).coerceAtMost(entry * 1.015)
            }
        }

        val riskDist = abs(entry - stopLoss).coerceAtLeast(entry * 0.0025)
        val tp1 = if (candidateSide == OrderSide.LONG) entry + (1.5 * riskDist) else entry - (1.5 * riskDist)
        val structuralTarget = when (candidateSide) {
            OrderSide.LONG -> listOf(ind.vwap, ind.poc).filter { it > tp1 }.minOrNull() ?: (entry + 3.0 * riskDist)
            OrderSide.SHORT -> listOf(ind.vwap, ind.poc).filter { it > 0.0 && it < tp1 }.maxOrNull() ?: (entry - 3.0 * riskDist)
        }

        val p90Intensity = if (snapshot.p90.isCalibrated && snapshot.p90.p90DeltaAbs > 1e-9) {
            (abs(ind.cvd1m) / snapshot.p90.p90DeltaAbs).coerceIn(0.4, 1.5)
        } else 0.75

        val proposal = OrderProposal(
            id = "LIQ-${UUID.randomUUID().toString().take(8)}",
            symbol = snapshot.symbol,
            coin = snapshot.coin,
            engine = EngineType.LIQUIDITY,
            side = candidateSide,
            tif = OrderTif.ALO, // Strictly Post-Only (Alo)
            entryPrice = entry,
            stopLoss = stopLoss,
            takeProfit1 = tp1,
            takeProfit2Target = structuralTarget,
            confidence = score,
            p90Score = p90Intensity,
            rationale = buildString {
                append("${snapshot.coin} Post-Only (Alo) Barrido 20v-5m")
                if (oiCascadeDetected) append(" + OI (${"%.2f".format(ind.oiChange3mPct)}%)")
                if (deltaAbsorptionDetected) append(" + Delta Z=${"%.2f".format(deltaZ)}")
                if (nearWallDetected) append(" + Muro L2")
            }
        )

        return EvaluationResult(telemetry, proposal)
    }
}
