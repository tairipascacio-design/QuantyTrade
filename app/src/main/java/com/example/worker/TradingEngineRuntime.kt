package com.example.worker

import android.content.Context
import com.example.core.ActivePosition
import com.example.core.CapitalSnapshot
import com.example.core.CircuitBreakerState
import com.example.core.EngineConfig
import com.example.core.EngineType
import com.example.core.GridState
import com.example.core.HyperliquidWalletStatus
import com.example.core.LatencyTelemetry
import com.example.core.LiquidityTelemetry
import com.example.core.MarketRegime
import com.example.core.MarketSnapshot
import com.example.core.OrderProposal
import com.example.core.OrderSide
import com.example.core.OrderTif
import com.example.core.OrphanCleanReport
import com.example.core.PendingOrder
import com.example.core.RegimeDecision
import com.example.core.RegimeOrchestrator
import com.example.core.StateBuffer
import com.example.core.TradingSymbol
import com.example.core.WsManager
import com.example.data.local.ConfigPreferencesStore
import com.example.data.local.EngineLogEntity
import com.example.data.local.TradeRecordEntity
import com.example.data.local.TradingDatabase
import com.example.data.local.TradingRepository
import com.example.engines.GridEngine
import com.example.engines.LatencyEngine
import com.example.engines.LiquidityEngine
import com.example.execution.OrderRouter
import com.example.execution.OrphanCleaner
import com.example.hyperliquid.HyperliquidClient
import com.example.risk.CapitalAllocator
import com.example.risk.CircuitBreaker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID

data class TradingUiState(
    val config: EngineConfig = EngineConfig(),
    val walletStatus: HyperliquidWalletStatus = HyperliquidWalletStatus(),
    val market: MarketSnapshot = MarketSnapshot(),
    val regime: RegimeDecision = RegimeDecision(),
    val liquidityTelemetry: LiquidityTelemetry = LiquidityTelemetry(),
    val latencyTelemetry: LatencyTelemetry = LatencyTelemetry(),
    val gridState: GridState = GridState(),
    val capital: CapitalSnapshot = CapitalSnapshot(),
    val circuitBreaker: CircuitBreakerState = CircuitBreakerState(),
    val positions: List<ActivePosition> = emptyList(),
    val pendingOrders: List<PendingOrder> = emptyList(),
    val orphanReport: OrphanCleanReport = OrphanCleanReport(),
    val recentProposals: List<OrderProposal> = emptyList(),
    val totalRealizedPnlUsd: Double = 0.0
)

/**
 * Process-wide 24/7 Independent Worker Runtime.
 * Keeps Hyperliquid L1 WebSocket, RAM StateBuffer, Regime Orchestrator, 3 Strategy Engines,
 * 40/25/15/20 Capital Arbitrator, 4h Circuit Breaker, Atomic Order Router, and 30s Orphan Cleaner
 * running autonomously even when the UI Activity is closed or backgrounded.
 */
class TradingEngineRuntime private constructor(appContext: Context) {

    private val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val repository = TradingRepository(
        dao = TradingDatabase.getInstance(appContext).tradingDao(),
        configStore = ConfigPreferencesStore(appContext)
    )

    private val hlClient = HyperliquidClient(isMainnet = true)
    private val stateBuffer = StateBuffer()
    private val orchestrator = RegimeOrchestrator()
    private val liquidityEngine = LiquidityEngine()
    private val latencyEngine = LatencyEngine()
    private val gridEngine = GridEngine()
    private val capitalAllocator = CapitalAllocator()
    private val circuitBreaker = CircuitBreaker()

    private val orderRouter = OrderRouter(
        hlClient = hlClient,
        onTradeClosed = { event ->
            ioScope.launch {
                repository.recordClosedTrade(event)
                val cur = _config.value
                val updatedEquity = (cur.totalEquityUsd + event.netPnlUsd).coerceAtLeast(100.0)
                val breakerAlert = circuitBreaker.onTradeClosed(
                    engine = event.engine,
                    netPnlUsd = event.netPnlUsd,
                    newEquityUsd = updatedEquity,
                    config = cur
                )
                if (breakerAlert != null) {
                    logAsync("CIRCUIT BREAKER", breakerAlert)
                }
                val newCfg = cur.copy(totalEquityUsd = updatedEquity)
                _config.value = newCfg
                repository.saveConfig(newCfg)
            }
        },
        onExecutionLog = { msg -> logAsync("L1 EXEC", msg) }
    )

    private val orphanCleaner = OrphanCleaner(
        orderRouter = orderRouter,
        onLog = { msg -> logAsync("HIGIENE", msg) }
    )

    private val wsManager = WsManager(
        stateBuffer = stateBuffer,
        hlClient = hlClient,
        onEventLog = { msg -> logAsync("HL L1 WS", msg) }
    )

