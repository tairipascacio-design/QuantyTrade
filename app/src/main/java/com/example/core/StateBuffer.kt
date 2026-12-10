package com.example.core

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Fixed-capacity circular buffer in RAM for hot-path zero-I/O indicator evaluation.
 */
class CircularBuffer<T>(private val capacity: Int) {
    private val items = ArrayDeque<T>(capacity)

    @Synchronized
    fun add(item: T) {
        if (items.size >= capacity) {
            items.removeFirst()
        }
        items.addLast(item)
    }

    @Synchronized
    fun replaceLastOrAdd(item: T, predicate: (T) -> Boolean) {
        if (items.isNotEmpty() && predicate(items.last())) {
            items[items.lastIndex] = item
        } else {
            add(item)
        }
    }

    @Synchronized
    fun setAll(newItems: List<T>) {
        items.clear()
        val start = max(0, newItems.size - capacity)
        for (i in start until newItems.size) {
            items.addLast(newItems[i])
        }
    }

    @Synchronized
    fun snapshot(): List<T> = items.toList()

    @Synchronized
    fun lastOrNull(): T? = items.lastOrNull()

    @Synchronized
    fun size(): Int = items.size

    @Synchronized
    fun clear() = items.clear()
}

data class DeltaSample(
    val timestampMs: Long,
    val signedVolume: Double,
    val absVolume: Double,
    val price: Double
)

data class OiSample(
    val timestampMs: Long,
    val openInterest: Double
)

/**
 * Layer 2: In-memory RAM State Buffer calculating ADX(14), BBW, ATR(14), ATR_Ratio,
 * EMA(50/200), CVD, Delta Z-Score, OI 3m change, VWAP, POC, and P90 auto-calibration (last 500 ticks).
 */
class StateBuffer {
    private val candles1m = CircularBuffer<Candle>(240)
    private val candles5m = CircularBuffer<Candle>(240)
    private val candles15m = CircularBuffer<Candle>(200)
    private val candles1h = CircularBuffer<Candle>(260)

    private val tradeDeltas = CircularBuffer<DeltaSample>(4000)
    private val oiHistory = CircularBuffer<OiSample>(120)
    private val priceTicks = CircularBuffer<Double>(120)
    private val liquidations = CircularBuffer<LiquidationEvent>(40)

    // P90 Rolling 500-Tick Auto-Calibration Buffers
    private val dislocationSamples500 = CircularBuffer<Double>(500)
    private val absDeltaSamples500 = CircularBuffer<Double>(500)
    private val atrRatioSamples500 = CircularBuffer<Double>(500)

    @Volatile
    private var cumulativeDelta1h: Double = 0.0
    private val cvd1hSamples = CircularBuffer<Pair<Long, Double>>(120)

    @Synchronized
    fun clearAll() {
        candles1m.clear()
        candles5m.clear()
        candles15m.clear()
        candles1h.clear()
        tradeDeltas.clear()
        oiHistory.clear()
        priceTicks.clear()
        liquidations.clear()
        cvd1hSamples.clear()
        dislocationSamples500.clear()
        absDeltaSamples500.clear()
        atrRatioSamples500.clear()
        cumulativeDelta1h = 0.0
    }

    fun seedCandles(interval: String, list: List<Candle>) {
        when (interval) {
            "1m" -> candles1m.setAll(list)
            "5m" -> {
                candles5m.setAll(list)
                list.takeLast(80).forEach { priceTicks.add(it.close) }
            }
            "15m" -> candles15m.setAll(list)
            "1h" -> candles1h.setAll(list)
        }
    }

    fun onCandleUpdate(interval: String, candle: Candle) {
        val target = when (interval) {
            "1m" -> candles1m
            "5m" -> candles5m
            "15m" -> candles15m
            "1h" -> candles1h
            else -> return
        }
        target.replaceLastOrAdd(candle) { it.openTimeMs == candle.openTimeMs }
    }

    fun onPriceTick(price: Double) {
        if (price > 0.0) {
            priceTicks.add(price)
        }
    }

    fun recordP90Tick(absDislocationPct: Double, absDelta: Double, atrRatio: Double) {
        if (absDislocationPct >= 0.0) dislocationSamples500.add(absDislocationPct)
        if (absDelta >= 0.0) absDeltaSamples500.add(absDelta)
        if (atrRatio > 0.0) atrRatioSamples500.add(atrRatio)
    }

