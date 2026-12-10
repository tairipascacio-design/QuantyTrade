package com.example.core

/**
 * Layer 2: Central Market Regime Orchestrator (100% Hyperliquid L1 RAM).
 * Evaluates indicators every second to declare RANGO, IMPULSO, CAOS (180s lockout), or TRANSICIÓN.
 * Supports P90 auto-calibration (last 500 ticks) for dynamic volatility impulse gating.
 */
class RegimeOrchestrator {
    private var chaosLockUntilMs: Long = 0L

    fun resetLock() {
        chaosLockUntilMs = 0L
    }

    fun evaluate(
        snapshot: MarketSnapshot,
        config: EngineConfig,
        nowMs: Long = System.currentTimeMillis()
    ): RegimeDecision {
        val ind = snapshot.indicators
        val livePrice = snapshot.midPrice.takeIf { it > 0.0 } ?: snapshot.markPrice

        // 1. CHAOS / FLASH-CRASH LOCKOUT: ATR_Ratio > 2.2 -> lock all new entries for 180 seconds
        if (ind.atrRatio > config.atrRatioChaosMin) {
            if (chaosLockUntilMs < nowMs) {
                chaosLockUntilMs = nowMs + CHAOS_LOCK_DURATION_MS
            }
        }

        if (nowMs < chaosLockUntilMs) {
            val remaining = ((chaosLockUntilMs - nowMs) / 1000L).toInt().coerceAtLeast(1)
            return RegimeDecision(
                regime = MarketRegime.CHAOS,
                macroBias = ind.macroBias,
                gridEnabled = false,
                liquidityEnabled = false,
                latencyEnabled = false,
                chaosLockRemainingSec = remaining,
                reason = "Volatilidad extrema (ATR Ratio ${"%.2f".format(ind.atrRatio)} > ${"%.2f".format(config.atrRatioChaosMin)}). Bloqueo ${remaining}s; solo salidas.",
                evaluatedAtMs = nowMs
            )
        }

        if (ind.candles5mCount < 30 || livePrice <= 0.0) {
            return RegimeDecision(
                regime = MarketRegime.TRANSITION,
                macroBias = ind.macroBias,
                gridEnabled = false,
                liquidityEnabled = false,
                latencyEnabled = false,
                chaosLockRemainingSec = 0,
                reason = "Hidratando buffers circulares Hyperliquid L1 (${ind.candles5mCount}/30 velas 5m)...",
                evaluatedAtMs = nowMs
            )
        }

        val effectiveAdx = if (ind.adx15m > 0.0) {
            (ind.adx5m * 0.65) + (ind.adx15m * 0.35)
        } else ind.adx5m

        // Dynamic P90 impulse threshold when calibrated on last 500 ticks
        val impulseAtrMin = if (config.p90AutoCalibrationEnabled && snapshot.p90.isCalibrated) {
            maxOf(config.atrRatioImpulseMin, snapshot.p90.p90AtrRatio * 0.92).coerceAtMost(1.65)
        } else {
            config.atrRatioImpulseMin
        }

        // 2. RANGO: ADX < 20 AND ATR_Ratio < 0.85 -> Grid Post-Only (Alo) ON
        if (effectiveAdx < config.adxRangeThreshold && ind.atrRatio < config.atrRatioRangeMax) {
            return RegimeDecision(
                regime = MarketRegime.RANGE,
                macroBias = ind.macroBias,
                gridEnabled = true,
                liquidityEnabled = false,
                latencyEnabled = true,
                chaosLockRemainingSec = 0,
                reason = "Mercado Lateral (ADX ${"%.1f".format(effectiveAdx)} < ${config.adxRangeThreshold.toInt()} y ATR ${"%.2f".format(ind.atrRatio)} < ${"%.2f".format(config.atrRatioRangeMax)}). Grillas Post-Only (Alo) ACTIVAS.",
                evaluatedAtMs = nowMs
            )
        }

        // 3. IMPULSO: ADX > 25 AND ATR_Ratio > impulseAtrMin -> Freeze Grid, Liquidity (Alo) & Micro-L1 (IOC) ON
        if (effectiveAdx > config.adxImpulseThreshold && ind.atrRatio > impulseAtrMin) {
            return RegimeDecision(
                regime = MarketRegime.IMPULSE,
                macroBias = ind.macroBias,
                gridEnabled = false,
                liquidityEnabled = true,
                latencyEnabled = true,
                chaosLockRemainingSec = 0,
                reason = "Impulso Direccional (ADX ${"%.1f".format(effectiveAdx)} y ATR ${"%.2f".format(ind.atrRatio)} > ${"%.2f".format(impulseAtrMin)}). Grillas congeladas; Liquidez Alo e Impulso IOC ACTIVOS.",
                evaluatedAtMs = nowMs
            )
        }

        // 4. TRANSICIÓN
        val allowSelectiveLiquidity = effectiveAdx >= config.adxRangeThreshold
        return RegimeDecision(
            regime = MarketRegime.TRANSITION,
            macroBias = ind.macroBias,
            gridEnabled = false,
            liquidityEnabled = allowSelectiveLiquidity,
            latencyEnabled = true,
            chaosLockRemainingSec = 0,
            reason = "Transición L1 (ADX ${"%.1f".format(effectiveAdx)}, ATR ${"%.2f".format(ind.atrRatio)}). Micro-L1 IOC y barridos selectivos en guardia.",
            evaluatedAtMs = nowMs
        )
    }

    companion object {
        const val CHAOS_LOCK_DURATION_MS = 180_000L
    }
}