    private val _config = MutableStateFlow(EngineConfig())
    private val _uiState = MutableStateFlow(TradingUiState())
    val uiState: StateFlow<TradingUiState> = _uiState.asStateFlow()

    val tradeHistory: Flow<List<TradeRecordEntity>> = repository.recentTrades
    val auditLogs: Flow<List<EngineLogEntity>> = repository.recentLogs

    private val lastProposals = ArrayDeque<OrderProposal>()
    private var previousRegime: RegimeDecision? = null
    @Volatile private var started = false

    @Synchronized
    fun ensureStarted(fromForegroundWorker: Boolean = false) {
        if (fromForegroundWorker) {
            wsManager.setWorker24x7Status(true)
        }
        if (started) return
        started = true

        ioScope.launch {
            val savedConfig = repository.configFlow.first()
            _config.value = savedConfig
            hlClient.isMainnet = savedConfig.isMainnet
            circuitBreaker.syncDailyStartEquity(savedConfig.totalEquityUsd)

            // Sync real on-chain equity if master/agent account is configured (never overwrites with 0 on error)
            val liveAccount = hlClient.fetchClearinghouseState()
            val effectiveConfig = if (liveAccount != null && liveAccount.equityUsd > 0.0) {
                logAsync("BÓVEDA L1", "Balance sincronizado desde Hyperliquid L1: $${String.format("%,.2f", liveAccount.equityUsd)}")
                savedConfig.copy(totalEquityUsd = liveAccount.equityUsd)
            } else savedConfig

            _config.value = effectiveConfig
            _uiState.value = _uiState.value.copy(
                config = effectiveConfig,
                walletStatus = hlClient.getWalletStatus(),
                circuitBreaker = circuitBreaker.state.value
            )

            wsManager.start(
                symbol = effectiveConfig.selectedSymbol,
                mainnet = effectiveConfig.isMainnet,
                maxLatencyLimitMs = effectiveConfig.maxLatencyMs
            )
            orphanCleaner.start()
        }

        // Observe persisted realized PnL
        workerScope.launch {
            repository.recentTrades.collect { trades ->
                _uiState.value = _uiState.value.copy(totalRealizedPnlUsd = trades.sumOf { it.netPnlUsd })
            }
        }

        // Observe orphan cleaner countdown
        workerScope.launch {
            orphanCleaner.report.collect { report ->
                _uiState.value = _uiState.value.copy(orphanReport = report)
            }
        }

        // Observe circuit breaker state
        workerScope.launch {
            circuitBreaker.state.collect { cb ->
                _uiState.value = _uiState.value.copy(circuitBreaker = cb)
            }
        }

        // Periodic 30s on-chain account balance refresh (strictly ignores zero/failed responses to preserve RAM state)
        ioScope.launch {
            while (isActive) {
                delay(30_000L)
                val acct = hlClient.fetchClearinghouseState()
                if (acct != null && acct.equityUsd > 0.0) {
                    val updated = _config.value.copy(totalEquityUsd = acct.equityUsd)
                    _config.value = updated
                }
            }
        }

        // Main Reactive Hot-Path RAM Loop (decoupled from UI thread)
        workerScope.launch {
            wsManager.snapshot.collect { snapshot ->
                processPipelineCycle(snapshot)
            }
        }
    }

    fun setForegroundWorkerFlag(active: Boolean) {
        wsManager.setWorker24x7Status(active)
    }

