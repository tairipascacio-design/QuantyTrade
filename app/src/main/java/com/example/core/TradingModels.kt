package com.example.core

enum class MarketRegime {
    RANGE,
    IMPULSE,
    CHAOS,
    TRANSITION
}

enum class MacroBias {
    BULLISH,
    BEARISH,
    NEUTRAL
}

enum class EngineType(val label: String) {
    LIQUIDITY("Liquidez y Flujo"),
    LATENCY("Impulso / Micro-L1"),
    GRID("Grillas Dinámicas")
}

enum class OrderSide(val label: String) {
    LONG("LONG"),
    SHORT("SHORT")
}

enum class OrderTif(val wireValue: String, val displayLabel: String) {
    ALO("Alo", "Post-Only (Alo)"),
    IOC("Ioc", "IOC Agresiva"),
    GTC("Gtc", "GTC")
}

enum class ConnectionState {
    CONNECTING,
    CONNECTED,
    HALTED,
    DISCONNECTED
}

enum class TradingSymbol(
    val display: String,
    val hyperliquidCoin: String
) {
    BTC("BTC-PERP", "BTC"),
    ETH("ETH-PERP", "ETH"),
    SOL("SOL-PERP", "SOL"),
    HYPE("HYPE-PERP", "HYPE"),
    XRP("XRP-PERP", "XRP"),
    DOGE("DOGE-PERP", "DOGE");

    companion object {
        fun fromCoinOrDefault(coin: String): TradingSymbol {
            return entries.firstOrNull { it.hyperliquidCoin.equals(coin, ignoreCase = true) } ?: BTC
        }
    }
}

data class ExchangePrecision(
    val tickSize: Double,
    val stepSize: Double
)

data class HyperliquidAssetMeta(
    val coin: String,
    val assetIndex: Int = 0,
    val szDecimals: Int = 3,
    val maxLeverage: Int = 20,
    val precision: ExchangePrecision = ExchangePrecision(0.1, 0.001),
    val markPx: Double = 0.0,
    val oraclePx: Double = 0.0,
    val prevDayPx: Double = 0.0,
    val fundingHourlyPct: Double = 0.0,
    val openInterest: Double = 0.0,
    val openInterestUsd: Double = 0.0,
    val dayNotionalVolumeUsd: Double = 0.0
)

data class RadarTokenSnapshot(
    val coin: String,
    val assetIndex: Int,
    val szDecimals: Int,
    val tickSize: Double,
    val markPx: Double,
    val oraclePx: Double,
    val dayVolumeUsd: Double,
    val openInterestUsd: Double,
    val oiChangePct: Double,
    val fundingHourlyPct: Double,
    val volatilityExpansionPct: Double,
    val radarScore: Double,
    val p90DislocationPct: Double = 0.15,
    val regime: MarketRegime = MarketRegime.TRANSITION,
    val isSubscribedWs: Boolean = false,
    val hasOpenPosition: Boolean = false,
    val activePositionSide: OrderSide? = null,
    val activePositionEngine: EngineType? = null
)

data class UniverseRadarState(
    val totalUniverseCount: Int = 0,
    val liquidPairsCount: Int = 0,
    val top10Tokens: List<RadarTokenSnapshot> = emptyList(),
    val subscribedCoins: Set<String> = emptySet(),
    val lastScanMs: Long = 0L,
    val engineProfitFactors: Map<EngineType, Double> = mapOf(
        EngineType.LIQUIDITY to 1.35,
        EngineType.LATENCY to 1.45,
        EngineType.GRID to 1.25
    )
)

data class HyperliquidWalletStatus(
    val apiWalletConfigured: Boolean = false,
    val agentAddress: String = "",
    val masterAccountAddress: String = "",
    val vaultAddress: String = "",
    val networkLabel: String = "HYPERLIQUID L1 MAINNET"
)

data class Candle(
    val openTimeMs: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double,
    val isClosed: Boolean = true
)

data class OrderBookLevel(
    val price: Double,
    val size: Double,
    val notionalUsd: Double = price * size
)

data class DomSnapshot(
    val bids: List<OrderBookLevel> = emptyList(),
    val asks: List<OrderBookLevel> = emptyList(),
    val bestBid: Double = 0.0,
    val bestAsk: Double = 0.0,
    val midPrice: Double = 0.0,
    val bookImbalanceRatio: Double = 0.0, // -1.0 (ask heavy) .. +1.0 (bid heavy)
    val bidWallNearPrice: OrderBookLevel? = null,
    val askWallNearPrice: OrderBookLevel? = null,
    val timestampMs: Long = 0L
)

data class LiquidationEvent(
    val symbol: String,
    val side: OrderSide,
    val price: Double,
    val quantity: Double,
    val notionalUsd: Double,
    val timestampMs: Long
)

data class P90CalibrationSnapshot(
    val sampleCount: Int = 0,
    val targetSamples: Int = 500,
    val p90DislocationPct: Double = 0.12,
    val p90DeltaAbs: Double = 0.0,
    val p90AtrRatio: Double = 1.15,
    val isCalibrated: Boolean = false
)