    fun computeP90Calibration(): P90CalibrationSnapshot {
        val disSamples = dislocationSamples500.snapshot()
        val deltaSamples = absDeltaSamples500.snapshot()
        val atrSamples = atrRatioSamples500.snapshot()
        val count = maxOf(disSamples.size, deltaSamples.size)

        val p90Dis = percentile(disSamples, 0.90).coerceIn(0.06, 0.45)
        val p90Delta = percentile(deltaSamples, 0.90)
        val p90Atr = if (atrSamples.size >= 20) percentile(atrSamples, 0.90).coerceIn(1.05, 1.95) else 1.15

        return P90CalibrationSnapshot(
            sampleCount = count,
            targetSamples = 500,
            p90DislocationPct = if (disSamples.size >= 30) p90Dis else 0.15,
            p90DeltaAbs = p90Delta,
            p90AtrRatio = p90Atr,
            isCalibrated = count >= 50
        )
    }

    fun onTrade(price: Double, qty: Double, isBuyAggressor: Boolean, timestampMs: Long) {
        val signed = if (isBuyAggressor) qty else -qty
        tradeDeltas.add(DeltaSample(timestampMs, signed, qty, price))
        absDeltaSamples500.add(abs(qty))
        cumulativeDelta1h += signed
        val lastCvdSample = cvd1hSamples.lastOrNull()
        if (lastCvdSample == null || timestampMs - lastCvdSample.first >= 5000L) {
            cvd1hSamples.add(timestampMs to cumulativeDelta1h)
        }
    }

    fun onOpenInterest(oi: Double, timestampMs: Long) {
        if (oi > 0.0) {
            oiHistory.add(OiSample(timestampMs, oi))
        }
    }

    fun onLiquidation(event: LiquidationEvent) {
        liquidations.add(event)
    }

    fun getCandles1m(): List<Candle> = candles1m.snapshot()
    fun getCandles5m(): List<Candle> = candles5m.snapshot()
    fun getCandles15m(): List<Candle> = candles15m.snapshot()
    fun getCandles1h(): List<Candle> = candles1h.snapshot()
    fun getRecentPrices(): List<Double> = priceTicks.snapshot()
    fun getRecentLiquidations(): List<LiquidationEvent> = liquidations.snapshot().reversed()

