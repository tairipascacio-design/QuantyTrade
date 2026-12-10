package com.example.worker

import android.content.Context
import com.example.core.ActivePosition
import com.example.core.CapitalSnapshot
import com.example.core.CircuitBreakerState
import com.example.core.EngineConfig
import com.example.core.EngineType
import com.example.core.GridState
import com.example.core.HyperliquidAssetMeta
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
import com.example.core.TradingSymbol
import com.example.core.UniverseRadarScanner
import com.example.core.UniverseRadarState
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
import com.example.risk.MultiAssetCandidate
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
import java.util.concurrent.ConcurrentHashMap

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
    val radar: UniverseRadarState = UniverseRadarState(),
    val positions: List<ActivePosition> = emptyList(),
    val pendingOrders: List<PendingOrder> = emptyList(),
    val orphanReport: OrphanCleanReport = OrphanCleanReport(),
    val recentProposals: List<OrderProposal> = emptyList(),
    val totalRealizedPnlUsd: Double = 0.0
)

/**
 * Process-wide 24/7 Independent Multi-Token Worker Runtime (driven by TradingEngineService).
 * - Polls Hyperliquid L1 POST /info {"type":"metaAndAssetCtxs"} every 5s across ALL perpetuals.
 * - Filters illiquid pairs (< $5M 24h Vol or < $1M OI) and ranks Top 10 dynamically.
 * - Dynamically subscribes/unsubscribes Hyperliquid L1 WS l2Book & trades over Top 10 + open positions.
 * - Maintains independent StateBuffer + RegimeOrchestrator + 3 Strategy Engines per active token.
 * - Arbitrates multi-token proposals with max 4 simultaneous positions, max 1 per token,
 *   and (Confidence + P90 Score) × Historical Engine Profit Factor prioritization.
 */
class TradingEngineRuntime private constructor(appContext: Context) {

    private class TokenEngineCluster {
        val orchestrator = RegimeOrchestrator()
        val liquidityEngine = LiquidityEngine()
        val latencyEngine = LatencyEngine()
        val gridEngine = GridEngine()
        @Volatile var lastRegime: RegimeDecision = RegimeDecision()
        @Volatile var lastLiquidityTelemetry: LiquidityTelemetry = LiquidityTelemetry()
        @Volatile var lastLatencyTelemetry: LatencyTelemetry = LatencyTelemetry()
        @Volatile var lastGridState: GridState = GridState()
    }

    private val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val repository = TradingRepository(
        dao = TradingDatabase.getInstance(appContext).tradingDao(),
        configStore = ConfigPreferencesStore(appContext)
    )

    private val hlClient = HyperliquidClient(isMainnet = true)
    private val radarScanner = UniverseRadarScanner()
    private val capitalAllocator = CapitalAllocator()
    private val circuitBreaker = CircuitBreaker()
    private val clustersByCoin = ConcurrentHashMap<String, TokenEngineCluster>()
    private val latestUniverseByCoin = ConcurrentHashMap<String, HyperliquidAssetMeta>()

