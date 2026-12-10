package com.example.risk

import com.example.core.ExchangePrecision
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.roundToLong

data class SizingResult(
    val leverage: Int,
    val quantity: Double,
    val roundedEntry: Double,
    val roundedStopLoss: Double,
    val roundedTp1: Double,
    val marginRequiredUsd: Double,
    val riskAmountUsd: Double,
    val notionalUsd: Double
)

/**
 * Layer 4: Adaptive Leverage & Dynamic Decimal Precision Calculator.
 * Leverage = Clamp(Round(1.5 / ATR_Percent_1H), min=3, max=15)
 * Position size is risk-anchored (1.0% - 1.5% equity to dynamic SL) and capped by engine margin.
 */
object SizingCalculator {

    fun calculateAdaptiveLeverage(atrPercent1h: Double): Int {
        if (atrPercent1h <= 0.01) return 15
        val raw = (1.5 / atrPercent1h).roundToInt()
        return raw.coerceIn(3, 15)
    }

    fun roundToTick(price: Double, tickSize: Double): Double {
        if (tickSize <= 0.0) return price
        val steps = (price / tickSize).roundToLong()
        return steps * tickSize
    }

    fun floorToStep(quantity: Double, stepSize: Double): Double {
        if (stepSize <= 0.0) return quantity
        val steps = floor(quantity / stepSize)
        return (steps * stepSize).coerceAtLeast(0.0)
    }

    fun calculatePositionSizing(
        totalEquityUsd: Double,
        riskPerTradePct: Double,
        entryPrice: Double,
        stopLoss: Double,
        takeProfit1: Double,
        availableEngineMarginUsd: Double,
        atrPercent1h: Double,
        precision: ExchangePrecision
    ): SizingResult? {
        if (totalEquityUsd <= 0.0 || entryPrice <= 0.0 || availableEngineMarginUsd <= 10.0) return null

        val leverage = calculateAdaptiveLeverage(atrPercent1h)
        val roundedEntry = roundToTick(entryPrice, precision.tickSize)
        val roundedSl = roundToTick(stopLoss, precision.tickSize)
        val roundedTp1 = roundToTick(takeProfit1, precision.tickSize)

        val stopDistance = abs(roundedEntry - roundedSl)
        if (stopDistance <= 1e-9) return null

        val clampedRiskPct = riskPerTradePct.coerceIn(0.25, 2.5)
        val riskUsd = totalEquityUsd * (clampedRiskPct / 100.0)

        // Risk-based contract quantity
        val riskBasedQty = riskUsd / stopDistance

        // Margin-capped contract quantity
        val maxNotionalByMargin = availableEngineMarginUsd * leverage
        val marginBasedQty = maxNotionalByMargin / roundedEntry

        val finalQty = floorToStep(minOf(riskBasedQty, marginBasedQty), precision.stepSize)
        if (finalQty <= 0.0) return null

        val notionalUsd = finalQty * roundedEntry
        val marginRequiredUsd = notionalUsd / leverage
        val actualRiskUsd = finalQty * stopDistance

        return SizingResult(
            leverage = leverage,
            quantity = finalQty,
            roundedEntry = roundedEntry,
            roundedStopLoss = roundedSl,
            roundedTp1 = roundedTp1,
            marginRequiredUsd = marginRequiredUsd,
            riskAmountUsd = actualRiskUsd,
            notionalUsd = notionalUsd
        )
    }
}