    fun computeIndicators(nowMs: Long = System.currentTimeMillis()): IndicatorsSnapshot {
        val c1m = candles1m.snapshot()
        val c5m = candles5m.snapshot()
        val c15m = candles15m.snapshot()
        val c1h = candles1h.snapshot()

        val adx5m = calculateAdx(c5m, 14)
        val adx15m = calculateAdx(c15m, 14)
        val bbw5m = calculateBbw(c5m, 20, 2.0)

        val atr1m = calculateAtr(c1m, 14)
        val atr5mSeries = calculateAtrSeries(c5m, 14)
        val atr5m = atr5mSeries.lastOrNull() ?: 0.0
        val atr5mMean50 = if (atr5mSeries.isNotEmpty()) atr5mSeries.takeLast(50).average() else 0.0
        val atrRatio = if (atr5mMean50 > 1e-9) atr5m / atr5mMean50 else 1.0

        val atr15m = calculateAtr(c15m, 14)
        val atr1h = calculateAtr(c1h, 14)
        val lastPrice = c1m.lastOrNull()?.close
            ?: c5m.lastOrNull()?.close
            ?: c1h.lastOrNull()?.close
            ?: 0.0
        val atrPercent1h = if (lastPrice > 0.0 && atr1h > 0.0) {
            (atr1h / lastPrice) * 100.0
        } else 0.30

        val ema50 = calculateEma(c1h.map { it.close }, 50)
        val ema200 = calculateEma(c1h.map { it.close }, 200)

        val deltas = tradeDeltas.snapshot()
        val cvd1m = deltas.asSequence()
            .filter { nowMs - it.timestampMs <= 60_000L }
            .sumOf { it.signedVolume }
        val cvd5m = deltas.asSequence()
            .filter { nowMs - it.timestampMs <= 300_000L }
            .sumOf { it.signedVolume }

        val deltaZScore1m = calculateDeltaZScore(deltas, nowMs)

        val cvdSamples = cvd1hSamples.snapshot()
        val cvdSlope = if (cvdSamples.size >= 4) {
            cvdSamples.last().second - cvdSamples.first().second
        } else {
            c1h.takeLast(12).sumOf { candle ->
                val bodyRatio = if (candle.high > candle.low) {
                    (candle.close - candle.open) / (candle.high - candle.low)
                } else 0.0
                candle.volume * bodyRatio
            }
        }

        val macroBias = when {
            ema50 > 0.0 && ema200 > 0.0 && ema50 > ema200 && cvdSlope >= 0.0 -> MacroBias.BULLISH
            ema50 > 0.0 && ema200 > 0.0 && ema50 < ema200 && cvdSlope <= 0.0 -> MacroBias.BEARISH
            ema50 > ema200 * 1.0015 -> MacroBias.BULLISH
            ema50 < ema200 * 0.9985 -> MacroBias.BEARISH
            else -> MacroBias.NEUTRAL
        }

        val volumeRatio5m = if (c5m.size >= 21) {
            val meanVol20 = c5m.dropLast(1).takeLast(20).map { it.volume }.average()
            if (meanVol20 > 1e-9) c5m.last().volume / meanVol20 else 1.0
        } else 1.0

        val ois = oiHistory.snapshot()
        val oiCurrent = ois.lastOrNull()?.openInterest ?: 0.0
        val oiRef3m = ois.firstOrNull { nowMs - it.timestampMs <= 180_000L }?.openInterest ?: oiCurrent
        val oiChange3mPct = if (oiRef3m > 1e-9) ((oiCurrent - oiRef3m) / oiRef3m) * 100.0 else 0.0

        val vwap = calculateVwap(c5m.takeLast(48))
        val poc = calculatePoc(c5m.takeLast(48))

        val prev20 = if (c5m.size > 21) c5m.dropLast(1).takeLast(20) else c5m
        val recent20High = prev20.maxOfOrNull { it.high } ?: 0.0
        val recent20Low = prev20.minOfOrNull { it.low } ?: 0.0

        return IndicatorsSnapshot(
            adx5m = adx5m,
            adx15m = adx15m,
            bbw5m = bbw5m,
            atr1m = atr1m,
            atr5m = atr5m,
            atr15m = atr15m,
            atr1h = atr1h,
            atr5mMean50 = atr5mMean50,
            atrRatio = atrRatio,
            atrPercent1h = atrPercent1h,
            ema50_1h = ema50,
            ema200_1h = ema200,
            cvd1m = cvd1m,
            cvd5m = cvd5m,
            cvd1hSlope = cvdSlope,
            deltaZScore1m = deltaZScore1m,
            volumeRatio5m = volumeRatio5m,
            oiCurrent = oiCurrent,
            oiChange3mPct = oiChange3mPct,
            vwap = vwap,
            poc = poc,
            macroBias = macroBias,
            recent20High5m = recent20High,
            recent20Low5m = recent20Low,
            candles1mCount = c1m.size,
            candles5mCount = c5m.size,
            candles15mCount = c15m.size,
            candles1hCount = c1h.size
        )
    }

