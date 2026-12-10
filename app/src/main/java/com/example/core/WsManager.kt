package com.example.core

import android.util.Log
import com.example.hyperliquid.HyperliquidClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.min

/**
 * Layer 1: 100% Native Hyperliquid L1 Multi-Token Funnel WebSocket + Info Ingestion Manager.
 * Zero external exchanges.
 *
 * Dynamic Funnel Subscription:
 * - Dynamically subscribes l2Book + trades for the Top 10 Radar tokens + any token with an active open position
 *   (open position coins are NEVER unsubscribed until closed) + the UI-focused token.
 * - Dynamically unsubscribes tokens that drop out of Top 10 to respect Hyperliquid rate-limits and save RAM/battery.
 * - Maintains an independent RAM StateBuffer per active token so RegimeOrchestrator, the 3 engines,
 *   and P90 auto-calibration evaluate every token in isolation.
 *
 * Fail-Closed (HALTED):
 * - If heartbeat/ping latency > 250ms or WS drops -> enters HALTED (freezes new entries),
 *   reconnects with exponential backoff (1s -> 2s -> 4s -> 8s -> 16s -> 30s),
 *   and preserves every token's last valid RAM state without zeroing balances/prices/indicators.
 */
class WsManager(
    private val hlClient: HyperliquidClient,
    private val onEventLog: (String) -> Unit
) {
    private class TokenStreamContext(
        val coin: String,
        val stateBuffer: StateBuffer = StateBuffer()
    ) {
        @Volatile var assetMeta: HyperliquidAssetMeta = HyperliquidAssetMeta(coin = coin)
        @Volatile var markPrice: Double = 0.0
        @Volatile var oraclePrice: Double = 0.0
        @Volatile var midPrice: Double = 0.0
        @Volatile var fundingRateHourlyPct: Double = 0.0
        @Volatile var domSnapshot: DomSnapshot = DomSnapshot()

        @Volatile var prevMidPrice: Double = 0.0
        @Volatile var moveStartMs: Long = 0L
        @Volatile var tapeVelocityMs: Long = 0L
        @Volatile var tapeImpulseActive: Boolean = false
        @Volatile var candlesHydrated: Boolean = false
        @Volatile var hydrating: Boolean = false
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val wsClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false) // Managed explicitly via exponential backoff
        .build()

    private val tokenContexts = ConcurrentHashMap<String, TokenStreamContext>()
    private val subscribedFunnelCoins = ConcurrentHashMap.newKeySet<String>()
    private val candleSubscribedCoins = ConcurrentHashMap.newKeySet<String>()

    private val _snapshot = MutableStateFlow(MarketSnapshot())
    val snapshot: StateFlow<MarketSnapshot> = _snapshot.asStateFlow()

    private val _multiSnapshots = MutableStateFlow<Map<String, MarketSnapshot>>(emptyMap())
    val multiSnapshots: StateFlow<Map<String, MarketSnapshot>> = _multiSnapshots.asStateFlow()

    @Volatile private var focusedCoin: String = TradingSymbol.BTC.hyperliquidCoin
    @Volatile private var isMainnet: Boolean = true
    @Volatile private var maxLatencyMs: Long = 250L
    @Volatile private var worker24x7Active: Boolean = false

    @Volatile private var connectionState: ConnectionState = ConnectionState.CONNECTING
    @Volatile private var latencyMs: Long = 0L
    @Volatile private var lastMsgMs: Long = 0L
    @Volatile private var lastPingSentMs: Long = 0L
    @Volatile private var reconnectAttempt: Int = 0
    @Volatile private var nextBackoffSec: Int = 0

    @Volatile private var isRunning: Boolean = false
    @Volatile private var connectionEpoch: Long = 0L

    private var socket: WebSocket? = null
    private var heartbeatJob: Job? = null
    private var bootstrapJob: Job? = null
    private var reconnectJob: Job? = null

    fun setWorker24x7Status(active: Boolean) {
        worker24x7Active = active
        emitAllSnapshots()
    }

    fun getStateBuffer(coin: String): StateBuffer {
        return getOrCreateContext(coin).stateBuffer
    }

    fun getSubscribedCoins(): Set<String> = subscribedFunnelCoins.toSet()

    fun getFocusedCoin(): String = focusedCoin

    fun start(symbol: TradingSymbol, mainnet: Boolean = true, maxLatencyLimitMs: Long = 250L) {
        startCoin(symbol.hyperliquidCoin, mainnet, maxLatencyLimitMs)
    }

    fun startCoin(coin: String, mainnet: Boolean = true, maxLatencyLimitMs: Long = 250L) {
        val networkChanged = isMainnet != mainnet
        val wasRunning = isRunning
        focusedCoin = coin
        isMainnet = mainnet
        hlClient.isMainnet = mainnet
        maxLatencyMs = maxLatencyLimitMs
        isRunning = true

        if (networkChanged || !wasRunning) {
            val epoch = ++connectionEpoch
            closeSocketOnly()
            reconnectJob?.cancel()
            reconnectAttempt = 0
            nextBackoffSec = 0
            subscribedFunnelCoins.clear()
            candleSubscribedCoins.clear()
            if (networkChanged) {
                tokenContexts.clear()
            }
            getOrCreateContext(coin)
            connectionState = ConnectionState.CONNECTING
            emitAllSnapshots()

            val netName = if (mainnet) "Hyperliquid L1 Mainnet" else "Hyperliquid L1 Testnet"
            onEventLog("Enlazando 100% nativo a $netName (Radar Multi-Token • foco $coin)")

            bootstrapJob?.cancel()
            bootstrapJob = scope.launch {
                hydrateTokenCandles(coin, fullTimeframes = true, epoch = epoch)
                if (epoch == connectionEpoch && isRunning) {
                    connectHyperliquidWs(epoch)
                }
            }
            startHeartbeatLoop(epoch)
        } else {
            focusCoin(coin)
        }
    }

    /**
     * Switches the focused coin for UI chart inspection without tearing down active funnel subscriptions.
     */
    fun focusCoin(coin: String) {
        val prevFocus = focusedCoin
        focusedCoin = coin
        val ctx = getOrCreateContext(coin)
        val ws = socket
        if (ws != null && connectionState == ConnectionState.CONNECTED) {
            if (prevFocus != coin && candleSubscribedCoins.remove(prevFocus)) {
                sendCandleSubscriptions(ws, prevFocus, subscribe = false)
            }
            if (subscribedFunnelCoins.add(coin)) {
                sendFunnelSubscriptions(ws, coin, subscribe = true)
            }
            if (candleSubscribedCoins.add(coin)) {
                sendCandleSubscriptions(ws, coin, subscribe = true)
            }
        }
        if (!ctx.candlesHydrated) {
            val epoch = connectionEpoch
            scope.launch { hydrateTokenCandles(coin, fullTimeframes = true, epoch = epoch) }
        }
        emitAllSnapshots()
    }

    /**
     * Dynamically reconciles Hyperliquid L1 WebSocket l2Book & trades subscriptions with the
     * Top 10 Radar funnel + any open-position tokens (which are NEVER unsubscribed until closed).
     */
    fun updateFunnelTargets(
        top10Coins: Set<String>,
        openPositionCoins: Set<String>,
        universeMeta: Map<String, HyperliquidAssetMeta>
    ) {
        val desired = LinkedHashSet<String>(16).apply {
            add(focusedCoin)
            addAll(openPositionCoins)
            addAll(top10Coins)
        }

        val now = System.currentTimeMillis()
        // 1. Feed 5s universe scan meta (markPx, oraclePx, funding, OI, precision) into each desired token's RAM buffer
        for (coin in desired) {
            val ctx = getOrCreateContext(coin)
            val meta = universeMeta[coin]
            if (meta != null) {
                ctx.assetMeta = meta
                if (meta.markPx > 0.0) {
                    ctx.markPrice = meta.markPx
                    if (ctx.midPrice <= 0.0) ctx.midPrice = meta.markPx
                }
                if (meta.oraclePx > 0.0) ctx.oraclePrice = meta.oraclePx
                ctx.fundingRateHourlyPct = meta.fundingHourlyPct
                if (meta.openInterest > 0.0) {
                    ctx.stateBuffer.onOpenInterest(meta.openInterest, now)
                }
            }
        }

        // 2. Unsubscribe dropped coins (strictly preserving openPositionCoins and focusedCoin)
        val toDrop = subscribedFunnelCoins.filter { it !in desired }
        val ws = socket
        if (toDrop.isNotEmpty()) {
            for (dropCoin in toDrop) {
                subscribedFunnelCoins.remove(dropCoin)
                if (ws != null && connectionState == ConnectionState.CONNECTED) {
                    sendFunnelSubscriptions(ws, dropCoin, subscribe = false)
                }
                if (candleSubscribedCoins.remove(dropCoin) && ws != null && connectionState == ConnectionState.CONNECTED) {
                    sendCandleSubscriptions(ws, dropCoin, subscribe = false)
                }
                // Release RAM buffer for dropped token to conserve memory/battery
                tokenContexts.remove(dropCoin)
            }
            onEventLog("Embudo WS: desuscritos ${toDrop.joinToString(",")} (fuera del Top 10)")
        }

        // 3. Subscribe newly entered coins on live WS + queue throttled candle hydration
        val toAdd = desired.filter { it !in subscribedFunnelCoins }
        if (toAdd.isNotEmpty()) {
            for (addCoin in toAdd) {
                subscribedFunnelCoins.add(addCoin)
                if (ws != null && connectionState == ConnectionState.CONNECTED) {
                    sendFunnelSubscriptions(ws, addCoin, subscribe = true)
                }
            }
            onEventLog("Embudo WS: suscritos ${toAdd.joinToString(",")} (l2Book + trades)")

            val epoch = connectionEpoch
            scope.launch {
                for (addCoin in toAdd) {
                    if (epoch != connectionEpoch || !isRunning) break
                    val ctx = tokenContexts[addCoin] ?: continue
                    if (!ctx.candlesHydrated && !ctx.hydrating) {
                        hydrateTokenCandles(addCoin, fullTimeframes = (addCoin == focusedCoin), epoch = epoch)
                        delay(180L) // Respect Hyperliquid /info rate limits
                    }
                }
            }
        }

        emitAllSnapshots()
    }

    fun updateMaxLatency(limitMs: Long) {
        maxLatencyMs = limitMs
        emitAllSnapshots()
    }

    fun stop() {
        isRunning = false
        connectionEpoch++
        heartbeatJob?.cancel()
        bootstrapJob?.cancel()
        reconnectJob?.cancel()
        closeSocketOnly()
        subscribedFunnelCoins.clear()
        candleSubscribedCoins.clear()
        connectionState = ConnectionState.DISCONNECTED
        emitAllSnapshots()
    }

    private fun getOrCreateContext(coin: String): TokenStreamContext {
        return tokenContexts.getOrPut(coin) { TokenStreamContext(coin) }
    }

    private fun closeSocketOnly() {
        try {
            socket?.close(1000, "Resetting Hyperliquid WS")
        } catch (_: Exception) {}
        socket = null
    }

    private suspend fun hydrateTokenCandles(coin: String, fullTimeframes: Boolean, epoch: Long) {
        val ctx = getOrCreateContext(coin)
        if (ctx.hydrating) return
        ctx.hydrating = true
        try {
            val t0 = System.currentTimeMillis()
            if (ctx.assetMeta.markPx <= 0.0) {
                val meta = hlClient.fetchAssetMetaAndCtx(coin)
                if (meta != null && epoch == connectionEpoch) {
                    latencyMs = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                    ctx.assetMeta = meta
                    if (meta.markPx > 0.0) ctx.markPrice = meta.markPx
                    if (meta.oraclePx > 0.0) ctx.oraclePrice = meta.oraclePx
                    if (ctx.midPrice <= 0.0 && meta.markPx > 0.0) ctx.midPrice = meta.markPx
                    ctx.fundingRateHourlyPct = meta.fundingHourlyPct
                    if (meta.openInterest > 0.0) {
                        ctx.stateBuffer.onOpenInterest(meta.openInterest, System.currentTimeMillis())
                    }
                }
            }

            // Hydrate required timeframes directly from Hyperliquid /info candleSnapshot
            val intervals = if (fullTimeframes) {
                listOf("1m" to 90, "5m" to 100, "15m" to 80, "1h" to 210)
            } else {
                listOf("5m" to 80, "15m" to 60, "1h" to 210)
            }
            for ((interval, bars) in intervals) {
                if (epoch != connectionEpoch || !isRunning) return
                val candles = hlClient.fetchCandleSnapshot(coin, interval, bars)
                if (candles.isNotEmpty()) {
                    ctx.stateBuffer.seedCandles(interval, candles)
                    if (ctx.markPrice <= 0.0) {
                        ctx.markPrice = candles.last().close
                        ctx.midPrice = candles.last().close
                    }
                }
            }
            ctx.candlesHydrated = true
            if (epoch == connectionEpoch) {
                emitAllSnapshots()
            }
        } finally {
            ctx.hydrating = false
        }
    }

    private fun connectHyperliquidWs(epoch: Long) {
        if (epoch != connectionEpoch || !isRunning) return
        val wsUrl = if (isMainnet) "wss://api.hyperliquid.xyz/ws" else "wss://api.hyperliquid-testnet.xyz/ws"
        val request = Request.Builder().url(wsUrl).build()

        socket = wsClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (epoch != connectionEpoch) {
                    webSocket.close(1000, "Stale epoch")
                    return
                }
                reconnectAttempt = 0
                nextBackoffSec = 0
                connectionState = ConnectionState.CONNECTED
                lastMsgMs = System.currentTimeMillis()

                // Ensure focused coin + all current funnel coins are subscribed
                subscribedFunnelCoins.add(focusedCoin)
                for (coin in subscribedFunnelCoins) {
                    sendFunnelSubscriptions(webSocket, coin, subscribe = true)
                }
                candleSubscribedCoins.clear()
                candleSubscribedCoins.add(focusedCoin)
                sendCandleSubscriptions(webSocket, focusedCoin, subscribe = true)

                onEventLog("WS Hyperliquid L1 ACTIVO (${subscribedFunnelCoins.size} pares en embudo l2Book + trades)")
                emitAllSnapshots()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (epoch != connectionEpoch) return
                val now = System.currentTimeMillis()
                lastMsgMs = now
                parseHyperliquidMessage(text, now)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (epoch != connectionEpoch) return
                Log.w(TAG, "Hyperliquid WS failure: ${t.message}")
                enterHaltedAndScheduleReconnect(epoch, "Caída WS Hyperliquid: ${t.message ?: "error de red"}")
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (epoch != connectionEpoch || !isRunning) return
                enterHaltedAndScheduleReconnect(epoch, "WS cerrado ($code)")
            }
        })
    }

    private fun sendFunnelSubscriptions(ws: WebSocket, coin: String, subscribe: Boolean) {
        val method = if (subscribe) "subscribe" else "unsubscribe"
        try {
            ws.send("""{"method":"$method","subscription":{"type":"l2Book","coin":"$coin"}}""")
            ws.send("""{"method":"$method","subscription":{"type":"trades","coin":"$coin"}}""")
            ws.send("""{"method":"$method","subscription":{"type":"activeAssetCtx","coin":"$coin"}}""")
        } catch (_: Exception) {}
    }

    private fun sendCandleSubscriptions(ws: WebSocket, coin: String, subscribe: Boolean) {
        val method = if (subscribe) "subscribe" else "unsubscribe"
        try {
            ws.send("""{"method":"$method","subscription":{"type":"candle","coin":"$coin","interval":"1m"}}""")
            ws.send("""{"method":"$method","subscription":{"type":"candle","coin":"$coin","interval":"5m"}}""")
            ws.send("""{"method":"$method","subscription":{"type":"candle","coin":"$coin","interval":"15m"}}""")
            ws.send("""{"method":"$method","subscription":{"type":"candle","coin":"$coin","interval":"1h"}}""")
        } catch (_: Exception) {}
    }

    private fun enterHaltedAndScheduleReconnect(epoch: Long, reason: String) {
        // Strictly preserve all tokens' RAM state; freeze new entries with HALTED
        connectionState = ConnectionState.HALTED
        reconnectAttempt++
        val backoffSec = min(30, 1 shl (reconnectAttempt - 1).coerceAtMost(5))
        nextBackoffSec = backoffSec
        onEventLog("HALTED ($reason). Reconexión backoff exponencial en ${backoffSec}s (RAM intacta).")
        emitAllSnapshots()

        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            for (sec in backoffSec downTo 1) {
                if (epoch != connectionEpoch || !isRunning) return@launch
                nextBackoffSec = sec
                emitAllSnapshots()
                delay(1000L)
            }
            if (epoch == connectionEpoch && isRunning) {
                nextBackoffSec = 0
                connectHyperliquidWs(epoch)
            }
        }
    }

    private fun parseHyperliquidMessage(text: String, nowMs: Long) {
        try {
            val root = JSONObject(text)
            val channel = root.optString("channel")

            if (channel == "pong") {
                if (lastPingSentMs > 0L) {
                    latencyMs = (nowMs - lastPingSentMs).coerceIn(1L, 5000L)
                    lastPingSentMs = 0L
                }
                return
            }

            when (channel) {
                "l2Book" -> {
                    val data = root.optJSONObject("data") ?: return
                    val coin = data.optString("coin").ifEmpty { focusedCoin }
                    val ctx = tokenContexts[coin] ?: return
                    val levels = data.optJSONArray("levels") ?: return
                    if (levels.length() < 2) return
                    val rawBids = levels.getJSONArray(0)
                    val rawAsks = levels.getJSONArray(1)

                    val bids = ArrayList<OrderBookLevel>(12)
                    val asks = ArrayList<OrderBookLevel>(12)
                    for (i in 0 until minOf(12, rawBids.length())) {
                        val b = rawBids.getJSONObject(i)
                        val px = b.optString("px", "0").toDoubleOrNull() ?: continue
                        val sz = b.optString("sz", "0").toDoubleOrNull() ?: continue
                        bids.add(OrderBookLevel(px, sz))
                    }
                    for (i in 0 until minOf(12, rawAsks.length())) {
                        val a = rawAsks.getJSONObject(i)
                        val px = a.optString("px", "0").toDoubleOrNull() ?: continue
                        val sz = a.optString("sz", "0").toDoubleOrNull() ?: continue
                        asks.add(OrderBookLevel(px, sz))
                    }

                    val bestBid = bids.firstOrNull()?.price ?: 0.0
                    val bestAsk = asks.firstOrNull()?.price ?: 0.0
                    val mid = if (bestBid > 0.0 && bestAsk > 0.0) (bestBid + bestAsk) / 2.0 else ctx.midPrice
                    if (mid > 0.0) {
                        updateMidVelocity(ctx, mid, nowMs)
                        ctx.midPrice = mid
                        ctx.stateBuffer.onPriceTick(mid)
                    }

                    val topBidVol = bids.take(5).sumOf { it.size }
                    val topAskVol = asks.take(5).sumOf { it.size }
                    val totalTop = topBidVol + topAskVol
                    val imbalance = if (totalTop > 1e-9) (topBidVol - topAskVol) / totalTop else 0.0

                    val avgBidSz = if (bids.isNotEmpty()) bids.map { it.size }.average() else 0.0
                    val avgAskSz = if (asks.isNotEmpty()) asks.map { it.size }.average() else 0.0
                    val bidWall = bids.firstOrNull {
                        mid > 0.0 && abs(mid - it.price) / mid <= 0.003 && it.size >= avgBidSz * 2.2
                    }
                    val askWall = asks.firstOrNull {
                        mid > 0.0 && abs(it.price - mid) / mid <= 0.003 && it.size >= avgAskSz * 2.2
                    }

                    ctx.domSnapshot = DomSnapshot(
                        bids = bids,
                        asks = asks,
                        bestBid = bestBid,
                        bestAsk = bestAsk,
                        midPrice = mid,
                        bookImbalanceRatio = imbalance,
                        bidWallNearPrice = bidWall,
                        askWallNearPrice = askWall,
                        timestampMs = nowMs
                    )
                }

                "trades" -> {
                    val arr = root.optJSONArray("data") ?: return
                    for (i in 0 until arr.length()) {
                        val t = arr.getJSONObject(i)
                        val coin = t.optString("coin").ifEmpty { focusedCoin }
                        val ctx = tokenContexts[coin] ?: continue
                        val px = t.optString("px", "0").toDoubleOrNull() ?: continue
                        val sz = t.optString("sz", "0").toDoubleOrNull() ?: 0.0
                        val side = t.optString("side") // "B" = aggressive Buy, "A" = aggressive Sell
                        val isBuy = side.equals("B", ignoreCase = true)
                        val ts = t.optLong("time", nowMs)
                        ctx.stateBuffer.onTrade(px, sz, isBuy, ts)
                        synthesizeRolling1mCandle(ctx.stateBuffer, px, sz, ts)

                        val notional = px * sz
                        if (notional >= 75_000.0) {
                            ctx.stateBuffer.onLiquidation(
                                LiquidationEvent(
                                    symbol = "$coin-PERP",
                                    side = if (isBuy) OrderSide.SHORT else OrderSide.LONG,
                                    price = px,
                                    quantity = sz,
                                    notionalUsd = notional,
                                    timestampMs = ts
                                )
                            )
                        }
                    }
                }

                "activeAssetCtx" -> {
                    val data = root.optJSONObject("data") ?: return
                    val coin = data.optString("coin").ifEmpty { focusedCoin }
                    val ctx = tokenContexts[coin] ?: return
                    val assetCtx = data.optJSONObject("ctx") ?: return
                    val mark = assetCtx.optString("markPx", "0").toDoubleOrNull() ?: 0.0
                    val oracle = assetCtx.optString("oraclePx", "0").toDoubleOrNull() ?: 0.0
                    val funding = assetCtx.optString("funding", "").toDoubleOrNull()
                    val oi = assetCtx.optString("openInterest", "0").toDoubleOrNull() ?: 0.0

                    if (mark > 0.0) ctx.markPrice = mark
                    if (oracle > 0.0) ctx.oraclePrice = oracle
                    if (funding != null) ctx.fundingRateHourlyPct = funding * 100.0
                    if (oi > 0.0) ctx.stateBuffer.onOpenInterest(oi, nowMs)
                }

                "candle" -> {
                    val c = root.optJSONObject("data") ?: return
                    val coin = c.optString("s").ifEmpty { focusedCoin }
                    val ctx = tokenContexts[coin] ?: return
                    val interval = c.optString("i")
                    val candle = Candle(
                        openTimeMs = c.optLong("t"),
                        open = c.optString("o", "0").toDouble(),
                        high = c.optString("h", "0").toDouble(),
                        low = c.optString("l", "0").toDouble(),
                        close = c.optString("c", "0").toDouble(),
                        volume = c.optString("v", "0").toDouble(),
                        isClosed = false
                    )
                    ctx.stateBuffer.onCandleUpdate(interval, candle)
                }
            }
        } catch (_: Exception) {}
    }

    /**
     * Keeps rolling 1m/5m candle high/low/close updated from live trades for funnel tokens that don't carry separate candle streams.
     */
    private fun synthesizeRolling1mCandle(buffer: StateBuffer, price: Double, volume: Double, tsMs: Long) {
        val minuteOpen = (tsMs / 60_000L) * 60_000L
        val last1m = buffer.getCandles1m().lastOrNull()
        val updated1m = if (last1m != null && last1m.openTimeMs == minuteOpen) {
            last1m.copy(
                high = maxOf(last1m.high, price),
                low = minOf(last1m.low, price),
                close = price,
                volume = last1m.volume + volume,
                isClosed = false
            )
        } else {
            Candle(minuteOpen, price, price, price, price, volume, isClosed = false)
        }
        buffer.onCandleUpdate("1m", updated1m)
    }

    private fun updateMidVelocity(ctx: TokenStreamContext, newMid: Double, nowMs: Long) {
        if (ctx.prevMidPrice > 0.0) {
            val pctMove = abs(newMid - ctx.prevMidPrice) / ctx.prevMidPrice * 100.0
            if (pctMove >= 0.04) {
                ctx.tapeVelocityMs = (nowMs - ctx.moveStartMs).coerceIn(10L, 10_000L)
                ctx.tapeImpulseActive = ctx.tapeVelocityMs <= 1500L
                ctx.moveStartMs = nowMs
                ctx.prevMidPrice = newMid
            } else if (nowMs - ctx.moveStartMs > 2500L) {
                ctx.tapeImpulseActive = false
                ctx.moveStartMs = nowMs
                ctx.prevMidPrice = newMid
            }
        } else {
            ctx.prevMidPrice = newMid
            ctx.moveStartMs = nowMs
        }
    }

    private fun startHeartbeatLoop(epoch: Long) {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            var tick = 0
            while (isActive && epoch == connectionEpoch && isRunning) {
                delay(1000L)
                tick++
                val now = System.currentTimeMillis()

                if (tick % 3 == 0 && connectionState == ConnectionState.CONNECTED) {
                    lastPingSentMs = now
                    try {
                        socket?.send("""{"method":"ping"}""")
                    } catch (_: Exception) {}
                }

                if (connectionState == ConnectionState.CONNECTED && lastMsgMs > 0L && (now - lastMsgMs) > 6000L) {
                    closeSocketOnly()
                    enterHaltedAndScheduleReconnect(epoch, "Heartbeat perdido (>6s)")
                    continue
                }

                emitAllSnapshots()
            }
        }
    }

    private fun buildSnapshot(ctx: TokenStreamContext, now: Long): MarketSnapshot {
        val indicators = ctx.stateBuffer.computeIndicators(now)
        val liveMid = when {
            ctx.midPrice > 0.0 -> ctx.midPrice
            ctx.markPrice > 0.0 -> ctx.markPrice
            else -> ctx.oraclePrice
        }
        val liveOracle = if (ctx.oraclePrice > 0.0) ctx.oraclePrice else ctx.markPrice
        val dislocationPct = if (liveMid > 0.0 && liveOracle > 0.0) {
            ((liveOracle - liveMid) / liveMid) * 100.0
        } else 0.0

        if (liveMid > 0.0) {
            ctx.stateBuffer.recordP90Tick(
                absDislocationPct = abs(dislocationPct),
                absDelta = abs(indicators.cvd1m),
                atrRatio = indicators.atrRatio
            )
        }
        val p90 = ctx.stateBuffer.computeP90Calibration()

        val latencyExceeded = latencyMs > maxLatencyMs
        val isHalted = connectionState != ConnectionState.CONNECTED || latencyExceeded || liveMid <= 0.0

        val reason = when {
            connectionState == ConnectionState.HALTED ->
                "HALTED: Reconectando Hyperliquid L1 en ${nextBackoffSec}s (RAM preservada)"
            connectionState != ConnectionState.CONNECTED ->
                "Conectando a Hyperliquid L1 (${ctx.coin}-PERP)..."
            liveMid <= 0.0 -> "Hidratando DOM L2 de ${ctx.coin}..."
            latencyExceeded -> "HALTED: Latencia WS ${latencyMs}ms > ${maxLatencyMs}ms (entradas congeladas)"
            else -> "Hyperliquid L1 estable (${latencyMs}ms ≤ ${maxLatencyMs}ms • ${subscribedFunnelCoins.size} pares WS)"
        }

        val effectiveState = if (connectionState == ConnectionState.CONNECTED && latencyExceeded) {
            ConnectionState.HALTED
        } else connectionState

        return MarketSnapshot(
            symbol = TradingSymbol.fromCoinOrDefault(ctx.coin),
            coin = ctx.coin,
            assetMeta = ctx.assetMeta,
            markPrice = ctx.markPrice,
            oraclePrice = liveOracle,
            midPrice = liveMid,
            dislocationPct = dislocationPct,
            tapeVelocityMs = ctx.tapeVelocityMs,
            tapeImpulseActive = ctx.tapeImpulseActive,
            fundingRateHourlyPct = ctx.fundingRateHourlyPct,
            dom = ctx.domSnapshot,
            indicators = indicators,
            p90 = p90,
            recentPrices = ctx.stateBuffer.getRecentPrices(),
            recentLiquidations = ctx.stateBuffer.getRecentLiquidations(),
            health = StreamHealth(
                state = effectiveState,
                latencyMs = latencyMs,
                lastMsgMs = lastMsgMs,
                reconnectAttempt = reconnectAttempt,
                nextBackoffSec = nextBackoffSec,
                halted = isHalted,
                statusReason = reason,
                workerRunning24x7 = worker24x7Active
            ),
            timestampMs = now
        )
    }

    private fun emitAllSnapshots() {
        val now = System.currentTimeMillis()
        val all = HashMap<String, MarketSnapshot>(tokenContexts.size)
        for ((coin, ctx) in tokenContexts) {
            all[coin] = buildSnapshot(ctx, now)
        }
        _multiSnapshots.value = all
        val focused = all[focusedCoin] ?: buildSnapshot(getOrCreateContext(focusedCoin), now)
        _snapshot.value = focused
    }

    companion object {
        private const val TAG = "HyperliquidWsManager"
    }
}
