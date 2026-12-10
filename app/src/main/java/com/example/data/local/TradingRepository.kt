package com.example.data.local

import com.example.execution.ClosedTradeEvent
import kotlinx.coroutines.flow.Flow

class TradingRepository(
    private val dao: TradingDao,
    private val configStore: ConfigPreferencesStore
) {
    val recentTrades: Flow<List<TradeRecordEntity>> = dao.observeRecentTrades()
    val recentLogs: Flow<List<EngineLogEntity>> = dao.observeRecentLogs()
    val configFlow = configStore.configFlow

    suspend fun recordClosedTrade(event: ClosedTradeEvent) {
        dao.insertTrade(
            TradeRecordEntity(
                positionId = event.positionId,
                symbol = "${event.coin}-PERP",
                engine = event.engine.label,
                side = event.side.label,
                entryPrice = event.entryPrice,
                exitPrice = event.exitPrice,
                quantity = event.quantity,
                leverage = event.leverage,
                netPnlUsd = event.netPnlUsd,
                exitReason = event.exitReason,
                openedAtMs = event.openedAtMs,
                closedAtMs = event.closedAtMs
            )
        )
    }

    suspend fun logEvent(category: String, message: String) {
        dao.insertLog(
            EngineLogEntity(
                category = category,
                message = message,
                timestampMs = System.currentTimeMillis()
            )
        )
        dao.trimOldLogs()
    }

    suspend fun clearTrades() = dao.clearTrades()

    suspend fun saveConfig(config: com.example.core.EngineConfig) = configStore.saveConfig(config)

    suspend fun resetConfigDefaults() = configStore.resetDefaults()
}