    @Volatile private var engineProfitFactors: Map<EngineType, Double> = CapitalAllocator.DEFAULT_PROFIT_FACTORS
    @Volatile private var latestRadarState: UniverseRadarState = UniverseRadarState()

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
        hlClient = hlClient,
        onEventLog = { msg -> logAsync("HL L1 WS", msg) }
    )

    private val _config = MutableStateFlow(EngineConfig())
    private val _uiState = MutableStateFlow(TradingUiState())
    val uiState: StateFlow<TradingUiState> = _uiState.asStateFlow()

    val tradeHistory: Flow<List<TradeRecordEntity>> = repository.recentTrades
    val auditLogs: Flow<List<EngineLogEntity>> = repository.recentLogs

    private val lastProposals = ArrayDeque<OrderProposal>()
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
            startGlobalUniverseRadarLoop()
        }

        // Observe persisted realized PnL & update historical Engine Profit Factors dynamically
        workerScope.launch {
            repository.recentTrades.collect { trades ->
                engineProfitFactors = computeHistoricalProfitFactors(trades)
                _uiState.value = _uiState.value.copy(
                    totalRealizedPnlUsd = trades.sumOf { it.netPnlUsd },
                    radar = latestRadarState.copy(engineProfitFactors = engineProfitFactors)
                )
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

        // Periodic 30s on-chain account balance refresh (never overwrites with 0 on failure)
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

        // Main Reactive Multi-Token RAM Hot-Path Loop (decoupled from UI thread)
        workerScope.launch {
            wsManager.multiSnapshots.collect { snapshotsByCoin ->
                if (snapshotsByCoin.isNotEmpty()) {
                    processMultiTokenCycle(snapshotsByCoin)
                }
            }
        }
    }

    /**
     * 5-second Global Hyperliquid L1 Universe Radar (POST /info {"type":"metaAndAssetCtxs"}).
     * Filters pairs < $5M 24h volume or < $1M OI, ranks Top 10, and reconciles WS funnel subscriptions.
     */
    private fun startGlobalUniverseRadarLoop() {
        ioScope.launch {
            while (isActive) {
                try {
                    val universe = hlClient.fetchAllPerpAssetsMetaAndCtxs()
                    if (universe.isNotEmpty()) {
                        latestUniverseByCoin.clear()
                        for (meta in universe) {
                            latestUniverseByCoin[meta.coin] = meta
                        }

                        val activePosList = orderRouter.positions.value
                        val openPosByCoin = activePosList.associateBy { it.coin }
                        val openPositionCoins = openPosByCoin.keys

                        val regimesByCoin = clustersByCoin.mapValues { it.value.lastRegime.regime }
                        val p90ByCoin = wsManager.multiSnapshots.value.mapValues { it.value.p90.p90DislocationPct }

                        val preRadar = radarScanner.scanAndRank(
                            universe = universe,
                            nowMs = System.currentTimeMillis(),
                            regimesByCoin = regimesByCoin,
                            p90ByCoin = p90ByCoin,
                            subscribedCoins = wsManager.getSubscribedCoins(),
                            openPositionsByCoin = openPosByCoin
                        )

                        val top10Coins = preRadar.top10Tokens.map { it.coin }.toSet()

                        // Reconcile dynamic WS l2Book + trades funnel (openPositionCoins are NEVER unsubscribed)
                        wsManager.updateFunnelTargets(
                            top10Coins = top10Coins,
                            openPositionCoins = openPositionCoins,
                            universeMeta = latestUniverseByCoin
                        )

                        // Prune engine clusters for coins no longer in funnel to keep RAM lean
                        val activeFunnel = wsManager.getSubscribedCoins() + openPositionCoins + wsManager.getFocusedCoin()
                        clustersByCoin.keys.retainAll(activeFunnel)

                        val refreshedRadar = preRadar.copy(
                            subscribedCoins = wsManager.getSubscribedCoins(),
                            top10Tokens = preRadar.top10Tokens.map { tok ->
                                val pos = openPosByCoin[tok.coin]
                                tok.copy(
                                    isSubscribedWs = wsManager.getSubscribedCoins().contains(tok.coin),
                                    hasOpenPosition = pos != null,
                                    activePositionSide = pos?.side,
                                    activePositionEngine = pos?.engine,
                                    regime = clustersByCoin[tok.coin]?.lastRegime?.regime ?: tok.regime
                                )
                            },
                            engineProfitFactors = engineProfitFactors
                        )
                        latestRadarState = refreshedRadar
                        _uiState.value = _uiState.value.copy(radar = refreshedRadar)
                    }
                } catch (_: Exception) {
                    // Fail-closed: preserve last valid radar state in RAM on transient network error
                }
                delay(UniverseRadarScanner.SCAN_INTERVAL_MS)
            }
        }
    }

    fun setForegroundWorkerFlag(active: Boolean) {
        wsManager.setWorker24x7Status(active)
    }

    private fun processMultiTokenCycle(snapshotsByCoin: Map<String, MarketSnapshot>) {
        val cfg = _config.value
        val candidates = ArrayList<MultiAssetCandidate>()

        // 1. Evaluate every active token in the funnel in isolation with its own RAM StateBuffer & engine cluster
        for ((coin, snapshot) in snapshotsByCoin) {
            // Update open position SL / TP1 / TP2 Trailing Stop / IOC timeout on this token's live tick
            orderRouter.onMarketTick(snapshot)

            val cluster = clustersByCoin.getOrPut(coin) { TokenEngineCluster() }
            val buffer = wsManager.getStateBuffer(coin)

            val prevRegime = cluster.lastRegime.regime
            val regime = cluster.orchestrator.evaluate(snapshot, cfg)
            cluster.lastRegime = regime
            if (prevRegime != regime.regime && coin == wsManager.getFocusedCoin()) {
                logAsync("ORQUESTADOR", "$coin Régimen -> ${regime.regime.name} | ${regime.reason}")
            }

            val liqResult = cluster.liquidityEngine.evaluate(snapshot, regime, buffer, cfg)
            val latResult = cluster.latencyEngine.evaluate(snapshot, regime, cfg)
            val gridResult = cluster.gridEngine.evaluate(snapshot, regime, buffer, cfg)

            cluster.lastLiquidityTelemetry = liqResult.telemetry
            cluster.lastLatencyTelemetry = latResult.telemetry
            cluster.lastGridState = gridResult.state

            if (gridResult.cancelAllGridOrders) {
                orderRouter.cancelPendingGridOrders(coin, null)
                logAsync("GRILLA ALO", "$coin: ${gridResult.state.statusText}")
            }

            val tokenProposals = listOfNotNull(latResult.proposal, liqResult.proposal, gridResult.proposal)
            for (p in tokenProposals) {
                if (lastProposals.size >= 20) lastProposals.removeLast()
                lastProposals.addFirst(p)
                candidates.add(
                    MultiAssetCandidate(
                        proposal = p,
                        assetMeta = snapshot.assetMeta,
                        regime = regime.regime,
                        atrPercent1h = snapshot.indicators.atrPercent1h
                    )
                )
            }
        }

        // 2. Multi-Asset Arbitration across ALL Top 10 candidates
        //    Enforces MAX 4 simultaneous positions account-wide, MAX 1 position per token,
        //    and prioritizes highest (Score + P90) × Engine Historical Profit Factor.
        val focusedSnap = snapshotsByCoin[wsManager.getFocusedCoin()] ?: wsManager.snapshot.value
        if (cfg.autoExecute && !cfg.killSwitchActive && !focusedSnap.health.halted && candidates.isNotEmpty()) {
            val decisions = capitalAllocator.resolveMultiAssetAllocations(
                candidates = candidates,
                activePositions = orderRouter.positions.value,
                config = cfg,
                engineProfitFactors = engineProfitFactors,
                circuitBreaker = circuitBreaker
            )
            for (d in decisions) {
                if (d.approved) {
                    orderRouter.executeAllocation(d, cfg)
                } else if (d.rejectionReason != null && !d.rejectionReason.startsWith("Cooldown")) {
                    logAsync("ÁRBITRO", "${d.proposal.coin} ${d.proposal.engine.label} rechazada: ${d.rejectionReason}")
                }
            }
        }

        // 3. Publish UI state for focused token + live global radar with updated regimes & active position badges
        val positions = orderRouter.positions.value
        val pending = orderRouter.pendingOrders.value
        val openPosByCoin = positions.associateBy { it.coin }

        val focusedCoin = wsManager.getFocusedCoin()
        val focusedCluster = clustersByCoin[focusedCoin]
        val capital = capitalAllocator.computeCapitalSnapshot(
            config = cfg,
            activePositions = positions,
            atrPercent1h = focusedSnap.indicators.atrPercent1h,
            maxAssetLeverage = focusedSnap.assetMeta.maxLeverage
        )

        val liveRadar = latestRadarState.copy(
            subscribedCoins = wsManager.getSubscribedCoins(),
            top10Tokens = latestRadarState.top10Tokens.map { tok ->
                val snap = snapshotsByCoin[tok.coin]
                val pos = openPosByCoin[tok.coin]
                tok.copy(
                    markPx = snap?.midPrice?.takeIf { it > 0.0 } ?: tok.markPx,
                    p90DislocationPct = snap?.p90?.p90DislocationPct ?: tok.p90DislocationPct,
                    regime = clustersByCoin[tok.coin]?.lastRegime?.regime ?: tok.regime,
                    isSubscribedWs = wsManager.getSubscribedCoins().contains(tok.coin),
                    hasOpenPosition = pos != null,
                    activePositionSide = pos?.side,
                    activePositionEngine = pos?.engine
                )
            },
            engineProfitFactors = engineProfitFactors
        )
        latestRadarState = liveRadar

        _uiState.value = _uiState.value.copy(
            config = cfg,
            walletStatus = hlClient.getWalletStatus(),
            market = focusedSnap,
            regime = focusedCluster?.lastRegime ?: RegimeDecision(),
            liquidityTelemetry = focusedCluster?.lastLiquidityTelemetry ?: LiquidityTelemetry(),
            latencyTelemetry = focusedCluster?.lastLatencyTelemetry ?: LatencyTelemetry(),
            gridState = focusedCluster?.lastGridState ?: GridState(),
            capital = capital,
            circuitBreaker = circuitBreaker.state.value,
            radar = liveRadar,
            positions = positions,
            pendingOrders = pending,
            recentProposals = lastProposals.toList()
        )
    }

    private fun computeHistoricalProfitFactors(trades: List<TradeRecordEntity>): Map<EngineType, Double> {
        val result = HashMap<EngineType, Double>(EngineType.entries.size)
        for (engine in EngineType.entries) {
            val engineTrades = trades.filter { it.engine == engine.label }
            val prior = CapitalAllocator.DEFAULT_PROFIT_FACTORS[engine] ?: 1.3
            if (engineTrades.isEmpty()) {
                result[engine] = prior
                continue
            }
            val grossProfit = engineTrades.filter { it.netPnlUsd > 0.0 }.sumOf { it.netPnlUsd }
            val grossLoss = engineTrades.filter { it.netPnlUsd < 0.0 }.sumOf { kotlin.math.abs(it.netPnlUsd) }
            val rawPf = when {
                grossLoss > 1e-6 -> grossProfit / grossLoss
                grossProfit > 0.0 -> 2.5
                else -> prior
            }
            // Bayesian smoothing with prior until 10 closed trades exist for this engine
            val weight = (engineTrades.size.toDouble() / 10.0).coerceIn(0.0, 1.0)
            result[engine] = ((rawPf * weight) + (prior * (1.0 - weight))).coerceIn(0.5, 4.0)
        }
        return result
    }

    fun selectSymbol(symbol: TradingSymbol) {
        val current = _config.value
        val updated = current.copy(selectedSymbol = symbol)
        _config.value = updated
        wsManager.focusCoin(symbol.hyperliquidCoin)
        ioScope.launch { repository.saveConfig(updated) }
    }

    /**
     * Focuses ANY token discovered by the Global Radar in the main chart without resetting the WS funnel.
     */
    fun focusCoin(coin: String) {
        val clean = coin.trim().uppercase()
        if (clean.isEmpty()) return
        val matchedSymbol = TradingSymbol.entries.firstOrNull { it.hyperliquidCoin.equals(clean, ignoreCase = true) }
        if (matchedSymbol != null && matchedSymbol != _config.value.selectedSymbol) {
            val updated = _config.value.copy(selectedSymbol = matchedSymbol)
            _config.value = updated
            ioScope.launch { repository.saveConfig(updated) }
        }
        wsManager.focusCoin(clean)
        logAsync("RADAR L1", "Foco táctico cambiado a $clean-PERP")
    }

    fun setMainnet(mainnet: Boolean) {
        val current = _config.value
        if (current.isMainnet == mainnet) return
        val updated = current.copy(isMainnet = mainnet)
        _config.value = updated
        hlClient.isMainnet = mainnet
        radarScanner.reset()
        clustersByCoin.clear()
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
        logAsync("CONTROL", if (updated.autoExecute) "El Imperio ARMADO — Radar Multi-Token L1 autónomo" else "Motores en PAUSA")
        ioScope.launch { repository.saveConfig(updated) }
    }

    fun triggerKillSwitch() {
        val updated = _config.value.copy(autoExecute = false, killSwitchActive = true)
        _config.value = updated
        orderRouter.flattenAllPositions("PARADA TOTAL (Kill Switch)")
        clustersByCoin.values.forEach { it.gridEngine.reset() }
        refreshPositionsNow()
        ioScope.launch { repository.saveConfig(updated) }
    }

    fun resetCircuitBreaker() {
        circuitBreaker.resetAll(_config.value.totalEquityUsd)
        logAsync("CIRCUIT BREAKER", "Bloqueo de 4h reiniciado manualmente por el Jefe.")
    }

    fun closePosition(positionId: String) {
        val pos = orderRouter.positions.value.firstOrNull { it.id == positionId }
        val tokenSnap = pos?.let { wsManager.multiSnapshots.value[it.coin] } ?: _uiState.value.market
        val livePx = tokenSnap.midPrice.takeIf { it > 0.0 } ?: tokenSnap.markPrice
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
            logAsync("L1 EXEC", "Esperando precio en vivo de ${snap.coin} en Hyperliquid L1.")
            return
        }

        val atr5m = snap.indicators.atr5m.takeIf { it > 0.0 } ?: (livePx * 0.004)
        val stopDist = maxOf(1.25 * atr5m, livePx * 0.0035)
        val sl = if (side == OrderSide.LONG) livePx - stopDist else livePx + stopDist
        val tp1 = if (side == OrderSide.LONG) livePx + (1.5 * stopDist) else livePx - (1.5 * stopDist)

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
            coin = snap.coin,
            engine = engine,
            side = side,
            tif = tif,
            entryPrice = entryPx,
            stopLoss = sl,
            takeProfit1 = tp1,
            takeProfit2Target = if (side == OrderSide.LONG) livePx + 3.0 * stopDist else livePx - 3.0 * stopDist,
            confidence = 0.90,
            p90Score = 1.0,
            maxHoldingSeconds = if (engine == EngineType.LATENCY) LatencyEngine.MAX_HOLDING_SECONDS else null,
            rationale = "Táctica directa ${snap.coin} L1 (${tif.displayLabel})"
        )

        val effectiveRegime = if (engine == EngineType.GRID) MarketRegime.RANGE else state.regime.regime
        val decisions = capitalAllocator.resolveMultiAssetAllocations(
            candidates = listOf(
                MultiAssetCandidate(
                    proposal = proposal,
                    assetMeta = snap.assetMeta,
                    regime = effectiveRegime,
                    atrPercent1h = snap.indicators.atrPercent1h
                )
            ),
            activePositions = orderRouter.positions.value,
            config = state.config,
            engineProfitFactors = engineProfitFactors,
            circuitBreaker = circuitBreaker,
            bypassAntiDup = true
        )
        decisions.firstOrNull()?.let { d ->
            if (d.approved) {
                orderRouter.executeAllocation(d, state.config)
                refreshPositionsNow()
            } else {
                logAsync("ÁRBITRO", "Táctica ${snap.coin} rechazada: ${d.rejectionReason}")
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
            radarScanner.reset()
            clustersByCoin.clear()
            wsManager.start(def.selectedSymbol, def.isMainnet, def.maxLatencyMs)
            logAsync("CONFIG", "Umbrales maestros restaurados (Radar Multi-Token L1 + P90 + Breaker 4h).")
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
