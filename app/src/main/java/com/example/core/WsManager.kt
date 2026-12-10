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
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.min

/**
 * Layer 1: 100% Native Hyperliquid L1 Perps WebSocket + Info Ingestion Manager.
 * Zero external exchanges. Streams l2Book, trades, activeAssetCtx (Mark/Oracle/OI/Funding),
 * and multi-timeframe candles directly from Hyperliquid L1.
 *
 * Fail-Closed (HALTED):
 * - If heartbeat/ping latency > 250ms or WS drops -> enters HALTED (freezes new entries),
 *   reconnects with exponential backoff (1s -> 2s -> 4s -> 8s -> 16s -> 30s),
 *   and strictly preserves last valid RAM state without zeroing balances/prices/indicators.
 */
class WsManager(
    private val stateBuffer: StateBuffer,
    private val hlClient: HyperliquidClient,
    private val onEventLog: (String) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val wsClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false) // Managed explicitly via exponential backoff
        .build()

    private val _snapshot = MutableStateFlow(MarketSnapshot())
    val snapshot: StateFlow<MarketSnapshot> = _snapshot.asStateFlow()

    @Volatile private var currentSymbol: TradingSymbol = TradingSymbol.BTC
    @Volatile private var isMainnet: Boolean = true
    @Volatile private var maxLatencyMs: Long = 250L
    @Volatile private var worker24x7Active: Boolean = false

    // Last valid RAM values (NEVER zeroed on disconnect/HALTED)
    @Volatile private var assetMeta: HyperliquidAssetMeta = HyperliquidAssetMeta(coin = "BTC")
    @Volatile private var markPrice: Double = 0.0
    @Volatile private var oraclePrice: Double = 0.0
    @Volatile private var midPrice: Double = 0.0
    @Volatile private var fundingRateHourlyPct: Double = 0.0
    @Volatile private var domSnapshot: DomSnapshot = DomSnapshot()

    @Volatile private var prevMidPrice: Double = 0.0
    @Volatile private var moveStartMs: Long = 0L
    @Volatile private var tapeVelocityMs: Long = 0L
    @Volatile private var tapeImpulseActive: Boolean = false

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
        emitSnapshot()
    }

    fun start(symbol: TradingSymbol, mainnet: Boolean = true, maxLatencyLimitMs: Long = 250L) {
        val symbolChanged = currentSymbol != symbol || isMainnet != mainnet
        currentSymbol = symbol
        isMainnet = mainnet
        hlClient.isMainnet = mainnet
        maxLatencyMs = maxLatencyLimitMs
        isRunning = true
        val epoch = ++connectionEpoch

        closeSocketOnly()
        reconnectJob?.cancel()
        reconnectAttempt = 0
        nextBackoffSec = 0

        if (symbolChanged) {
            stateBuffer.clearAll()
            assetMeta = HyperliquidAssetMeta(coin = symbol.hyperliquidCoin)
            markPrice = 0.0
            oraclePrice = 0.0
            midPrice = 0.0
            domSnapshot = DomSnapshot()
        }

        connectionState = ConnectionState.CONNECTING
        emitSnapshot()

        val netName = if (mainnet) "Hyperliquid L1 Mainnet" else "Hyperliquid L1 Testnet"
        onEventLog("Enlazando 100% nativo a $netName (${symbol.display})")

        bootstrapJob?.cancel()
        bootstrapJob = scope.launch {
            bootstrapFromHyperliquid(symbol, epoch)
            if (epoch == connectionEpoch && isRunning) {
                connectHyperliquidWs(symbol, epoch)
            }
        }

        startHeartbeatLoop(epoch)
    }

    fun updateMaxLatency(limitMs: Long) {
        maxLatencyMs = limitMs
        emitSnapshot()
    }

    fun stop() {
        isRunning = false
        connectionEpoch++
        heartbeatJob?.cancel()
        bootstrapJob?.cancel()
        reconnectJob?.cancel()
        closeSocketOnly()
        connectionState = ConnectionState.DISCONNECTED
        emitSnapshot()
    }

    private fun closeSocketOnly() {
        try {
            socket?.close(1000, "Resetting Hyperliquid WS")
        } catch (_: Exception) {}
        socket = null
    }

    private suspend fun bootstrapFromHyperliquid(symbol: TradingSymbol, epoch: Long) {
        val coin = symbol.hyperliquidCoin
        val t0 = System.currentTimeMillis()

        // 1. Dynamic metadata (assetIndex, szDecimals, maxLeverage, tickSize) — zero hardcoded decimals
        val meta = hlClient.fetchAssetMetaAndCtx(coin)
        if (meta != null && epoch == connectionEpoch) {
            latencyMs = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
            assetMeta = meta
            if (meta.markPx > 0.0) markPrice = meta.markPx
            if (meta.oraclePx > 0.0) oraclePrice = meta.oraclePx
            if (midPrice <= 0.0 && meta.markPx > 0.0) midPrice = meta.markPx
            fundingRateHourlyPct = meta.fundingHourlyPct
            if (meta.openInterest > 0.0) {
                stateBuffer.onOpenInterest(meta.openInterest, System.currentTimeMillis())
            }
            onEventLog(
                "Metadatos L1 cargados: ${meta.coin} idx=#${meta.assetIndex} szDecimals=${meta.szDecimals} tick=${meta.precision.tickSize} maxLev=${meta.maxLeverage}x"
            )
        }

        // 2. Hydrate 1m, 5m, 15m, 1h candles directly from Hyperliquid /info candleSnapshot
        val intervals = listOf("1m" to 120, "5m" to 120, "15m" to 100, "1h" to 220)
        for ((interval, bars) in intervals) {
            if (epoch != connectionEpoch) return
            val candles = hlClient.fetchCandleSnapshot(coin, interval, bars)
            if (candles.isNotEmpty()) {
                stateBuffer.seedCandles(interval, candles)
                if (interval == "1m" && markPrice <= 0.0) {
                    markPrice = candles.last().close
                    midPrice = candles.last().close
                }
            }
        }
        if (epoch == connectionEpoch) {
            emitSnapshot()
        }
    }

    private fun connectHyperliquidWs(symbol: TradingSymbol, epoch: Long) {
        if (epoch != connectionEpoch || !isRunning) return
        val wsUrl = if (isMainnet) "wss://api.hyperliquid.xyz/ws" else "wss://api.hyperliquid-testnet.xyz/ws"
        val coin = symbol.hyperliquidCoin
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

                // Subscribe to 100% native Hyperliquid L1 streams
                webSocket.send("""{"method":"subscribe","subscription":{"type":"l2Book","coin":"$coin"}}""")
                webSocket.send("""{"method":"subscribe","subscription":{"type":"trades","coin":"$coin"}}""")
                webSocket.send("""{"method":"subscribe","subscription":{"type":"activeAssetCtx","coin":"$coin"}}""")
                webSocket.send("""{"method":"subscribe","subscription":{"type":"candle","coin":"$coin","interval":"1m"}}""")
                webSocket.send("""{"method":"subscribe","subscription":{"type":"candle","coin":"$coin","interval":"5m"}}""")
                webSocket.send("""{"method":"subscribe","subscription":{"type":"candle","coin":"$coin","interval":"15m"}}""")
                webSocket.send("""{"method":"subscribe","subscription":{"type":"candle","coin":"$coin","interval":"1h"}}""")

                onEventLog("WS Hyperliquid L1 ACTIVO (l2Book + trades + activeAssetCtx + candles)")
                emitSnapshot()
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
                enterHaltedAndScheduleReconnect(symbol, epoch, "Caída WS Hyperliquid: ${t.message ?: "error de red"}")
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (epoch != connectionEpoch || !isRunning) return
                enterHaltedAndScheduleReconnect(symbol, epoch, "WS cerrado ($code)")
            }
        })
    }

    private fun enterHaltedAndScheduleReconnect(symbol: TradingSymbol, epoch: Long, reason: String) {
        // Strictly preserve last valid RAM state; freeze new entries with HALTED
        connectionState = ConnectionState.HALTED
        reconnectAttempt++
        val backoffSec = min(30, 1 shl (reconnectAttempt - 1).coerceAtMost(5))
        nextBackoffSec = backoffSec
        onEventLog("HALTED ($reason). Reconexión backoff exponencial en ${backoffSec}s (RAM intacta).")
        emitSnapshot()

        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            for (sec in backoffSec downTo 1) {
                if (epoch != connectionEpoch || !isRunning) return@launch
                nextBackoffSec = sec
                emitSnapshot()
                delay(1000L)
            }
            if (epoch == connectionEpoch && isRunning) {
                nextBackoffSec = 0
                connectHyperliquidWs(symbol, epoch)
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
                    val mid = if (bestBid > 0.0 && bestAsk > 0.0) (bestBid + bestAsk) / 2.0 else midPrice
                    if (mid > 0.0) {
                        updateMidVelocity(mid, nowMs)
                        midPrice = mid
                        stateBuffer.onPriceTick(mid)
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

                    domSnapshot = DomSnapshot(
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
                        val px = t.optString("px", "0").toDoubleOrNull() ?: continue
                        val sz = t.optString("sz", "0").toDoubleOrNull() ?: 0.0
                        val side = t.optString("side") // "B" = aggressive Buy, "A" = aggressive Sell
                        val isBuy = side.equals("B", ignoreCase = true)
                        val ts = t.optLong("time", nowMs)
                        stateBuffer.onTrade(px, sz, isBuy, ts)
                        val notional = px * sz
                        // Flag institutional sweep/liquidation-sized prints (>= $75k single print)
                        if (notional >= 75_000.0) {
                            stateBuffer.onLiquidation(
                                LiquidationEvent(
                                    symbol = currentSymbol.display,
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
                    val ctx = data.optJSONObject("ctx") ?: return
                    val mark = ctx.optString("markPx", "0").toDoubleOrNull() ?: 0.0
                    val oracle = ctx.optString("oraclePx", "0").toDoubleOrNull() ?: 0.0
                    val funding = ctx.optString("funding", "").toDoubleOrNull()
                    val oi = ctx.optString("openInterest", "0").toDoubleOrNull() ?: 0.0

                    if (mark > 0.0) markPrice = mark
                    if (oracle > 0.0) oraclePrice = oracle
                    if (funding != null) fundingRateHourlyPct = funding * 100.0
                    if (oi > 0.0) stateBuffer.onOpenInterest(oi, nowMs)
                }

                "candle" -> {
                    val c = root.optJSONObject("data") ?: return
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
                    stateBuffer.onCandleUpdate(interval, candle)
                }
            }
        } catch (_: Exception) {}
    }

    private fun updateMidVelocity(newMid: Double, nowMs: Long) {
        if (prevMidPrice > 0.0) {
            val pctMove = abs(newMid - prevMidPrice) / prevMidPrice * 100.0
            if (pctMove >= 0.04) {
                tapeVelocityMs = (nowMs - moveStartMs).coerceIn(10L, 10_000L)
                tapeImpulseActive = tapeVelocityMs <= 1500L
                moveStartMs = nowMs
                prevMidPrice = newMid
            } else if (nowMs - moveStartMs > 2500L) {
                tapeImpulseActive = false
                moveStartMs = nowMs
                prevMidPrice = newMid
            }
        } else {
            prevMidPrice = newMid
            moveStartMs = nowMs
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

                // Send protocol heartbeat ping every 3 seconds
                if (tick % 3 == 0 && connectionState == ConnectionState.CONNECTED) {
                    lastPingSentMs = now
                    try {
                        socket?.send("""{"method":"ping"}""")
                    } catch (_: Exception) {}
                }

                // Detect silent socket / missed heartbeat (> 6s silence)
                if (connectionState == ConnectionState.CONNECTED && lastMsgMs > 0L && (now - lastMsgMs) > 6000L) {
                    closeSocketOnly()
                    enterHaltedAndScheduleReconnect(currentSymbol, epoch, "Heartbeat perdido (>6s)")
                    continue
                }

                emitSnapshot()
            }
        }
    }

    private fun emitSnapshot() {
        val now = System.currentTimeMillis()
        val indicators = stateBuffer.computeIndicators(now)

        val liveMid = when {
            midPrice > 0.0 -> midPrice
            markPrice > 0.0 -> markPrice
            else -> oraclePrice
        }
        val liveOracle = if (oraclePrice > 0.0) oraclePrice else markPrice
        val dislocationPct = if (liveMid > 0.0 && liveOracle > 0.0) {
            ((liveOracle - liveMid) / liveMid) * 100.0
        } else 0.0

        // Feed P90 500-tick rolling auto-calibration buffer
        if (liveMid > 0.0) {
            stateBuffer.recordP90Tick(
                absDislocationPct = abs(dislocationPct),
                absDelta = abs(indicators.cvd1m),
                atrRatio = indicators.atrRatio
            )
        }
        val p90 = stateBuffer.computeP90Calibration()

        val latencyExceeded = latencyMs > maxLatencyMs
        val isHalted = connectionState != ConnectionState.CONNECTED || latencyExceeded || liveMid <= 0.0

        val reason = when {
            connectionState == ConnectionState.HALTED ->
                "HALTED: Reconectando Hyperliquid L1 en ${nextBackoffSec}s (RAM preservada)"
            connectionState != ConnectionState.CONNECTED ->
                "Conectando a Hyperliquid L1 (${currentSymbol.display})..."
            liveMid <= 0.0 -> "Hidratando libro DOM Nivel 2..."
            latencyExceeded -> "HALTED: Latencia WS ${latencyMs}ms > ${maxLatencyMs}ms (entradas congeladas)"
            else -> "Hyperliquid L1 estable (${latencyMs}ms ≤ ${maxLatencyMs}ms)"
        }

        val effectiveState = if (connectionState == ConnectionState.CONNECTED && latencyExceeded) {
            ConnectionState.HALTED
        } else connectionState

        _snapshot.value = MarketSnapshot(
            symbol = currentSymbol,
            assetMeta = assetMeta,
            markPrice = markPrice,
            oraclePrice = liveOracle,
            midPrice = liveMid,
            dislocationPct = dislocationPct,
            tapeVelocityMs = tapeVelocityMs,
            tapeImpulseActive = tapeImpulseActive,
            fundingRateHourlyPct = fundingRateHourlyPct,
            dom = domSnapshot,
            indicators = indicators,
            p90 = p90,
            recentPrices = stateBuffer.getRecentPrices(),
            recentLiquidations = stateBuffer.getRecentLiquidations(),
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

    companion object {
        private const val TAG = "HyperliquidWsManager"
    }
}
