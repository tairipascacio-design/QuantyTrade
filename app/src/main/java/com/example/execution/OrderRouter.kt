package com.example.execution

import com.example.core.ActivePosition
import com.example.core.EngineConfig
import com.example.core.EngineType
import com.example.core.MarketSnapshot
import com.example.core.OrderSide
import com.example.core.OrderTif
import com.example.core.PendingOrder
import com.example.core.TradingSymbol
import com.example.engines.LatencyEngine
import com.example.hyperliquid.HyperliquidClient
import com.example.risk.AllocationDecision
import com.example.risk.SizingCalculator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.abs

data class ClosedTradeEvent(
    val positionId: String,
    val symbol: TradingSymbol,
    val coin: String = symbol.hyperliquidCoin,
    val engine: EngineType,
    val side: OrderSide,
    val entryPrice: Double,
    val exitPrice: Double,
    val quantity: Double,
    val leverage: Int,
    val netPnlUsd: Double,
    val exitReason: String,
    val openedAtMs: Long,
    val closedAtMs: Long
)

/**
 * Layer 5: 100% Native Hyperliquid L1 Atomic Order Router & Exit Lifecycle Manager.
 * Zero external webhooks or third-party exchanges.
 * - Uses Post-Only (Alo) for Grid & Liquidity, IOC for Micro-L1 Latency/Impulse.
 * - Places atomic reduceOnly: true Stop-Loss trigger + TP1 (50% at 1.5R) directly on Hyperliquid /exchange
 *   when API Wallet is configured in Secrets, or tracks live L1 Shadow execution when in read-only mode.
 */
