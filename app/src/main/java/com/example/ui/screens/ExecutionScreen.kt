package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.core.ActivePosition
import com.example.core.EngineType
import com.example.core.OrderSide
import com.example.data.local.EngineLogEntity
import com.example.data.local.TradeRecordEntity
import com.example.ui.components.MetricTile
import com.example.ui.components.TerminalCard
import com.example.ui.components.formatPrice
import com.example.ui.theme.EmpireGold
import com.example.ui.theme.EmpireGoldBright
import com.example.ui.theme.EmpireGoldDim
import com.example.ui.theme.HairlineBorder
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.ObsidianSurfaceBright
import com.example.ui.theme.SignalCrimson
import com.example.ui.theme.SignalCyan
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.worker.TradingUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ExecutionScreen(
    state: TradingUiState,
    tradeHistory: List<TradeRecordEntity>,
    auditLogs: List<EngineLogEntity>,
    onClosePosition: (String) -> Unit,
    onFlattenAll: () -> Unit,
    onRunOrphanClean: () -> Unit,
    onDispatchTactical: (OrderSide, EngineType) -> Unit,
    onClearHistory: () -> Unit,
    modifier: Modifier = Modifier
) {
    var selectedEngine by remember { mutableStateOf(EngineType.LIQUIDITY) }
    val totalUnrealized = state.positions.sumOf { it.unrealizedPnlUsd }
    val timeFormatter = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianBg),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "MESA DE EJECUCIÓN L1",
                            style = MaterialTheme.typography.headlineSmall,
                            color = EmpireGoldBright,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (state.walletStatus.apiWalletConfigured) {
                                "FIRMA NATIVA EIP-712 ACTIVA • reduceOnly: true"
                            } else {
                                "MODO SHADOW L1 • Configura API Wallet en Secrets"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.walletStatus.apiWalletConfigured) SignalEmerald else TextSecondary
                        )
                    }
                    if (state.positions.isNotEmpty()) {
                        OutlinedButton(
                            onClick = onFlattenAll,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("flatten_all_button"),
                            shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = SignalCrimson)
                        ) {
                            Text("CERRAR TODO", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            // PnL & Account Summary
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MetricTile(
                        label = "PNL FLOTANTE",
                        value = "${"%+.2f".format(totalUnrealized)} $",
                        subValue = "${state.positions.size} abiertas",
                        valueColor = if (totalUnrealized >= 0) SignalEmerald else SignalCrimson,
                        modifier = Modifier.weight(1f)
                    )
                    MetricTile(
                        label = "PNL REALIZADO",
                        value = "${"%+.2f".format(state.totalRealizedPnlUsd)} $",
                        subValue = "${tradeHistory.size} cerradas",
                        valueColor = if (state.totalRealizedPnlUsd >= 0) SignalEmerald else SignalCrimson,
                        modifier = Modifier.weight(1f)
                    )
                    MetricTile(
                        label = "BOOK L1",
                        value = "${state.pendingOrders.size}",
                        subValue = "${state.orphanReport.openReduceOnlyCount} reduceOnly",
                        valueColor = EmpireGoldBright,
                        modifier = Modifier.weight(0.9f)
                    )
                }
            }

            // Tactical L1 Order Dispatcher (Enforces Alo vs IOC automatically)
            item {
                TerminalCard(borderColor = EmpireGold.copy(alpha = 0.6f)) {
                    val activeTifLabel = if (selectedEngine == EngineType.LATENCY) "IOC Agresiva" else "Post-Only (Alo)"
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "DISPARO TÁCTICO L1 (${state.market.symbol.hyperliquidCoin})",
                            style = MaterialTheme.typography.labelMedium,
                            color = EmpireGoldBright,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = activeTifLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = SignalCyan
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        EngineType.entries.forEach { eng ->
                            val selected = eng == selectedEngine
                            OutlinedButton(
                                onClick = { selectedEngine = eng },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("tactical_engine_${eng.name.lowercase()}"),
                                shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp),
                                contentPadding = PaddingValues(horizontal = 4.dp),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = if (selected) EmpireGoldDim else ObsidianSurfaceBright.copy(alpha = 0.35f),
                                    contentColor = if (selected) EmpireGoldBright else TextSecondary
                                )
                            ) {
                                Text(
                                    text = when (eng) {
                                        EngineType.LIQUIDITY -> "Liq (Alo)"
                                        EngineType.LATENCY -> "L1 (IOC)"
                                        EngineType.GRID -> "Grid (Alo)"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = { onDispatchTactical(OrderSide.LONG, selectedEngine) },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("dispatch_long_button"),
                            shape = CutCornerShape(topStart = 10.dp, bottomEnd = 10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = SignalEmerald,
                                contentColor = ObsidianBg
                            )
                        ) {
                            Text(
                                text = "LONG ${state.capital.recommendedLeverage}x",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Button(
                            onClick = { onDispatchTactical(OrderSide.SHORT, selectedEngine) },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("dispatch_short_button"),
                            shape = CutCornerShape(topStart = 10.dp, bottomEnd = 10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = SignalCrimson,
                                contentColor = TextPrimary
                            )
                        ) {
                            Text(
                                text = "SHORT ${state.capital.recommendedLeverage}x",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            item {
                Text(
                    text = "POSICIONES ACTIVAS L1 (${state.positions.size})",
                    style = MaterialTheme.typography.labelMedium,
                    color = EmpireGold
                )
            }

            if (state.positions.isEmpty()) {
                item {
                    TerminalCard {
                        Text(
                            text = "Sin posiciones abiertas en Hyperliquid L1.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "El Worker 24/7 vigila barridos L2 (Alo), desfases Oracle/Mid P90 (IOC) y grillas ATR (Alo) automáticamente.",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextMuted
                        )
                    }
                }
            } else {
                items(state.positions, key = { it.id }) { pos ->
                    ActivePositionCard(pos = pos, onClose = { onClosePosition(pos.id) })
                }
            }

            // Book Hygiene (Orphan Cleaner 30s)
            item {
                TerminalCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "LIMPIADOR DE HUÉRFANAS L1 (30s)",
                                style = MaterialTheme.typography.labelMedium,
                                color = SignalCyan,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Próximo barrido en ${state.orphanReport.nextRunInSec}s • Canceladas: ${state.orphanReport.totalCleaned}",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary
                            )
                        }
                        OutlinedButton(
                            onClick = onRunOrphanClean,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("clean_orphans_button"),
                            shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.CleaningServices,
                                contentDescription = "Limpiar órdenes huérfanas",
                                modifier = Modifier.size(16.dp),
                                tint = EmpireGoldBright
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("BARRER", style = MaterialTheme.typography.labelSmall, color = EmpireGoldBright)
                        }
                    }
                }
            }

            // Trade History (Room)
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "HISTORIAL DEL IMPERIO (${tradeHistory.size})",
                        style = MaterialTheme.typography.labelMedium,
                        color = EmpireGold
                    )
                    if (tradeHistory.isNotEmpty()) {
                        OutlinedButton(
                            onClick = onClearHistory,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("clear_history_button"),
                            shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.DeleteSweep,
                                contentDescription = "Limpiar historial",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("LIMPIAR", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }

            if (tradeHistory.isNotEmpty()) {
                items(tradeHistory.take(12), key = { it.id }) { trade ->
                    val pnlColor = if (trade.netPnlUsd >= 0) SignalEmerald else SignalCrimson
                    TerminalCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "${trade.symbol} • ${trade.side} ${trade.leverage}x",
                                style = MaterialTheme.typography.labelLarge,
                                color = TextPrimary,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "${"%+.2f".format(trade.netPnlUsd)} USD",
                                style = MaterialTheme.typography.labelLarge,
                                color = pnlColor,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "${trade.engine} | In $${formatPrice(trade.entryPrice)} → Out $${formatPrice(trade.exitPrice)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary
                        )
                        Text(
                            text = "${timeFormatter.format(Date(trade.closedAtMs))} • ${trade.exitReason}",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextMuted
                        )
                    }
                }
            }

            // Live Event Audit Log
            item {
                Text(
                    text = "BITÁCORA HYPERLIQUID L1 (24/7)",
                    style = MaterialTheme.typography.labelMedium,
                    color = EmpireGold
                )
            }
            item {
                TerminalCard {
                    if (auditLogs.isEmpty()) {
                        Text("Registrando telemetría del worker...", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            auditLogs.take(12).forEach { log ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(timeFormatter.format(Date(log.timestampMs)), style = MaterialTheme.typography.labelSmall, color = TextMuted)
                                    Text("[${log.category}]", style = MaterialTheme.typography.labelSmall, color = EmpireGoldBright, fontWeight = FontWeight.Bold)
                                    Text(log.message, style = MaterialTheme.typography.bodySmall, color = TextPrimary, modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ActivePositionCard(
    pos: ActivePosition,
    onClose: () -> Unit
) {
    val sideColor = if (pos.side == OrderSide.LONG) SignalEmerald else SignalCrimson
    val pnlColor = if (pos.unrealizedPnlUsd >= 0) SignalEmerald else SignalCrimson

    TerminalCard(borderColor = sideColor.copy(alpha = 0.6f)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .clip(CutCornerShape(topStart = 6.dp, bottomEnd = 6.dp))
                        .background(sideColor.copy(alpha = 0.2f))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "${pos.side.label} ${pos.leverage}x • ${pos.tif.wireValue}",
                        style = MaterialTheme.typography.labelSmall,
                        color = sideColor,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Column {
                    Text(
                        text = "${pos.symbol.display} • ${pos.engine.label}",
                        style = MaterialTheme.typography.titleSmall,
                        color = TextPrimary
                    )
                    Text(
                        text = "Cant: ${"%.4f".format(pos.remainingQuantity)} | Margen $${"%.0f".format(pos.marginAllocatedUsd)}" +
                            (pos.liveExchangeOid?.let { " | L1 #$it" } ?: ""),
                        style = MaterialTheme.typography.labelSmall,
                        color = TextMuted
                    )
                }
            }
            OutlinedButton(
                onClick = onClose,
                modifier = Modifier
                    .height(48.dp)
                    .testTag("close_pos_${pos.id}"),
                shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp),
                contentPadding = PaddingValues(horizontal = 10.dp)
            ) {
                Icon(Icons.Filled.Close, contentDescription = "Cerrar posición", modifier = Modifier.size(16.dp), tint = SignalCrimson)
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("In: $${formatPrice(pos.entryPrice)}", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
            Text("L1: $${formatPrice(pos.currentPrice)}", style = MaterialTheme.typography.labelMedium, color = TextPrimary)
            Text("${"%+.2f".format(pos.unrealizedPnlUsd)} $", style = MaterialTheme.typography.labelLarge, color = pnlColor, fontWeight = FontWeight.Bold)
        }

        Spacer(modifier = Modifier.height(8.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            BracketBadge(
                title = if (pos.breakEvenMoved) "BE (+0.12%)" else "SL reduceOnly",
                value = "$${formatPrice(pos.trailingStop ?: pos.stopLoss)}",
                active = true,
                modifier = Modifier.weight(1f)
            )
            BracketBadge(
                title = if (pos.tp1Hit) "TP1 COBRADO" else "TP1 50% (1.5R)",
                value = "$${formatPrice(pos.takeProfit1)}",
                active = pos.tp1Hit,
                modifier = Modifier.weight(1f)
            )
            BracketBadge(
                title = "TP2 TRAILING",
                value = if (pos.tp1Hit) "$${formatPrice(pos.trailingStop ?: pos.stopLoss)}" else "Espera TP1",
                active = pos.tp1Hit,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun BracketBadge(title: String, value: String, active: Boolean, modifier: Modifier = Modifier) {
    val shape = CutCornerShape(topStart = 6.dp, bottomEnd = 6.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(if (active) EmpireGoldDim else ObsidianSurfaceBright.copy(alpha = 0.4f))
            .border(1.dp, if (active) EmpireGold.copy(alpha = 0.6f) else HairlineBorder, shape)
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        Text(text = title, style = MaterialTheme.typography.labelSmall, color = TextMuted)
        Text(text = value, style = MaterialTheme.typography.labelSmall, color = TextPrimary, fontWeight = FontWeight.Bold)
    }
}