data class CircuitBreakerState(
    val dailyStartEquityUsd: Double = 10000.0,
    val dailyDrawdownPct: Double = 0.0,
    val globalLockedUntilMs: Long = 0L,
    val consecutiveLossesByEngine: Map<EngineType, Int> = emptyMap(),
    val engineLockedUntilMs: Map<EngineType, Long> = emptyMap(),
    val lockReason: String = ""
) {
    fun isGlobalLocked(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs < globalLockedUntilMs
    fun isEngineLocked(engine: EngineType, nowMs: Long = System.currentTimeMillis()): Boolean {
        return isGlobalLocked(nowMs) || nowMs < (engineLockedUntilMs[engine] ?: 0L)
    }
    fun remainingMinutes(engine: EngineType? = null, nowMs: Long = System.currentTimeMillis()): Int {
        val until = if (engine == null) globalLockedUntilMs else maxOf(globalLockedUntilMs, engineLockedUntilMs[engine] ?: 0L)
        if (until <= nowMs) return 0
        return (((until - nowMs) / 60_000L) + 1L).toInt()
    }
}

data class IndicatorsSnapshot(
    val adx5m: Double = 0.0,
    val adx15m: Double = 0.0,
    val bbw5m: Double = 0.0,
    val atr1m: Double = 0.0,
    val atr5m: Double = 0.0,
    val atr15m: Double = 0.0,
    val atr1h: Double = 0.0,
    val atr5mMean50: Double = 0.0,
    val atrRatio: Double = 1.0,
    val atrPercent1h: Double = 0.25,
    val ema50_1h: Double = 0.0,
    val ema200_1h: Double = 0.0,
    val cvd1m: Double = 0.0,
    val cvd5m: Double = 0.0,
    val cvd1hSlope: Double = 0.0,
    val deltaZScore1m: Double = 0.0,
    val volumeRatio5m: Double = 1.0,
    val oiCurrent: Double = 0.0,
    val oiChange3mPct: Double = 0.0,
    val vwap: Double = 0.0,
    val poc: Double = 0.0,
    val macroBias: MacroBias = MacroBias.NEUTRAL,
    val recent20High5m: Double = 0.0,
    val recent20Low5m: Double = 0.0,
    val candles1mCount: Int = 0,
    val candles5mCount: Int = 0,
    val candles15mCount: Int = 0,
    val candles1hCount: Int = 0
)

data class StreamHealth(
    val state: ConnectionState = ConnectionState.CONNECTING,
    val latencyMs: Long = 0L,
    val lastMsgMs: Long = 0L,
    val reconnectAttempt: Int = 0,
    val nextBackoffSec: Int = 0,
    val halted: Boolean = true,
    val statusReason: String = "Enlazando con Hyperliquid L1 Mainnet...",
    val workerRunning24x7: Boolean = false
)

data class MarketSnapshot(
    val symbol: TradingSymbol = TradingSymbol.BTC,
    val coin: String = symbol.hyperliquidCoin,
    val assetMeta: HyperliquidAssetMeta = HyperliquidAssetMeta(coin = coin),
    val markPrice: Double = 0.0,
    val oraclePrice: Double = 0.0,
    val midPrice: Double = 0.0,
    val dislocationPct: Double = 0.0, // (Oracle - Mid) / Mid % inside Hyperliquid L1
    val tapeVelocityMs: Long = 0L,
    val tapeImpulseActive: Boolean = false,
    val fundingRateHourlyPct: Double = 0.0,
    val dom: DomSnapshot = DomSnapshot(),
    val indicators: IndicatorsSnapshot = IndicatorsSnapshot(),
    val p90: P90CalibrationSnapshot = P90CalibrationSnapshot(),
    val recentPrices: List<Double> = emptyList(),
    val recentLiquidations: List<LiquidationEvent> = emptyList(),
    val health: StreamHealth = StreamHealth(),
    val timestampMs: Long = System.currentTimeMillis()
)

data class RegimeDecision(
    val regime: MarketRegime = MarketRegime.TRANSITION,
    val macroBias: MacroBias = MacroBias.NEUTRAL,
    val gridEnabled: Boolean = false,
    val liquidityEnabled: Boolean = false,
    val latencyEnabled: Boolean = false,
    val chaosLockRemainingSec: Int = 0,
    val reason: String = "Evaluando indicadores en memoria RAM...",
    val evaluatedAtMs: Long = System.currentTimeMillis()
)

data class OrderProposal(
    val id: String,
    val symbol: TradingSymbol,
    val coin: String = symbol.hyperliquidCoin,
    val engine: EngineType,
    val side: OrderSide,
    val tif: OrderTif,
    val entryPrice: Double,
    val stopLoss: Double,
    val takeProfit1: Double,
    val takeProfit2Target: Double?,
    val confidence: Double,
    val rationale: String,
    val p90Score: Double = 0.5,
    val maxHoldingSeconds: Int? = null,
    val createdAtMs: Long = System.currentTimeMillis()
)

data class GridLevel(
    val index: Int,
    val side: OrderSide,
    val price: Double,
    val weight: Double,
    val active: Boolean = true,
    val filled: Boolean = false
)

data class GridState(
    val active: Boolean = false,
    val upperBound: Double = 0.0,
    val lowerBound: Double = 0.0,
    val midPrice: Double = 0.0,
    val stepPct: Double = 0.28,
    val levels: List<GridLevel> = emptyList(),
    val outsideCandlesCount: Int = 0,
    val breakerTriggered: Boolean = false,
    val statusText: String = "En espera de régimen RANGO (Post-Only Alo)"
)

data class LiquidityTelemetry(
    val sweepDetected: Boolean = false,
    val sweepDirection: OrderSide? = null,
    val oiCascadeDetected: Boolean = false,
    val deltaAbsorptionDetected: Boolean = false,
    val nearWallDetected: Boolean = false,
    val score: Double = 0.0,
    val statusText: String = "Escaneando barridos y muros L2 Hyperliquid (Post-Only Alo)"
)

data class LatencyTelemetry(
    val dislocationPct: Double = 0.0,
    val dislocationBps: Double = 0.0,
    val activeThresholdPct: Double = 0.15,
    val bookImbalanceRatio: Double = 0.0,
    val tapeVelocityMs: Long = 0L,
    val fundingHourlyPct: Double = 0.0,
    val fundingFilterBlockingSide: OrderSide? = null,
    val deltaNeutralOpportunity: Boolean = false,
    val statusText: String = "Escaneando desfase Oracle/DOM L2 en Hyperliquid L1 (IOC)"
)

data class ActivePosition(
    val id: String,
    val symbol: TradingSymbol,
    val coin: String = symbol.hyperliquidCoin,
    val assetIndex: Int,
    val szDecimals: Int,
    val engine: EngineType,
    val side: OrderSide,
    val tif: OrderTif,
    val entryPrice: Double,
    val currentPrice: Double,
    val initialQuantity: Double,
    val remainingQuantity: Double,
    val leverage: Int,
    val marginAllocatedUsd: Double,
    val stopLoss: Double,
    val takeProfit1: Double,
    val tp1Hit: Boolean = false,
    val breakEvenMoved: Boolean = false,
    val peakPrice: Double = entryPrice,
    val trailingStop: Double? = null,
    val unrealizedPnlUsd: Double = 0.0,
    val realizedPnlUsd: Double = 0.0,
    val feesPaidUsd: Double = 0.0,
    val liveExchangeOid: Long? = null,
    val openedAtMs: Long = System.currentTimeMillis(),
    val maxHoldingSeconds: Int? = null,
    val rationale: String = ""
)

data class PendingOrder(
    val id: String,
    val parentPositionId: String?,
    val symbol: TradingSymbol,
    val coin: String = symbol.hyperliquidCoin,
    val assetIndex: Int,
    val engine: EngineType,
    val side: OrderSide,
    val tif: OrderTif,
    val price: Double,
    val quantity: Double,
    val reduceOnly: Boolean,
    val label: String,
    val liveExchangeOid: Long? = null,
    val createdAtMs: Long = System.currentTimeMillis()
)

data class CapitalSnapshot(
    val totalEquityUsd: Double = 10000.0,
    val reserveUsd: Double = 2000.0,
    val liquidityUsedUsd: Double = 0.0,
    val liquidityMaxUsd: Double = 4000.0,
    val gridUsedUsd: Double = 0.0,
    val gridMaxUsd: Double = 2500.0,
    val latencyUsedUsd: Double = 0.0,
    val latencyMaxUsd: Double = 1500.0,
    val recommendedLeverage: Int = 5,
    val riskPerTradeUsd: Double = 125.0,
    val activeConflictsResolved: Int = 0
)

data class OrphanCleanReport(
    val lastRunMs: Long = 0L,
    val totalCleaned: Int = 0,
    val openReduceOnlyCount: Int = 0,
    val nextRunInSec: Int = 30
)

data class EngineConfig(
    val selectedSymbol: TradingSymbol = TradingSymbol.BTC,
    val isMainnet: Boolean = true,
    val totalEquityUsd: Double = 10000.0,
    val riskPerTradePct: Double = 1.25,
    val autoExecute: Boolean = true,
    val killSwitchActive: Boolean = false,
    val p90AutoCalibrationEnabled: Boolean = true,
    val maxLatencyMs: Long = 250L,
    val adxRangeThreshold: Double = 20.0,
    val adxImpulseThreshold: Double = 25.0,
    val atrRatioRangeMax: Double = 0.85,
    val atrRatioImpulseMin: Double = 1.15,
    val atrRatioChaosMin: Double = 2.20,
    val latencySpreadMinPct: Double = 0.15,
    val fundingExtremePct: Double = 0.05,
    val oiDropCascadePct: Double = 1.50,
    val dailyDrawdownBreakerPct: Double = 2.50,
    val consecutiveLossBreakerCount: Int = 3
)