    companion object {
        fun percentile(values: List<Double>, p: Double): Double {
            if (values.isEmpty()) return 0.0
            val sorted = values.sorted()
            val idx = (ceil(p * sorted.size).toInt() - 1).coerceIn(0, sorted.lastIndex)
            return sorted[idx]
        }

        fun calculateEma(values: List<Double>, period: Int): Double {
            if (values.isEmpty()) return 0.0
            if (values.size < period) return values.average()
            val multiplier = 2.0 / (period + 1.0)
            var ema = values.take(period).average()
            for (i in period until values.size) {
                ema = (values[i] - ema) * multiplier + ema
            }
            return ema
        }

        fun calculateAtrSeries(candles: List<Candle>, period: Int = 14): List<Double> {
            if (candles.size < 2) return emptyList()
            val trs = ArrayList<Double>(candles.size - 1)
            for (i in 1 until candles.size) {
                val cur = candles[i]
                val prevClose = candles[i - 1].close
                val tr = max(
                    cur.high - cur.low,
                    max(abs(cur.high - prevClose), abs(cur.low - prevClose))
                )
                trs.add(tr)
            }
            if (trs.size < period) return listOf(trs.average())
            val result = ArrayList<Double>(trs.size - period + 1)
            var atr = trs.take(period).average()
            result.add(atr)
            for (i in period until trs.size) {
                atr = ((atr * (period - 1)) + trs[i]) / period
                result.add(atr)
            }
            return result
        }

        fun calculateAtr(candles: List<Candle>, period: Int = 14): Double {
            return calculateAtrSeries(candles, period).lastOrNull() ?: 0.0
        }

        fun calculateAdx(candles: List<Candle>, period: Int = 14): Double {
            if (candles.size < period * 2 + 1) return 0.0
            val trList = ArrayList<Double>(candles.size)
            val plusDmList = ArrayList<Double>(candles.size)
            val minusDmList = ArrayList<Double>(candles.size)

            for (i in 1 until candles.size) {
                val cur = candles[i]
                val prev = candles[i - 1]
                val upMove = cur.high - prev.high
                val downMove = prev.low - cur.low

                val plusDm = if (upMove > downMove && upMove > 0.0) upMove else 0.0
                val minusDm = if (downMove > upMove && downMove > 0.0) downMove else 0.0
                val tr = max(
                    cur.high - cur.low,
                    max(abs(cur.high - prev.close), abs(cur.low - prev.close))
                )
                trList.add(tr)
                plusDmList.add(plusDm)
                minusDmList.add(minusDm)
            }

            var smoothTr = trList.take(period).sum()
            var smoothPlusDm = plusDmList.take(period).sum()
            var smoothMinusDm = minusDmList.take(period).sum()

            val dxList = ArrayList<Double>()
            for (i in period until trList.size) {
                smoothTr = smoothTr - (smoothTr / period) + trList[i]
                smoothPlusDm = smoothPlusDm - (smoothPlusDm / period) + plusDmList[i]
                smoothMinusDm = smoothMinusDm - (smoothMinusDm / period) + minusDmList[i]

                if (smoothTr > 1e-9) {
                    val plusDi = 100.0 * (smoothPlusDm / smoothTr)
                    val minusDi = 100.0 * (smoothMinusDm / smoothTr)
                    val diSum = plusDi + minusDi
                    val dx = if (diSum > 1e-9) 100.0 * abs(plusDi - minusDi) / diSum else 0.0
                    dxList.add(dx)
                }
            }

            if (dxList.size < period) return dxList.lastOrNull() ?: 0.0
            var adx = dxList.take(period).average()
            for (i in period until dxList.size) {
                adx = ((adx * (period - 1)) + dxList[i]) / period
            }
            return adx.coerceIn(0.0, 100.0)
        }

        fun calculateBbw(candles: List<Candle>, period: Int = 20, stdMult: Double = 2.0): Double {
            if (candles.size < period) return 0.0
            val closes = candles.takeLast(period).map { it.close }
            val mean = closes.average()
            if (mean <= 1e-9) return 0.0
            val variance = closes.sumOf { (it - mean) * (it - mean) } / period
            val stdDev = sqrt(variance)
            val upper = mean + stdMult * stdDev
            val lower = mean - stdMult * stdDev
            return ((upper - lower) / mean) * 100.0
        }

        fun calculateVwap(candles: List<Candle>): Double {
            if (candles.isEmpty()) return 0.0
            var sumPv = 0.0
            var sumVol = 0.0
            for (c in candles) {
                val typical = (c.high + c.low + c.close) / 3.0
                sumPv += typical * c.volume
                sumVol += c.volume
            }
            return if (sumVol > 1e-9) sumPv / sumVol else candles.last().close
        }

        fun calculatePoc(candles: List<Candle>, bins: Int = 24): Double {
            if (candles.isEmpty()) return 0.0
            val minLow = candles.minOf { it.low }
            val maxHigh = candles.maxOf { it.high }
            val span = maxHigh - minLow
            if (span <= 1e-9) return candles.last().close
            val binSize = span / bins
            val histogram = DoubleArray(bins)
            for (c in candles) {
                val typical = (c.high + c.low + c.close) / 3.0
                val idx = ((typical - minLow) / binSize).toInt().coerceIn(0, bins - 1)
                histogram[idx] += c.volume
            }
            var maxIdx = 0
            for (i in 1 until bins) {
                if (histogram[i] > histogram[maxIdx]) maxIdx = i
            }
            return minLow + (maxIdx + 0.5) * binSize
        }

        fun calculateDeltaZScore(deltas: List<DeltaSample>, nowMs: Long): Double {
            if (deltas.size < 10) return 0.0
            val bucketSizeMs = 10_000L
            val numBuckets = 18
            val buckets = DoubleArray(numBuckets)
            for (sample in deltas) {
                val age = nowMs - sample.timestampMs
                if (age in 0 until (numBuckets * bucketSizeMs)) {
                    val idx = (numBuckets - 1) - (age / bucketSizeMs).toInt()
                    if (idx in 0 until numBuckets) {
                        buckets[idx] += sample.signedVolume
                    }
                }
            }
            val current = buckets.last()
            val history = buckets.dropLast(1)
            val mean = history.average()
            val variance = history.sumOf { (it - mean) * (it - mean) } / max(1, history.size)
            val std = sqrt(variance)
            return if (std > 1e-9) (current - mean) / std else 0.0
        }
    }
}
