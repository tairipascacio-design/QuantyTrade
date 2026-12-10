package com.example

import com.example.core.Candle
import com.example.core.ConnectionState
import com.example.core.EngineConfig
import com.example.core.EngineType
import com.example.core.ExchangePrecision
import com.example.core.HyperliquidAssetMeta
import com.example.core.IndicatorsSnapshot
import com.example.core.MacroBias
import com.example.core.MarketRegime
import com.example.core.MarketSnapshot
import com.example.core.OrderProposal
import com.example.core.OrderSide
import com.example.core.OrderTif
import com.example.core.RegimeOrchestrator
import com.example.core.StateBuffer
import com.example.core.StreamHealth
import com.example.core.TradingSymbol
import com.example.execution.OrderRouter
import com.example.hyperliquid.HyperliquidL1Signer
import com.example.hyperliquid.Keccak256
import com.example.hyperliquid.MsgPackEncoder
import com.example.hyperliquid.Secp256k1Signer
import com.example.risk.CapitalAllocator
import com.example.risk.CircuitBreaker
import com.example.risk.SizingCalculator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TradingEngineUnitTest {

    @Test
    fun keccak256_matchesOfficialEthereumVectors() {
        val emptyHex = Keccak256.hash(ByteArray(0)).joinToString("") { "%02x".format(it) }
        assertEquals(
            "c5d2460186f7233c927e7db2dcc703c0e500b653ca82273b7bfad8045d85a470",
            emptyHex
        )
        val helloHex = Keccak256.hashUtf8("hello").joinToString("") { "%02x".format(it) }
        assertEquals(
            "1c8aff950685c2ed4bc3174f3472287b56d9517b9c948127319a09a7a36deac8",
            helloHex
        )
    }

    @Test
    fun hyperliquidL1Signer_derivesExactAddressAndSignsPhantomAgent() {
        // Standard public Hardhat/Anvil test vector key #0 (never real funds)
        val testPrivKey = "ac0974bec39a17e36ba4a6b4d238ff944bacb478cbed5efcae784d7bf4f2ff80"
        val derived = Secp256k1Signer.deriveEthereumAddress(testPrivKey)
        assertEquals("0xf39fd6e51aad88f6f4ce6ab8827279cfffb92266", derived)

        val orderAction = linkedMapOf<String, Any?>(
            "type" to "order",
            "orders" to listOf(
                linkedMapOf<String, Any?>(
                    "a" to 0,
                    "b" to true,
                    "p" to HyperliquidL1Signer.formatPerpPrice(95123.4, 5),
                    "s" to HyperliquidL1Signer.formatPerpSize(0.012349, 5),
                    "r" to false,
                    "t" to linkedMapOf<String, Any?>("limit" to linkedMapOf<String, Any?>("tif" to "Alo"))
                )
            ),
            "grouping" to "na"
        )
        val packed = MsgPackEncoder.encode(orderAction)
        assertTrue(packed.isNotEmpty())

        val sig = HyperliquidL1Signer.signL1Action(
            privateKeyHex = testPrivKey,
            action = orderAction,
            nonce = 1_700_000_000_000L,
            isMainnet = true
        )
        assertTrue(sig.v == 27 || sig.v == 28)
        assertEquals(66, sig.rHex().length)
        assertEquals(66, sig.sHex().length)

        // Verify Hyperliquid Perp wire formatting strips trailing zeros
        assertEquals("95123", HyperliquidL1Signer.formatPerpPrice(95123.4, 5))
        assertEquals("0.01234", HyperliquidL1Signer.formatPerpSize(0.012349, 5))
    }

    @Test
    fun p90AutoCalibration_computesExact90thPercentileOver500Ticks() {
        val buffer = StateBuffer()
        for (i in 1..500) {
            buffer.recordP90Tick(
                absDislocationPct = i * 0.001, // 0.001 .. 0.500 -> P90 = 0.450
                absDelta = i.toDouble(),
                atrRatio = 1.0 + (i * 0.001)
            )
        }
        val p90 = buffer.computeP90Calibration()
        assertTrue(p90.isCalibrated)
        assertEquals(500, p90.sampleCount)
        assertEquals(0.45, p90.p90DislocationPct, 0.005)
        assertEquals(450.0, p90.p90DeltaAbs, 1.0)
    }

    @Test
    fun circuitBreaker_locksEngine4HoursAfter3LossesAndGlobalOn2_5PctDrawdown() {
        val breaker = CircuitBreaker(initialEquityUsd = 10_000.0)
        val cfg = EngineConfig(dailyDrawdownBreakerPct = 2.5, consecutiveLossBreakerCount = 3)
        val t0 = 1_000_000L

        breaker.onTradeClosed(EngineType.LIQUIDITY, -40.0, 9960.0, cfg, t0)
        breaker.onTradeClosed(EngineType.LIQUIDITY, -40.0, 9920.0, cfg, t0 + 1000L)
        assertFalse(breaker.isBlocked(EngineType.LIQUIDITY, t0 + 2000L))

        // 3rd consecutive loss triggers 4-hour lockout on LIQUIDITY only
        val alert = breaker.onTradeClosed(EngineType.LIQUIDITY, -40.0, 9880.0, cfg, t0 + 3000L)
        assertNotNull(alert)
        assertTrue(breaker.isBlocked(EngineType.LIQUIDITY, t0 + 4000L))
        assertFalse(breaker.isBlocked(EngineType.GRID, t0 + 4000L))
        assertFalse(breaker.isBlocked(EngineType.LIQUIDITY, t0 + CircuitBreaker.FOUR_HOURS_MS + 5000L))

        // 2.5% daily drawdown locks ALL engines globally for 4 hours
        breaker.onTradeClosed(EngineType.GRID, -150.0, 9730.0, cfg, t0 + 5000L)
        assertTrue(breaker.isBlocked(EngineType.GRID, t0 + 6000L))
        assertTrue(breaker.isBlocked(EngineType.LATENCY, t0 + 6000L))
    }

    @Test
    fun adaptiveLeverageFormula_matchesSpecification() {
        assertEquals(10, SizingCalculator.calculateAdaptiveLeverage(0.15))
        assertEquals(3, SizingCalculator.calculateAdaptiveLeverage(0.50))
        assertEquals(3, SizingCalculator.calculateAdaptiveLeverage(1.50))
        assertEquals(15, SizingCalculator.calculateAdaptiveLeverage(0.05))
    }

    @Test
    fun regimeOrchestrator_declaresRangeImpulseAndChaos180sLockout() {
        val orchestrator = RegimeOrchestrator()
        val config = EngineConfig(p90AutoCalibrationEnabled = false)
        val now = 1_000_000L

        val rangeSnap = MarketSnapshot(
            midPrice = 95000.0,
            indicators = IndicatorsSnapshot(
                adx5m = 16.0,
                adx15m = 17.0,
                atrRatio = 0.72,
                candles5mCount = 60,
                macroBias = MacroBias.BULLISH
            )
        )
        val rangeDecision = orchestrator.evaluate(rangeSnap, config, now)
        assertEquals(MarketRegime.RANGE, rangeDecision.regime)
        assertTrue(rangeDecision.gridEnabled)
        assertFalse(rangeDecision.liquidityEnabled)

        val impulseSnap = rangeSnap.copy(
            indicators = rangeSnap.indicators.copy(adx5m = 32.0, adx15m = 29.0, atrRatio = 1.45)
        )
        val impulseDecision = orchestrator.evaluate(impulseSnap, config, now + 1000L)
        assertEquals(MarketRegime.IMPULSE, impulseDecision.regime)
        assertFalse(impulseDecision.gridEnabled)
        assertTrue(impulseDecision.liquidityEnabled)

        val chaosSnap = rangeSnap.copy(
            indicators = rangeSnap.indicators.copy(atrRatio = 2.55)
        )
        val chaosDecision = orchestrator.evaluate(chaosSnap, config, now + 2000L)
        assertEquals(MarketRegime.CHAOS, chaosDecision.regime)
        assertTrue(chaosDecision.chaosLockRemainingSec in 175..180)
    }

    @Test
    fun capitalAllocatorAndOrderRouter_resolvePriorityAndExecuteAtomicBracket() {
        val allocator = CapitalAllocator()
        val config = EngineConfig(totalEquityUsd = 10000.0, riskPerTradePct = 1.0)
        val meta = HyperliquidAssetMeta(
            coin = "BTC",
            assetIndex = 0,
            szDecimals = 5,
            maxLeverage = 40,
            precision = ExchangePrecision(0.1, 0.00001)
        )

        val gridLong = OrderProposal(
            id = "GRD-1",
            symbol = TradingSymbol.BTC,
            engine = EngineType.GRID,
            side = OrderSide.LONG,
            tif = OrderTif.ALO,
            entryPrice = 100_000.0,
            stopLoss = 99_400.0,
            takeProfit1 = 100_900.0,
            takeProfit2Target = 101_500.0,
            confidence = 0.78,
            rationale = "Grid Alo buy"
        )
        val liqShort = OrderProposal(
            id = "LIQ-1",
            symbol = TradingSymbol.BTC,
            engine = EngineType.LIQUIDITY,
            side = OrderSide.SHORT,
            tif = OrderTif.ALO,
            entryPrice = 100_000.0,
            stopLoss = 100_500.0,
            takeProfit1 = 99_250.0,
            takeProfit2Target = 98_500.0,
            confidence = 0.88,
            rationale = "Sweep Alo short"
        )

        val decisions = allocator.resolveAndAllocate(
            proposals = listOf(gridLong, liqShort),
            activePositions = emptyList(),
            regime = MarketRegime.RANGE,
            config = config,
            atrPercent1h = 0.25,
            assetMeta = meta,
            nowMs = 10_000L
        )
        val liqDec = decisions.first { it.proposal.engine == EngineType.LIQUIDITY }
        val gridDec = decisions.first { it.proposal.engine == EngineType.GRID }
        assertTrue(liqDec.approved)
        assertEquals(OrderSide.LONG, liqDec.cancelConflictingGridSide)
        assertFalse(gridDec.approved)

        var closedCount = 0
        val router = OrderRouter(onTradeClosed = { closedCount++ }, onExecutionLog = {})
        router.executeAllocation(liqDec, config)
        assertEquals(1, router.positions.value.size)

        // Price drops to TP1 (99_250) -> 50% closed + SL moved to positive Break-Even
        val tp1Snap = MarketSnapshot(
            symbol = TradingSymbol.BTC,
            assetMeta = meta,
            midPrice = 99_200.0,
            markPrice = 99_200.0,
            indicators = IndicatorsSnapshot(atr1m = 100.0, cvd1m = -5.0),
            health = StreamHealth(state = ConnectionState.CONNECTED, halted = false)
        )
        router.onMarketTick(tp1Snap)
        val afterTp1 = router.positions.value.first()
        assertTrue(afterTp1.tp1Hit)
        assertTrue(afterTp1.breakEvenMoved)
        assertTrue(afterTp1.stopLoss < afterTp1.entryPrice)

        // Price bounces into trailing stop -> closes remainder cleanly
        router.onMarketTick(tp1Snap.copy(midPrice = 98_600.0, markPrice = 98_600.0))
        router.onMarketTick(tp1Snap.copy(midPrice = 98_950.0, markPrice = 98_950.0))
        assertEquals(0, router.positions.value.size)
        assertEquals(1, closedCount)
    }

    @Test
    fun stateBuffer_computesValidIndicatorsFromCandles() {
        val buffer = StateBuffer()
        val candles = (0 until 80).map { i ->
            val base = 100.0 + i * 0.5
            Candle(
                openTimeMs = i * 300_000L,
                open = base,
                high = base + 1.2,
                low = base - 0.6,
                close = base + 0.4,
                volume = 500.0 + i * 5.0
            )
        }
        buffer.seedCandles("5m", candles)
        buffer.seedCandles("1h", candles)
        val ind = buffer.computeIndicators()

        assertTrue(ind.adx5m > 0.0)
        assertTrue(ind.atr5m > 0.0)
        assertTrue(ind.vwap > 0.0)
        assertTrue(ind.poc > 0.0)
        assertTrue(ind.ema50_1h > ind.ema200_1h)
    }
}
