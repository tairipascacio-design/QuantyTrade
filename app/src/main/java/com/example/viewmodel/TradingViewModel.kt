package com.example.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.EngineConfig
import com.example.core.EngineType
import com.example.core.OrderSide
import com.example.core.TradingSymbol
import com.example.data.local.EngineLogEntity
import com.example.data.local.TradeRecordEntity
import com.example.worker.TradingEngineRuntime
import com.example.worker.TradingEngineService
import com.example.worker.TradingUiState
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/**
 * Thin lifecycle-aware ViewModel bound to the independent 24/7 TradingEngineRuntime.
 * Closing or rotating the UI never stops the Hyperliquid L1 WebSocket or RAM pipeline.
 */
class TradingViewModel(application: Application) : AndroidViewModel(application) {

    private val runtime = TradingEngineRuntime.getInstance(application)

    val uiState: StateFlow<TradingUiState> = runtime.uiState

    val tradeHistory: StateFlow<List<TradeRecordEntity>> = runtime.tradeHistory
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val auditLogs: StateFlow<List<EngineLogEntity>> = runtime.auditLogs
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init {
        runtime.ensureStarted(fromForegroundWorker = false)
        TradingEngineService.start(application)
    }

    fun selectSymbol(symbol: TradingSymbol) = runtime.selectSymbol(symbol)
    fun focusCoin(coin: String) = runtime.focusCoin(coin)
    fun setMainnet(mainnet: Boolean) = runtime.setMainnet(mainnet)
    fun toggleAutoExecute() = runtime.toggleAutoExecute()
    fun triggerKillSwitch() = runtime.triggerKillSwitch()
    fun resetCircuitBreaker() = runtime.resetCircuitBreaker()
    fun closePosition(positionId: String) = runtime.closePosition(positionId)
    fun flattenAll() = runtime.flattenAll()
    fun runOrphanCleanNow() = runtime.runOrphanCleanNow()
    fun dispatchTacticalOrder(side: OrderSide, engine: EngineType) = runtime.dispatchTacticalOrder(side, engine)
    fun updateConfig(transform: (EngineConfig) -> EngineConfig) = runtime.updateConfig(transform)
    fun resetConfigDefaults() = runtime.resetConfigDefaults()
    fun clearTradeHistory() = runtime.clearTradeHistory()
}