    private fun processPipelineCycle(snapshot: MarketSnapshot) {
        val cfg = _config.value

        // 1. Live position exit management (SL / TP1 50% + BE / TP2 ATR Trailing / IOC timeout)
        orderRouter.onMarketTick(snapshot)

        // 2. Central Regime Orchestrator (RANGO / IMPULSO / CAOS 180s / TRANSICIÓN)
        val regime = orchestrator.evaluate(snapshot, cfg)
        if (previousRegime?.regime != regime.regime) {
            logAsync("ORQUESTADOR", "Régimen -> ${regime.regime.name} | ${regime.reason}")
            previousRegime = regime
        }

        // 3. Evaluate all 3 native Hyperliquid L1 Strategy Engines
        val liqResult = liquidityEngine.evaluate(snapshot, regime, stateBuffer, cfg)
        val latResult = latencyEngine.evaluate(snapshot, regime, cfg)
        val gridResult = gridEngine.evaluate(snapshot, regime, stateBuffer, cfg)

        if (gridResult.cancelAllGridOrders) {
            orderRouter.cancelPendingGridOrders(snapshot.symbol, null)
            logAsync("GRILLA ALO", gridResult.state.statusText)
        }

        val proposals = listOfNotNull(latResult.proposal, liqResult.proposal, gridResult.proposal)
        if (proposals.isNotEmpty()) {
            proposals.forEach { p ->
                if (lastProposals.size >= 15) lastProposals.removeLast()
                lastProposals.addFirst(p)
            }
        }

        // 4. Capital Arbitrator + 4h Circuit Breaker + Native Hyperliquid Execution
        if (cfg.autoExecute && !cfg.killSwitchActive && !snapshot.health.halted && proposals.isNotEmpty()) {
            val decisions = capitalAllocator.resolveAndAllocate(
                proposals = proposals,
                activePositions = orderRouter.positions.value,
                regime = regime.regime,
                config = cfg,
                atrPercent1h = snapshot.indicators.atrPercent1h,
                assetMeta = snapshot.assetMeta,
                circuitBreaker = circuitBreaker
            )
            for (d in decisions) {
                if (d.approved) {
                    orderRouter.executeAllocation(d, cfg)
                } else if (d.rejectionReason != null) {
                    logAsync("ÁRBITRO", "${d.proposal.engine.label} rechazada: ${d.rejectionReason}")
                }
            }
        }

        val positions = orderRouter.positions.value
        val pending = orderRouter.pendingOrders.value
        val capital = capitalAllocator.computeCapitalSnapshot(
            config = cfg,
            activePositions = positions,
            atrPercent1h = snapshot.indicators.atrPercent1h,
            maxAssetLeverage = snapshot.assetMeta.maxLeverage
        )

        _uiState.value = _uiState.value.copy(
            config = cfg,
            walletStatus = hlClient.getWalletStatus(),
            market = snapshot,
            regime = regime,
            liquidityTelemetry = liqResult.telemetry,
            latencyTelemetry = latResult.telemetry,
            gridState = gridResult.state,
            capital = capital,
            circuitBreaker = circuitBreaker.state.value,
            positions = positions,
            pendingOrders = pending,
            recentProposals = lastProposals.toList()
        )
    }

    fun selectSymbol(symbol: TradingSymbol) {
        val current = _config.value
        if (current.selectedSymbol == symbol) return
        val updated = current.copy(selectedSymbol = symbol)
        _config.value = updated
        gridEngine.reset()
        orchestrator.resetLock()
        wsManager.start(symbol, updated.isMainnet, updated.maxLatencyMs)
        ioScope.launch { repository.saveConfig(updated) }
    }

    fun setMainnet(mainnet: Boolean) {
        val current = _config.value
        if (current.isMainnet == mainnet) return
        val updated = current.copy(isMainnet = mainnet)
        _config.value = updated
        hlClient.isMainnet = mainnet
        gridEngine.reset()
        orchestrator.resetLock()
        wsManager.start(updated.selectedSymbol, mainnet, updated.maxLatencyMs)
        ioScope.launch { repository.saveConfig(updated) }
    }

    fun toggleAutoExecute() {
        val current = _config.value
        val updated = current.copy(
            autoExecute = !current.autoExecute,
            killSwitchActive = if (!current.autoExecute) false else current.killSwitchActive
        )
        _config.value = updated
        logAsync("CONTROL", if (updated.autoExecute) "El Imperio ARMADO — ejecución autónoma L1" else "Motores en PAUSA")
        ioScope.launch { repository.saveConfig(updated) }
    }

    fun triggerKillSwitch() {
        val updated = _config.value.copy(autoExecute = false, killSwitchActive = true)
        _config.value = updated
        orderRouter.flattenAllPositions("PARADA TOTAL (Kill Switch)")
        gridEngine.reset()
        refreshPositionsNow()
        ioScope.launch { repository.saveConfig(updated) }
    }

    fun resetCircuitBreaker() {
        circuitBreaker.resetAll(_config.value.totalEquityUsd)
        logAsync("CIRCUIT BREAKER", "Bloqueo de 4h reiniciado manualmente por el Jefe.")
    }

    fun closePosition(positionId: String) {
        val snap = _uiState.value.market
        val livePx = snap.midPrice.takeIf { it > 0.0 } ?: snap.markPrice
        orderRouter.closePositionManually(positionId, livePx)
        refreshPositionsNow()
    }

    fun flattenAll() {
        orderRouter.flattenAllPositions("Cierre masivo manual L1")
        refreshPositionsNow()
    }

    fun runOrphanCleanNow() {
        val cleaned = orphanCleaner.runSweepNow()
        logAsync("HIGIENE", "Barrido manual L1 completado: $cleaned huérfanas canceladas.")
        refreshPositionsNow()
    }