class OrderRouter(
    private val hlClient: HyperliquidClient? = null,
    private val onTradeClosed: (ClosedTradeEvent) -> Unit,
    private val onExecutionLog: (String) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _positions = MutableStateFlow<List<ActivePosition>>(emptyList())
    val positions: StateFlow<List<ActivePosition>> = _positions.asStateFlow()

    private val _pendingOrders = MutableStateFlow<List<PendingOrder>>(emptyList())
    val pendingOrders: StateFlow<List<PendingOrder>> = _pendingOrders.asStateFlow()

    @Synchronized
    fun executeAllocation(decision: AllocationDecision, config: EngineConfig) {
        if (!decision.approved || decision.sizing == null) return
        val proposal = decision.proposal
        val sizing = decision.sizing
        val meta = decision.assetMeta

        decision.cancelConflictingGridSide?.let { cancelSide ->
            cancelPendingGridOrders(proposal.coin, cancelSide)
        }

        val entryNotional = sizing.quantity * sizing.roundedEntry
        val feeRate = if (proposal.tif == OrderTif.ALO) MAKER_FEE_RATE else TAKER_FEE_RATE
        val entryFee = entryNotional * feeRate

        val position = ActivePosition(
            id = proposal.id,
            symbol = proposal.symbol,
            coin = proposal.coin,
            assetIndex = meta.assetIndex,
            szDecimals = meta.szDecimals,
            engine = proposal.engine,
            side = proposal.side,
            tif = proposal.tif,
            entryPrice = sizing.roundedEntry,
            currentPrice = sizing.roundedEntry,
            initialQuantity = sizing.quantity,
            remainingQuantity = sizing.quantity,
            leverage = sizing.leverage,
            marginAllocatedUsd = sizing.marginRequiredUsd,
            stopLoss = sizing.roundedStopLoss,
            takeProfit1 = sizing.roundedTp1,
            peakPrice = sizing.roundedEntry,
            feesPaidUsd = entryFee,
            openedAtMs = System.currentTimeMillis(),
            maxHoldingSeconds = proposal.maxHoldingSeconds,
            rationale = proposal.rationale
        )

        _positions.value = _positions.value + position

        val exitSide = if (proposal.side == OrderSide.LONG) OrderSide.SHORT else OrderSide.LONG
        val halfQty = SizingCalculator.floorToStep(sizing.quantity * 0.5, meta.precision.stepSize)
            .coerceAtLeast(meta.precision.stepSize)

        val slOrder = PendingOrder(
            id = "SL-${UUID.randomUUID().toString().take(6)}",
            parentPositionId = position.id,
            symbol = proposal.symbol,
            coin = proposal.coin,
            assetIndex = meta.assetIndex,
            engine = proposal.engine,
            side = exitSide,
            tif = OrderTif.IOC,
            price = sizing.roundedStopLoss,
            quantity = sizing.quantity,
            reduceOnly = true,
            label = "SL Atómico L1 (reduceOnly)"
        )
        val tp1Order = PendingOrder(
            id = "TP1-${UUID.randomUUID().toString().take(6)}",
            parentPositionId = position.id,
            symbol = proposal.symbol,
            coin = proposal.coin,
            assetIndex = meta.assetIndex,
            engine = proposal.engine,
            side = exitSide,
            tif = OrderTif.ALO,
            price = sizing.roundedTp1,
            quantity = halfQty,
            reduceOnly = true,
            label = "TP1 50% (1.5R reduceOnly)"
        )

        _pendingOrders.value = _pendingOrders.value + slOrder + tp1Order

        val modeTag = if (hlClient?.getWalletStatus()?.apiWalletConfigured == true) "L1 FIRMA REAL" else "L1 SHADOW"
        onExecutionLog(
            "[$modeTag] ${proposal.tif.displayLabel} ${proposal.side.label} ${proposal.coin} @ ${formatPx(sizing.roundedEntry)} | ${sizing.leverage}x | SL ${formatPx(sizing.roundedStopLoss)} | TP1 ${formatPx(sizing.roundedTp1)}"
        )

        // Dispatch live cryptographically signed Hyperliquid L1 /exchange actions if API Wallet is configured
        if (hlClient != null && hlClient.getWalletStatus().apiWalletConfigured) {
            scope.launch {
                hlClient.isMainnet = config.isMainnet
                hlClient.updateLeverage(meta, sizing.leverage, isCross = true)
                val entryResp = hlClient.placeLimitOrder(
                    meta = meta,
                    isBuy = proposal.side == OrderSide.LONG,
                    price = sizing.roundedEntry,
                    size = sizing.quantity,
                    reduceOnly = false,
                    tif = proposal.tif.wireValue
                )
                if (entryResp.success) {
                    onExecutionLog("Hyperliquid /exchange OK: oid=${entryResp.oid ?: "filled"} (${proposal.tif.wireValue})")
                    // Atomic reduceOnly Stop-Loss Trigger & TP1 Limit on Hyperliquid L1
                    val slResp = hlClient.placeTriggerOrder(
                        meta = meta,
                        isBuy = exitSide == OrderSide.LONG,
                        triggerPrice = sizing.roundedStopLoss,
                        executionPrice = sizing.roundedStopLoss,
                        size = sizing.quantity,
                        tpsl = "sl",
                        isMarket = true
                    )
                    val tp1Resp = hlClient.placeLimitOrder(
                        meta = meta,
                        isBuy = exitSide == OrderSide.LONG,
                        price = sizing.roundedTp1,
                        size = halfQty,
                        reduceOnly = true,
                        tif = OrderTif.GTC.wireValue
                    )
                    attachLiveOids(position.id, entryResp.oid, slOrder.id, slResp.oid, tp1Order.id, tp1Resp.oid)
                } else {
                    onExecutionLog("Hyperliquid /exchange rechazó orden: ${entryResp.error ?: entryResp.status}")
                }
            }
        }
    }

    @Synchronized
    private fun attachLiveOids(
        posId: String,
        posOid: Long?,
        slId: String,
        slOid: Long?,
        tp1Id: String,
        tp1Oid: Long?
    ) {
        if (posOid != null) {
            _positions.value = _positions.value.map { if (it.id == posId) it.copy(liveExchangeOid = posOid) else it }
        }
        _pendingOrders.value = _pendingOrders.value.map { ord ->
            when (ord.id) {
                slId -> ord.copy(liveExchangeOid = slOid)
                tp1Id -> ord.copy(liveExchangeOid = tp1Oid)
                else -> ord
            }
        }
    }

    @Synchronized
    fun onMarketTick(snapshot: MarketSnapshot) {
        val currentPositions = _positions.value
        if (currentPositions.isEmpty()) return

        val livePrice = snapshot.midPrice.takeIf { it > 0.0 } ?: snapshot.markPrice
        if (livePrice <= 0.0) return

        val now = System.currentTimeMillis()
        val atr1m = snapshot.indicators.atr1m.takeIf { it > 0.0 } ?: (livePrice * 0.0018)
        val delta1m = snapshot.indicators.cvd1m
        val updatedPositions = ArrayList<ActivePosition>(currentPositions.size)
        var ordersList = _pendingOrders.value

        for (pos in currentPositions) {
            if (!pos.coin.equals(snapshot.coin, ignoreCase = true)) {
                updatedPositions.add(pos)
                continue
            }

            var cur = pos.copy(currentPrice = livePrice)

            // 1. Latency/Micro-L1 convergence or 45s timeout exit
            if (cur.engine == EngineType.LATENCY) {
                val ageSec = (now - cur.openedAtMs) / 1000L
                val spreadConverged = abs(snapshot.dislocationPct) <= LatencyEngine.CONVERGENCE_EXIT_PCT
                val timedOut = cur.maxHoldingSeconds != null && ageSec >= cur.maxHoldingSeconds
                if (spreadConverged || timedOut) {
                    val reason = if (spreadConverged) {
                        "Convergencia Oracle/L2 (${"%.3f".format(abs(snapshot.dislocationPct))}% ≤ 0.03%)"
                    } else {
                        "Salida por tiempo (${cur.maxHoldingSeconds}s)"
                    }
                    finalizePositionClose(cur, livePrice, reason)
                    ordersList = cancelAndRemoveParentOrders(ordersList, cur.id)
                    continue
                }
            }

            // 2. Check Stop Loss / Trailing Stop hit
            val activeStop = cur.trailingStop ?: cur.stopLoss
            val stopHit = if (cur.side == OrderSide.LONG) livePrice <= activeStop else livePrice >= activeStop
            if (stopHit) {
                val reason = when {
                    cur.trailingStop != null -> "Trailing Stop Dinámico TP2 (1.0×ATR1m)"
                    cur.breakEvenMoved -> "Break-Even Positivo (+0.12%)"
                    else -> "Stop Loss Atómico (reduceOnly)"
                }
                finalizePositionClose(cur, activeStop, reason)
                ordersList = cancelAndRemoveParentOrders(ordersList, cur.id)
                continue
            }

            // 3. Check TP1 (1.5R) -> Close 50%, move SL to Entry + 0.12% (Break-Even + fees)
            if (!cur.tp1Hit) {
                val tp1Hit = if (cur.side == OrderSide.LONG) livePrice >= cur.takeProfit1 else livePrice <= cur.takeProfit1
                if (tp1Hit) {
                    val closeQty = cur.remainingQuantity * 0.5
                    val remainQty = cur.remainingQuantity - closeQty
                    val grossHalfPnl = computePnl(cur.side, cur.entryPrice, cur.takeProfit1, closeQty)
                    val halfFee = (closeQty * cur.takeProfit1) * MAKER_FEE_RATE
                    val beStop = if (cur.side == OrderSide.LONG) {
                        cur.entryPrice * (1.0 + BREAK_EVEN_BUFFER_PCT / 100.0)
                    } else {
                        cur.entryPrice * (1.0 - BREAK_EVEN_BUFFER_PCT / 100.0)
                    }

                    cur = cur.copy(
                        remainingQuantity = remainQty,
                        tp1Hit = true,
                        breakEvenMoved = true,
                        stopLoss = beStop,
                        peakPrice = livePrice,
                        trailingStop = beStop,
                        realizedPnlUsd = cur.realizedPnlUsd + grossHalfPnl - halfFee,
                        feesPaidUsd = cur.feesPaidUsd + halfFee
                    )

                    ordersList = ordersList.filterNot { it.parentPositionId == cur.id && it.label.startsWith("TP1") }
                        .map { ord ->
                            if (ord.parentPositionId == cur.id && ord.label.startsWith("SL")) {
                                ord.copy(price = beStop, quantity = remainQty, label = "SL Break-Even (+0.12%)")
                            } else ord
                        }

                    onExecutionLog("TP1 (1.5R) cobrado en ${cur.coin}: 50% asegurado, SL a BE ${formatPx(beStop)}")
                }
            }

            // 4. TP2 Runner: Trailing Stop = PeakPrice - (1.0 * ATR_1m) while Volume Delta stays aligned
            if (cur.tp1Hit) {
                val newPeak = if (cur.side == OrderSide.LONG) maxOf(cur.peakPrice, livePrice) else minOf(cur.peakPrice, livePrice)
                val deltaAligned = (cur.side == OrderSide.LONG && delta1m >= 0.0) || (cur.side == OrderSide.SHORT && delta1m <= 0.0)
                val trailMult = if (deltaAligned) 1.0 else 0.65
                val candidateTrail = if (cur.side == OrderSide.LONG) {
                    newPeak - (trailMult * atr1m)
                } else {
                    newPeak + (trailMult * atr1m)
                }
                val bestTrail = if (cur.side == OrderSide.LONG) {
                    maxOf(cur.trailingStop ?: cur.stopLoss, candidateTrail)
                } else {
                    minOf(cur.trailingStop ?: cur.stopLoss, candidateTrail)
                }
                cur = cur.copy(peakPrice = newPeak, trailingStop = bestTrail)
                ordersList = ordersList.map { ord ->
                    if (ord.parentPositionId == cur.id && ord.reduceOnly) {
                        ord.copy(price = bestTrail, label = "Trailing TP2 (ATR1m)")
                    } else ord
                }
            }

            val unrealized = computePnl(cur.side, cur.entryPrice, livePrice, cur.remainingQuantity)
            cur = cur.copy(unrealizedPnlUsd = unrealized)
            updatedPositions.add(cur)
        }

        _positions.value = updatedPositions
        _pendingOrders.value = ordersList
    }

    @Synchronized
    fun cancelPendingGridOrders(coin: String, side: OrderSide? = null) {
        val toCancel = _pendingOrders.value.filter { ord ->
            ord.engine == EngineType.GRID &&
                ord.coin.equals(coin, ignoreCase = true) &&
                !ord.reduceOnly &&
                (side == null || ord.side == side)
        }
        if (toCancel.isEmpty()) return

        _pendingOrders.value = _pendingOrders.value - toCancel.toSet()
        cancelOnExchangeAsync(toCancel)
        onExecutionLog("Canceladas ${toCancel.size} órdenes Post-Only de Grilla (${side?.label ?: "TODAS"}) en $coin")
    }

    @Synchronized
    fun cancelPendingGridOrders(symbol: TradingSymbol, side: OrderSide? = null) {
        cancelPendingGridOrders(symbol.hyperliquidCoin, side)
    }

    @Synchronized
    fun closePositionManually(positionId: String, exitPrice: Double, reason: String = "Cierre manual") {
        val pos = _positions.value.firstOrNull { it.id == positionId } ?: return
        val px = if (exitPrice > 0.0) exitPrice else pos.currentPrice
        finalizePositionClose(pos, px, reason)
        _positions.value = _positions.value.filterNot { it.id == positionId }
        _pendingOrders.value = cancelAndRemoveParentOrders(_pendingOrders.value, positionId)
    }

    @Synchronized
    fun flattenAllPositions(reason: String = "PARADA TOTAL (Kill Switch)") {
        val all = _positions.value
        for (pos in all) {
            finalizePositionClose(pos, pos.currentPrice, reason)
        }
        cancelOnExchangeAsync(_pendingOrders.value)
        _positions.value = emptyList()
        _pendingOrders.value = emptyList()
        if (all.isNotEmpty()) {
            onExecutionLog("$reason: ${all.size} posiciones cerradas en Hyperliquid L1.")
        }
    }

    @Synchronized
    fun removeOrphanOrders(activePositionIds: Set<String>): Int {
        val current = _pendingOrders.value
        val orphans = current.filter { order ->
            val parentId = order.parentPositionId
            parentId != null && !activePositionIds.contains(parentId)
        }
        if (orphans.isNotEmpty()) {
            _pendingOrders.value = current - orphans.toSet()
            cancelOnExchangeAsync(orphans)
        }
        return orphans.size
    }

    private fun cancelAndRemoveParentOrders(list: List<PendingOrder>, parentId: String): List<PendingOrder> {
        val toRemove = list.filter { it.parentPositionId == parentId }
        cancelOnExchangeAsync(toRemove)
        return list.filterNot { it.parentPositionId == parentId }
    }

    private fun cancelOnExchangeAsync(orders: List<PendingOrder>) {
        val client = hlClient ?: return
        if (!client.getWalletStatus().apiWalletConfigured) return
        val liveOids = orders.mapNotNull { ord -> ord.liveExchangeOid?.let { ord.assetIndex to it } }
        if (liveOids.isEmpty()) return
        scope.launch {
            for ((assetIdx, oid) in liveOids) {
                client.cancelOrder(assetIdx, oid)
            }
        }
    }

    private fun finalizePositionClose(pos: ActivePosition, exitPrice: Double, reason: String) {
        val remainPnl = computePnl(pos.side, pos.entryPrice, exitPrice, pos.remainingQuantity)
        val exitFee = (pos.remainingQuantity * exitPrice) * TAKER_FEE_RATE
        val totalNetPnl = pos.realizedPnlUsd + remainPnl - pos.feesPaidUsd - exitFee

        onExecutionLog(
            "CLOSE ${pos.coin} ${pos.side.label} (${pos.engine.label}) @ ${formatPx(exitPrice)} | PnL ${"%+.2f".format(totalNetPnl)} USD | $reason"
        )
        onTradeClosed(
            ClosedTradeEvent(
                positionId = pos.id,
                symbol = pos.symbol,
                coin = pos.coin,
                engine = pos.engine,
                side = pos.side,
                entryPrice = pos.entryPrice,
                exitPrice = exitPrice,
                quantity = pos.initialQuantity,
                leverage = pos.leverage,
                netPnlUsd = totalNetPnl,
                exitReason = reason,
                openedAtMs = pos.openedAtMs,
                closedAtMs = System.currentTimeMillis()
            )
        )
    }

    private fun computePnl(side: OrderSide, entry: Double, exit: Double, qty: Double): Double {
        return if (side == OrderSide.LONG) (exit - entry) * qty else (entry - exit) * qty
    }

    private fun formatPx(px: Double): String = when {
        px >= 1000.0 -> "%.2f".format(px)
        px >= 1.0 -> "%.4f".format(px)
        else -> "%.5f".format(px)
    }

    companion object {
        const val TAKER_FEE_RATE = 0.00035 // Hyperliquid Perp taker 3.5 bps
        const val MAKER_FEE_RATE = 0.0001  // Hyperliquid Perp maker 1.0 bps
        const val BREAK_EVEN_BUFFER_PCT = 0.12
    }
}
