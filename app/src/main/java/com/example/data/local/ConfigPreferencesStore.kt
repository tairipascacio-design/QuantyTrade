package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.core.EngineConfig
import com.example.core.TradingSymbol
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.configDataStore: DataStore<Preferences> by preferencesDataStore(name = "apexflow_hl_config")

class ConfigPreferencesStore(private val context: Context) {

    private object Keys {
        val SYMBOL = stringPreferencesKey("selected_symbol")
        val IS_MAINNET = booleanPreferencesKey("is_mainnet")
        val EQUITY = doublePreferencesKey("total_equity_usd")
        val RISK_PCT = doublePreferencesKey("risk_per_trade_pct")
        val AUTO_EXECUTE = booleanPreferencesKey("auto_execute")
        val P90_ENABLED = booleanPreferencesKey("p90_auto_calibration")
        val MAX_LATENCY_MS = longPreferencesKey("max_latency_ms")
        val ADX_RANGE = doublePreferencesKey("adx_range_threshold")
        val ADX_IMPULSE = doublePreferencesKey("adx_impulse_threshold")
        val ATR_RANGE_MAX = doublePreferencesKey("atr_ratio_range_max")
        val ATR_IMPULSE_MIN = doublePreferencesKey("atr_ratio_impulse_min")
        val ATR_CHAOS_MIN = doublePreferencesKey("atr_ratio_chaos_min")
        val SPREAD_MIN = doublePreferencesKey("latency_spread_min_pct")
        val FUNDING_EXTREME = doublePreferencesKey("funding_extreme_pct")
        val OI_DROP_CASCADE = doublePreferencesKey("oi_drop_cascade_pct")
        val DD_BREAKER_PCT = doublePreferencesKey("daily_dd_breaker_pct")
        val LOSS_BREAKER_COUNT = intPreferencesKey("loss_breaker_count")
    }

    val configFlow: Flow<EngineConfig> = context.configDataStore.data.map { prefs ->
        val symName = prefs[Keys.SYMBOL] ?: TradingSymbol.BTC.name
        EngineConfig(
            selectedSymbol = runCatching { TradingSymbol.valueOf(symName) }.getOrDefault(TradingSymbol.BTC),
            isMainnet = prefs[Keys.IS_MAINNET] ?: true,
            totalEquityUsd = prefs[Keys.EQUITY] ?: 10000.0,
            riskPerTradePct = prefs[Keys.RISK_PCT] ?: 1.25,
            autoExecute = prefs[Keys.AUTO_EXECUTE] ?: true,
            killSwitchActive = false,
            p90AutoCalibrationEnabled = prefs[Keys.P90_ENABLED] ?: true,
            maxLatencyMs = prefs[Keys.MAX_LATENCY_MS] ?: 250L,
            adxRangeThreshold = prefs[Keys.ADX_RANGE] ?: 20.0,
            adxImpulseThreshold = prefs[Keys.ADX_IMPULSE] ?: 25.0,
            atrRatioRangeMax = prefs[Keys.ATR_RANGE_MAX] ?: 0.85,
            atrRatioImpulseMin = prefs[Keys.ATR_IMPULSE_MIN] ?: 1.15,
            atrRatioChaosMin = prefs[Keys.ATR_CHAOS_MIN] ?: 2.20,
            latencySpreadMinPct = prefs[Keys.SPREAD_MIN] ?: 0.15,
            fundingExtremePct = prefs[Keys.FUNDING_EXTREME] ?: 0.05,
            oiDropCascadePct = prefs[Keys.OI_DROP_CASCADE] ?: 1.50,
            dailyDrawdownBreakerPct = prefs[Keys.DD_BREAKER_PCT] ?: 2.50,
            consecutiveLossBreakerCount = prefs[Keys.LOSS_BREAKER_COUNT] ?: 3
        )
    }

    suspend fun saveConfig(config: EngineConfig) {
        context.configDataStore.edit { prefs ->
            prefs[Keys.SYMBOL] = config.selectedSymbol.name
            prefs[Keys.IS_MAINNET] = config.isMainnet
            prefs[Keys.EQUITY] = config.totalEquityUsd
            prefs[Keys.RISK_PCT] = config.riskPerTradePct
            prefs[Keys.AUTO_EXECUTE] = config.autoExecute
            prefs[Keys.P90_ENABLED] = config.p90AutoCalibrationEnabled
            prefs[Keys.MAX_LATENCY_MS] = config.maxLatencyMs
            prefs[Keys.ADX_RANGE] = config.adxRangeThreshold
            prefs[Keys.ADX_IMPULSE] = config.adxImpulseThreshold
            prefs[Keys.ATR_RANGE_MAX] = config.atrRatioRangeMax
            prefs[Keys.ATR_IMPULSE_MIN] = config.atrRatioImpulseMin
            prefs[Keys.ATR_CHAOS_MIN] = config.atrRatioChaosMin
            prefs[Keys.SPREAD_MIN] = config.latencySpreadMinPct
            prefs[Keys.FUNDING_EXTREME] = config.fundingExtremePct
            prefs[Keys.OI_DROP_CASCADE] = config.oiDropCascadePct
            prefs[Keys.DD_BREAKER_PCT] = config.dailyDrawdownBreakerPct
            prefs[Keys.LOSS_BREAKER_COUNT] = config.consecutiveLossBreakerCount
        }
    }

    suspend fun resetDefaults() {
        saveConfig(EngineConfig())
    }
}