    fun dispatchTacticalOrder(side: OrderSide, engine: EngineType) {
        val state = _uiState.value
        val snap = state.market
        val livePx = snap.midPrice.takeIf { it > 0.0 } ?: snap.markPrice
        if (livePx <= 0.0) {
            logAsync("L1 EXEC", "Esperando precio en vivo de Hyperliquid L1.")
            return
        }

        val atr5m = snap.indicators.atr5m.takeIf { it > 0.0 } ?: (livePx * 0.004)
        val stopDist = maxOf(1.25 * atr5m, livePx * 0.0035)
        val sl = if (side == OrderSide.LONG) livePx - stopDist else livePx + stopDist
        val tp1 = if (side == OrderSide.LONG) livePx + (1.5 * stopDist) else livePx - (1.5 * stopDist)

        // Enforce TIF rule: Alo (Post-Only) for Grid & Liquidity, IOC for Latency/Impulse
        val tif = if (engine == EngineType.LATENCY) OrderTif.IOC else OrderTif.ALO
        val tick = snap.assetMeta.precision.tickSize
        val entryPx = when (tif) {
            OrderTif.ALO -> if (side == OrderSide.LONG) (snap.dom.bestBid.takeIf { it > 0.0 } ?: (livePx - tick)) else (snap.dom.bestAsk.takeIf { it > 0.0 } ?: (livePx + tick))
            OrderTif.IOC -> if (side == OrderSide.LONG) (snap.dom.bestAsk.takeIf { it > 0.0 } ?: livePx) + tick else (snap.dom.bestBid.takeIf { it > 0.0 } ?: livePx) - tick
            OrderTif.GTC -> livePx
        }

        val proposal = OrderProposal(
            id = "TAC-${UUID.randomUUID().toString().take(6)}",
            symbol = snap.symbol,
            engine = engine,
            side = side,
            tif = tif,
            entryPrice = entryPx,
            stopLoss = sl,
            takeProfit1 = tp1,
            takeProfit2Target = if (side == OrderSide.LONG) livePx + 3.0 * stopDist else livePx - 3.0 * stopDist,
            confidence = 0.90,
            maxHoldingSeconds = if (engine == EngineType.LATENCY) LatencyEngine.MAX_HOLDING_SECONDS else null,
            rationale = "Táctica directa Hyperliquid L1 (${tif.displayLabel})"
        )

        val effectiveRegime = if (engine == EngineType.GRID) MarketRegime.RANGE else state.regime.regime
        val decisions = capitalAllocator.resolveAndAllocate(
            proposals = listOf(proposal),
            activePositions = orderRouter.positions.value,
            regime = effectiveRegime,
            config = state.config,
            atrPercent1h = snap.indicators.atrPercent1h,
            assetMeta = snap.assetMeta,
            circuitBreaker = circuitBreaker,
            bypassAntiDup = true
        )
        decisions.firstOrNull()?.let { d ->
            if (d.approved) {
                orderRouter.executeAllocation(d, state.config)
                refreshPositionsNow()
            } else {
                logAsync("ÁRBITRO", "Táctica rechazada: ${d.rejectionReason}")
            }
        }
    }

    fun updateConfig(transform: (EngineConfig) -> EngineConfig) {
        val prev = _config.value
        val next = transform(prev)
        _config.value = next
        if (prev.maxLatencyMs != next.maxLatencyMs) {
            wsManager.updateMaxLatency(next.maxLatencyMs)
        }
        val cap = capitalAllocator.computeCapitalSnapshot(
            next,
            orderRouter.positions.value,
            _uiState.value.market.indicators.atrPercent1h,
            _uiState.value.market.assetMeta.maxLeverage
        )
        _uiState.value = _uiState.value.copy(config = next, capital = cap)
        ioScope.launch { repository.saveConfig(next) }
    }

    fun resetConfigDefaults() {
        ioScope.launch {
            repository.resetConfigDefaults()
            val def = EngineConfig()
            _config.value = def
            hlClient.isMainnet = def.isMainnet
            wsManager.start(def.selectedSymbol, def.isMainnet, def.maxLatencyMs)
            logAsync("CONFIG", "Umbrales maestros restaurados (Hyperliquid L1 + P90 + Breaker 4h).")
        }
    }

    fun clearTradeHistory() {
        ioScope.launch {
            repository.clearTrades()
            logAsync("HISTORIAL", "Registro local limpiado.")
        }
    }

    private fun refreshPositionsNow() {
        val cfg = _config.value
        val positions = orderRouter.positions.value
        val pending = orderRouter.pendingOrders.value
        val cap = capitalAllocator.computeCapitalSnapshot(
            cfg,
            positions,
            _uiState.value.market.indicators.atrPercent1h,
            _uiState.value.market.assetMeta.maxLeverage
        )
        _uiState.value = _uiState.value.copy(
            config = cfg,
            positions = positions,
            pendingOrders = pending,
            capital = cap
        )
    }

    private fun logAsync(category: String, message: String) {
        ioScope.launch {
            repository.logEvent(category, message)
        }
    }

    companion object {
        @Volatile
        private var INSTANCE: TradingEngineRuntime? = null

        fun getInstance(context: Context): TradingEngineRuntime {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: TradingEngineRuntime(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}
