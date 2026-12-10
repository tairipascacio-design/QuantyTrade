package com.example.core

import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * Global Multi-Token Universe Radar for Hyperliquid L1 Perpetuals.
 * Polls POST /info {"type":"metaAndAssetCtxs"} every 5 seconds, filters out illiquid pairs
 * (24h Volume < $5,000,000 USD OR Open Interest < $1,000,000 USD), and ranks the Top 10
 * assets by volatility expansion, OI % delta, and funding rate imbalance.
 */
class UniverseRadarScanner {

    private data class ScanHistorySample(
        val timestampMs: Long,
        val markPx: Double,
        val openInterestUsd: Double
    )

    private val historyByCoin = ConcurrentHashMap<String, ArrayDeque<ScanHistorySample>>()

    @Synchronized
    fun reset() {
        historyByCoin.clear()
    }

    /**
     * Filters illiquid pairs and ranks Top 10 Hyperliquid L1 perpetuals.
     */
    @Synchronized
    fun scanAndRank(
        universe: List<HyperliquidAssetMeta>,
        nowMs: Long = System.currentTimeMillis(),
        regimesByCoin: Map<String, MarketRegime> = emptyMap(),
        p90ByCoin: Map<String, Double> = emptyMap(),
        subscribedCoins: Set<String> = emptySet(),
        openPositionsByCoin: Map<String, ActivePosition> = emptyMap()
    ): UniverseRadarState {
        if (universe.isEmpty()) {
            return UniverseRadarState(lastScanMs = nowMs)
        }

        val liquid = universe.filter { meta ->
            meta.markPx > 0.0 &&
                meta.dayNotionalVolumeUsd >= MIN_DAY_VOLUME_USD &&
                meta.openInterestUsd >= MIN_OPEN_INTEREST_USD
        }

        val scored = ArrayList<RadarTokenSnapshot>(liquid.size)
        for (meta in liquid) {
            val hist = historyByCoin.getOrPut(meta.coin) { ArrayDeque(40) }
            if (hist.size >= 36) hist.removeFirst() // ~3 minutes of 5s samples
            hist.addLast(ScanHistorySample(nowMs, meta.markPx, meta.openInterestUsd))

            val refSample = hist.firstOrNull()
            val oiChangePct = if (refSample != null && refSample.openInterestUsd > 1e-6) {
                ((meta.openInterestUsd - refSample.openInterestUsd) / refSample.openInterestUsd) * 100.0
            } else 0.0

            // Short-term scan window range expansion + intraday 24h move + oracle dislocation
            val minPx = hist.minOfOrNull { it.markPx } ?: meta.markPx
            val maxPx = hist.maxOfOrNull { it.markPx } ?: meta.markPx
            val shortWindowRangePct = if (meta.markPx > 0.0) ((maxPx - minPx) / meta.markPx) * 100.0 else 0.0
            val intradayMovePct = if (meta.prevDayPx > 0.0) {
                abs(meta.markPx - meta.prevDayPx) / meta.prevDayPx * 100.0
            } else 0.0
            val oracleGapPct = if (meta.markPx > 0.0 && meta.oraclePx > 0.0) {
                abs(meta.oraclePx - meta.markPx) / meta.markPx * 100.0
            } else 0.0

            val volatilityExpansionPct = (shortWindowRangePct * 3.0) + (intradayMovePct * 0.35) + (oracleGapPct * 4.0)
            val fundingImbalanceScore = abs(meta.fundingHourlyPct) * 80.0
            val oiMomentumScore = abs(oiChangePct) * 2.5

            // Composite ranking score favoring real volatility expansion, OI shift, and funding extremes
            val radarScore = (volatilityExpansionPct * 1.4) + oiMomentumScore + fundingImbalanceScore
            val activePos = openPositionsByCoin[meta.coin]

            scored.add(
                RadarTokenSnapshot(
                    coin = meta.coin,
                    assetIndex = meta.assetIndex,
                    szDecimals = meta.szDecimals,
                    tickSize = meta.precision.tickSize,
                    markPx = meta.markPx,
                    oraclePx = meta.oraclePx,
                    dayVolumeUsd = meta.dayNotionalVolumeUsd,
                    openInterestUsd = meta.openInterestUsd,
                    oiChangePct = oiChangePct,
                    fundingHourlyPct = meta.fundingHourlyPct,
                    volatilityExpansionPct = volatilityExpansionPct,
                    radarScore = radarScore,
                    p90DislocationPct = p90ByCoin[meta.coin] ?: 0.15,
                    regime = regimesByCoin[meta.coin] ?: MarketRegime.TRANSITION,
                    isSubscribedWs = subscribedCoins.contains(meta.coin),
                    hasOpenPosition = activePos != null,
                    activePositionSide = activePos?.side,
                    activePositionEngine = activePos?.engine
                )
            )
        }

        val top10 = scored
            .sortedByDescending { it.radarScore }
            .take(TOP_N_FUNNEL)

        return UniverseRadarState(
            totalUniverseCount = universe.size,
            liquidPairsCount = liquid.size,
            top10Tokens = top10,
            subscribedCoins = subscribedCoins,
            lastScanMs = nowMs
        )
    }

    companion object {
        const val MIN_DAY_VOLUME_USD = 5_000_000.0
        const val MIN_OPEN_INTEREST_USD = 1_000_000.0
        const val TOP_N_FUNNEL = 10
        const val SCAN_INTERVAL_MS = 5_000L
    }
}
