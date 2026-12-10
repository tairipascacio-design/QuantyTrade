package com.example.risk

import com.example.core.CircuitBreakerState
import com.example.core.EngineConfig
import com.example.core.EngineType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Automatic Institutional Circuit Breaker:
 * - Pauses a specific engine for 4 hours after 3 consecutive losing trades.
 * - Pauses ALL engines globally for 4 hours if daily equity drawdown reaches >= 2.5%.
 */
class CircuitBreaker(initialEquityUsd: Double = 10000.0) {

    private val _state = MutableStateFlow(CircuitBreakerState(dailyStartEquityUsd = initialEquityUsd))
    val state: StateFlow<CircuitBreakerState> = _state.asStateFlow()

    @Synchronized
    fun syncDailyStartEquity(equityUsd: Double) {
        if (equityUsd > 0.0 && _state.value.dailyStartEquityUsd <= 0.0) {
            _state.value = _state.value.copy(dailyStartEquityUsd = equityUsd)
        }
    }

    @Synchronized
    fun onTradeClosed(
        engine: EngineType,
        netPnlUsd: Double,
        newEquityUsd: Double,
        config: EngineConfig,
        nowMs: Long = System.currentTimeMillis()
    ): String? {
        val cur = _state.value
        val startEq = cur.dailyStartEquityUsd.coerceAtLeast(100.0)
        val drawdownPct = (((startEq - newEquityUsd) / startEq) * 100.0).coerceAtLeast(0.0)

        val lossesMap = cur.consecutiveLossesByEngine.toMutableMap()
        val locksMap = cur.engineLockedUntilMs.toMutableMap()
        var globalLockUntil = cur.globalLockedUntilMs
        var alertReason: String? = null

        if (netPnlUsd < 0.0) {
            val streak = (lossesMap[engine] ?: 0) + 1
            lossesMap[engine] = streak
            if (streak >= config.consecutiveLossBreakerCount) {
                locksMap[engine] = nowMs + FOUR_HOURS_MS
                lossesMap[engine] = 0
                alertReason = "CIRCUIT BREAKER 4H: ${engine.label} pausado tras $streak pérdidas consecutivas."
            }
        } else {
            lossesMap[engine] = 0
        }

        if (drawdownPct >= config.dailyDrawdownBreakerPct) {
            globalLockUntil = nowMs + FOUR_HOURS_MS
            alertReason = "CIRCUIT BREAKER GLOBAL 4H: Drawdown diario ${"%.2f".format(drawdownPct)}% ≥ ${"%.2f".format(config.dailyDrawdownBreakerPct)}%."
        }

        _state.value = cur.copy(
            dailyDrawdownPct = drawdownPct,
            globalLockedUntilMs = globalLockUntil,
            consecutiveLossesByEngine = lossesMap,
            engineLockedUntilMs = locksMap,
            lockReason = alertReason ?: cur.lockReason
        )
        return alertReason
    }

    fun isBlocked(engine: EngineType, nowMs: Long = System.currentTimeMillis()): Boolean {
        return _state.value.isEngineLocked(engine, nowMs)
    }

    @Synchronized
    fun resetAll(currentEquityUsd: Double) {
        _state.value = CircuitBreakerState(
            dailyStartEquityUsd = currentEquityUsd.coerceAtLeast(100.0),
            dailyDrawdownPct = 0.0,
            globalLockedUntilMs = 0L,
            consecutiveLossesByEngine = emptyMap(),
            engineLockedUntilMs = emptyMap(),
            lockReason = ""
        )
    }

    companion object {
        const val FOUR_HOURS_MS = 4L * 60L * 60L * 1000L
    }
}
