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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.core.DomSnapshot
import com.example.core.EngineType
import com.example.core.OrderSide
import com.example.ui.components.MetricTile
import com.example.ui.components.TerminalCard
import com.example.ui.components.formatPrice
import com.example.ui.theme.EmpireGold
import com.example.ui.theme.EmpireGoldBright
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
import kotlin.math.abs

@Composable
fun EnginesScreen(
    state: TradingUiState,
    modifier: Modifier = Modifier
) {
    val liq = state.liquidityTelemetry
    val lat = state.latencyTelemetry
    val grid = state.gridState
    val ind = state.market.indicators
    val cb = state.circuitBreaker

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
                Column {
                    Text(
                        text = "ARSENAL DE MOTORES L1",
                        style = MaterialTheme.typography.headlineSmall,
                        color = EmpireGoldBright,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${state.market.symbol.display} • Post-Only (Alo) en Liquidez/Grillas • IOC en Micro-L1",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
            }

            // MOTOR 1: LIQUIDITY SWEEP & ABSORPTION (Post-Only Alo)
            item {
                val lockedMins = cb.remainingMinutes(EngineType.LIQUIDITY)
                TerminalCard(borderColor = SignalCyan.copy(alpha = 0.6f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "MOTOR 1 • LIQUIDEZ & ORDER FLOW (Alo)",
                            style = MaterialTheme.typography.labelMedium,
                            color = SignalCyan,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (lockedMins > 0) "BREAKER ${lockedMins}m" else "SCORE ${(liq.score * 100).toInt()}%",
                            style = MaterialTheme.typography.labelLarge,
                            color = when {
                                lockedMins > 0 -> SignalCrimson
                                liq.score >= 0.62 -> SignalEmerald
                                else -> TextSecondary
                            },
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(text = liq.statusText, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        SignalChip("Barrido 20v", liq.sweepDetected, SignalCyan, Modifier.weight(1f))
                        SignalChip("Cascada OI", liq.oiCascadeDetected, SignalCrimson, Modifier.weight(1f))
                        SignalChip("Absorción", liq.deltaAbsorptionDetected, SignalEmerald, Modifier.weight(1f))
                        SignalChip("Muro L2", liq.nearWallDetected, EmpireGoldBright, Modifier.weight(1f))
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MetricTile(
                            label = "CVD 1m / 5m (L1)",
                            value = "%+.2f".format(ind.cvd1m),
                            subValue = "5m: ${"%+.2f".format(ind.cvd5m)}",
                            valueColor = if (ind.cvd1m >= 0) SignalEmerald else SignalCrimson,
                            modifier = Modifier.weight(1f)
                        )
                        MetricTile(
                            label = "DELTA Z-SCORE",
                            value = "%+.2fσ".format(ind.deltaZScore1m),
                            subValue = "Umbral ±1.80σ • P90",
                            valueColor = if (abs(ind.deltaZScore1m) > 1.8) EmpireGoldBright else TextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "PROFUNDIDAD DOM NIVEL 2 (HYPERLIQUID L1)",
                        style = MaterialTheme.typography.labelSmall,
                        color = EmpireGold
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    DomDepthVisualizer(dom = state.market.dom)

                    if (state.market.recentLiquidations.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "BARRIDOS INSTITUCIONALES EN CINTA (≥ $75K)",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextMuted
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        state.market.recentLiquidations.take(3).forEach { ev ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 2.dp),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "SWEEP ${ev.side.label} @ $${formatPrice(ev.price)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (ev.side == OrderSide.LONG) SignalCrimson else SignalEmerald
                                )
                                Text(
                                    text = "$${String.format("%,.0f", ev.notionalUsd)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = EmpireGoldBright
                                )
                            }
                        }
                    }
                }
            }

            // MOTOR 2: MICRO-L1 IMPULSE & ORACLE DISLOCATION (IOC)
            item {
                val lockedMins = cb.remainingMinutes(EngineType.LATENCY)
                TerminalCard(borderColor = SignalEmerald.copy(alpha = 0.6f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "MOTOR 2 • IMPULSO MICRO-L1 (IOC)",
                            style = MaterialTheme.typography.labelMedium,
                            color = SignalEmerald,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (lockedMins > 0) "BREAKER ${lockedMins}m" else "${"%.1f".format(lat.dislocationBps)} bps",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (lockedMins > 0) SignalCrimson else SignalEmerald,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(text = lat.statusText, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                    Spacer(modifier = Modifier.height(10.dp))

                    val progress = (abs(lat.dislocationPct) / lat.activeThresholdPct.coerceAtLeast(0.05)).toFloat().coerceIn(0f, 1f)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Oracle vs L2 Mid: ${"%+.3f".format(lat.dislocationPct)}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextPrimary
                        )
                        Text(
                            text = "Umbral P90: ${"%.3f".format(lat.activeThresholdPct)}% • Salida ≤0.03%",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextMuted
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(7.dp)
                            .clip(RoundedCornerShape(3.dp)),
                        color = if (progress >= 1f) SignalEmerald else EmpireGold,
                        trackColor = ObsidianSurfaceBright
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MetricTile(
                            label = "DESBALANCE DOM L2",
                            value = "%+.0f%%".format(lat.bookImbalanceRatio * 100.0),
                            subValue = if (lat.tapeVelocityMs > 0) "Vel ${lat.tapeVelocityMs}ms" else "Libro equilibrado",
                            valueColor = if (abs(lat.bookImbalanceRatio) >= 0.20) SignalEmerald else TextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        MetricTile(
                            label = "FILTRO FUNDING",
                            value = "${"%+.4f".format(lat.fundingHourlyPct)}%/h",
                            subValue = lat.fundingFilterBlockingSide?.let { "Bloquea ${it.label}" }
                                ?: if (lat.deltaNeutralOpportunity) "Delta-Neutral ON" else "Libre",
                            valueColor = if (lat.fundingFilterBlockingSide != null) EmpireGoldBright else SignalCyan,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // MOTOR 3: ADAPTIVE DYNAMIC GRIDS (Post-Only Alo)
            item {
                val lockedMins = cb.remainingMinutes(EngineType.GRID)
                TerminalCard(borderColor = EmpireGold.copy(alpha = 0.7f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "MOTOR 3 • GRILLAS DINÁMICAS (Post-Only Alo)",
                            style = MaterialTheme.typography.labelMedium,
                            color = EmpireGoldBright,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = when {
                                lockedMins > 0 -> "BREAKER ${lockedMins}m"
                                grid.active -> "ACTIVA"
                                else -> "EN ESPERA"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = when {
                                lockedMins > 0 -> SignalCrimson
                                grid.active -> EmpireGoldBright
                                else -> TextMuted
                            },
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(text = grid.statusText, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MetricTile(
                            label = "STEP NETO",
                            value = "${"%.2f".format(grid.stepPct)}%",
                            subValue = "Maker Alo ≥0.28%",
                            valueColor = EmpireGoldBright,
                            modifier = Modifier.weight(1f)
                        )
                        MetricTile(
                            label = "RANGO ±1.6×ATR",
                            value = "$${formatPrice(grid.lowerBound)}",
                            subValue = "Techo $${formatPrice(grid.upperBound)}",
                            modifier = Modifier.weight(1.3f)
                        )
                        MetricTile(
                            label = "FRENO 2V",
                            value = "${grid.outsideCandlesCount}/2",
                            subValue = if (grid.breakerTriggered) "DISPARADO" else "Seguro",
                            valueColor = if (grid.outsideCandlesCount > 0) SignalCrimson else SignalEmerald,
                            modifier = Modifier.weight(0.8f)
                        )
                    }
                    if (grid.levels.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "ESCALERA POST-ONLY (4 VENTAS / 4 COMPRAS)",
                            style = MaterialTheme.typography.labelSmall,
                            color = EmpireGold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            grid.levels.forEach { lvl ->
                                val sideColor = if (lvl.side == OrderSide.LONG) SignalEmerald else SignalCrimson
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(CutCornerShape(topStart = 6.dp, bottomEnd = 6.dp))
                                        .background(sideColor.copy(alpha = if (lvl.filled) 0.24f else 0.08f))
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "${if (lvl.side == OrderSide.LONG) "BUY" else "SELL"} N${abs(lvl.index)} (${lvl.weight}x)",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = sideColor,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = "$${formatPrice(lvl.price)}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = TextPrimary
                                    )
                                    Text(
                                        text = when {
                                            lvl.filled -> "EJECUTADO"
                                            lvl.active -> "ALO ARMADO"
                                            else -> "CONGELADO"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (lvl.filled) EmpireGoldBright else TextMuted
                                    )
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
private fun SignalChip(label: String, active: Boolean, color: Color, modifier: Modifier = Modifier) {
    val shape = CutCornerShape(topStart = 6.dp, bottomEnd = 6.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(if (active) color.copy(alpha = 0.2f) else ObsidianSurfaceBright.copy(alpha = 0.5f))
            .border(1.dp, if (active) color else HairlineBorder, shape)
            .padding(vertical = 6.dp, horizontal = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (active) color else TextMuted,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1
        )
    }
}

@Composable
private fun DomDepthVisualizer(dom: DomSnapshot) {
    if (dom.bids.isEmpty() || dom.asks.isEmpty()) {
        Text(
            text = "Sincronizando libro DOM Nivel 2 Hyperliquid L1...",
            style = MaterialTheme.typography.bodySmall,
            color = TextMuted
        )
        return
    }
    val topBids = dom.bids.take(5)
    val topAsks = dom.asks.take(5)
    val maxSize = (topBids + topAsks).maxOfOrNull { it.size }?.coerceAtLeast(0.0001) ?: 1.0

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            topBids.forEach { level ->
                val isWall = dom.bidWallNearPrice?.price == level.price
                DomLevelRow(
                    price = formatPrice(level.price),
                    sizeText = "%.2f".format(level.size),
                    fraction = (level.size / maxSize).toFloat().coerceIn(0.05f, 1f),
                    color = if (isWall) EmpireGoldBright else SignalEmerald,
                    isWall = isWall
                )
            }
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            topAsks.forEach { level ->
                val isWall = dom.askWallNearPrice?.price == level.price
                DomLevelRow(
                    price = formatPrice(level.price),
                    sizeText = "%.2f".format(level.size),
                    fraction = (level.size / maxSize).toFloat().coerceIn(0.05f, 1f),
                    color = if (isWall) EmpireGoldBright else SignalCrimson,
                    isWall = isWall
                )
            }
        }
    }
}

@Composable
private fun DomLevelRow(
    price: String,
    sizeText: String,
    fraction: Float,
    color: Color,
    isWall: Boolean
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(4.dp))
            .background(ObsidianSurfaceBright.copy(alpha = 0.45f))
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(fraction)
                .height(22.dp)
                .background(color.copy(alpha = if (isWall) 0.35f else 0.18f))
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = price,
                style = MaterialTheme.typography.labelSmall,
                color = color,
                fontWeight = if (isWall) FontWeight.Bold else FontWeight.Medium
            )
            Text(
                text = if (isWall) "${sizeText} ★" else sizeText,
                style = MaterialTheme.typography.labelSmall,
                color = TextPrimary
            )
        }
    }
}
