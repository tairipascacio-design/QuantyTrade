package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.CapitalSnapshot
import com.example.core.ConnectionState
import com.example.core.HyperliquidWalletStatus
import com.example.core.MarketRegime
import com.example.core.StreamHealth
import com.example.core.TradingSymbol
import com.example.ui.theme.EmpireGold
import com.example.ui.theme.EmpireGoldBright
import com.example.ui.theme.EmpireGoldDim
import com.example.ui.theme.GoldBorderBright
import com.example.ui.theme.HairlineBorder
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.ObsidianSurfaceBright
import com.example.ui.theme.ObsidianSurfaceElevated
import com.example.ui.theme.SignalCrimson
import com.example.ui.theme.SignalCyan
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.SignalViolet
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

fun formatPrice(price: Double): String = when {
    price <= 0.0 -> "—"
    price >= 1000.0 -> String.format("%,.2f", price)
    price >= 1.0 -> String.format("%.4f", price)
    else -> String.format("%.5f", price)
}

fun shortAddress(addr: String): String {
    if (addr.length < 12) return "NO CONFIGURADA"
    return "${addr.take(6)}...${addr.takeLast(4)}"
}

fun regimeColor(regime: MarketRegime): Color = when (regime) {
    MarketRegime.RANGE -> EmpireGoldBright
    MarketRegime.IMPULSE -> SignalEmerald
    MarketRegime.CHAOS -> SignalCrimson
    MarketRegime.TRANSITION -> SignalCyan
}

fun regimeLabel(regime: MarketRegime): String = when (regime) {
    MarketRegime.RANGE -> "RANGO LATERAL"
    MarketRegime.IMPULSE -> "IMPULSO DIRECCIONAL"
    MarketRegime.CHAOS -> "CAOS • BLOQUEO 180s"
    MarketRegime.TRANSITION -> "TRANSICIÓN L1"
}

/**
 * Art Deco Miami 1983 beveled obsidian card with 24K gold hairline border.
 */
@Composable
fun TerminalCard(
    modifier: Modifier = Modifier,
    borderColor: Color = HairlineBorder,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = CutCornerShape(topStart = 12.dp, bottomEnd = 12.dp, topEnd = 4.dp, bottomStart = 4.dp)
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        color = ObsidianSurface,
        border = BorderStroke(1.dp, borderColor),
        tonalElevation = 2.dp
    ) {
        Column(
            modifier = Modifier
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            ObsidianSurfaceElevated.copy(alpha = 0.80f),
                            ObsidianSurface
                        )
                    )
                )
                .padding(16.dp),
            content = content
        )
    }
}

@Composable
fun SymbolSelectorRow(
    selected: TradingSymbol,
    onSelect: (TradingSymbol) -> Unit,
    modifier: Modifier = Modifier
) {
    val chipShape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp, topEnd = 2.dp, bottomStart = 2.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        TradingSymbol.entries.forEach { symbol ->
            val isSelected = symbol == selected
            val bg = if (isSelected) EmpireGoldDim else ObsidianSurfaceElevated
            val border = if (isSelected) EmpireGold else HairlineBorder
            Box(
                modifier = Modifier
                    .clip(chipShape)
                    .background(bg)
                    .border(1.dp, border, chipShape)
                    .clickable { onSelect(symbol) }
                    .testTag("symbol_chip_${symbol.hyperliquidCoin.lowercase()}")
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = symbol.hyperliquidCoin,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (isSelected) EmpireGoldBright else TextSecondary,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                )
            }
        }
    }
}

@Composable
fun HyperliquidStatusStrip(
    health: StreamHealth,
    wallet: HyperliquidWalletStatus,
    modifier: Modifier = Modifier
) {
    val wsColor = when (health.state) {
        ConnectionState.CONNECTED -> if (!health.halted) SignalEmerald else SignalCrimson
        ConnectionState.CONNECTING -> EmpireGold
        ConnectionState.HALTED -> SignalCrimson
        ConnectionState.DISCONNECTED -> SignalCrimson
    }
    val pillShape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp, topEnd = 2.dp, bottomStart = 2.dp)

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Hyperliquid L1 WS Latency Pill
        Row(
            modifier = Modifier
                .weight(1.1f)
                .clip(pillShape)
                .background(ObsidianSurfaceElevated)
                .border(1.dp, wsColor.copy(alpha = 0.6f), pillShape)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(wsColor)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (health.halted) "HALTED" else "HL L1 WS",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (health.halted) SignalCrimson else TextPrimary,
                    fontWeight = FontWeight.Bold
                )
            }
            Text(
                text = when {
                    health.nextBackoffSec > 0 -> "RECON ${health.nextBackoffSec}s"
                    health.latencyMs > 0L -> "${health.latencyMs}ms"
                    else -> "..."
                },
                style = MaterialTheme.typography.labelSmall,
                color = wsColor,
                fontWeight = FontWeight.Bold
            )
        }

        // API Wallet Autonomy Badge
        val walletColor = if (wallet.apiWalletConfigured) EmpireGoldBright else TextSecondary
        Row(
            modifier = Modifier
                .weight(1f)
                .clip(pillShape)
                .background(if (wallet.apiWalletConfigured) EmpireGoldDim else ObsidianSurfaceElevated)
                .border(1.dp, if (wallet.apiWalletConfigured) EmpireGold else HairlineBorder, pillShape)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = if (wallet.apiWalletConfigured) "API WALLET" else "SHADOW L1",
                style = MaterialTheme.typography.labelSmall,
                color = walletColor,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
            Text(
                text = if (wallet.apiWalletConfigured) "LIVE" else "SIM",
                style = MaterialTheme.typography.labelSmall,
                color = if (wallet.apiWalletConfigured) SignalEmerald else TextMuted,
                fontWeight = FontWeight.Bold
            )
        }

        // 24/7 Worker Pill
        Box(
            modifier = Modifier
                .clip(pillShape)
                .background(if (health.workerRunning24x7) SignalEmerald.copy(alpha = 0.14f) else ObsidianSurfaceElevated)
                .border(
                    1.dp,
                    if (health.workerRunning24x7) SignalEmerald.copy(alpha = 0.6f) else HairlineBorder,
                    pillShape
                )
                .padding(horizontal = 10.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "24/7",
                style = MaterialTheme.typography.labelSmall,
                color = if (health.workerRunning24x7) SignalEmerald else TextMuted,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
fun LivePriceChartCanvas(
    prices: List<Double>,
    vwap: Double,
    gridUpper: Double,
    gridLower: Double,
    regime: MarketRegime,
    modifier: Modifier = Modifier
) {
    val accent = regimeColor(regime)
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(136.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(ObsidianSurfaceBright.copy(alpha = 0.35f))
            .border(1.dp, HairlineBorder.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
    ) {
        if (prices.size < 2) return@Canvas

        val referenceValues = buildList {
            addAll(prices)
            if (vwap > 0.0) add(vwap)
            if (gridUpper > 0.0 && regime == MarketRegime.RANGE) add(gridUpper)
            if (gridLower > 0.0 && regime == MarketRegime.RANGE) add(gridLower)
        }
        val minVal = referenceValues.min()
        val maxVal = referenceValues.max()
        val span = (maxVal - minVal).coerceAtLeast(maxVal * 0.0005).coerceAtLeast(1e-6)
        val padY = size.height * 0.10f
        val usableH = size.height - (padY * 2f)

        fun yFor(v: Double): Float {
            val norm = ((v - minVal) / span).toFloat().coerceIn(0f, 1f)
            return size.height - padY - (norm * usableH)
        }

        for (i in 1..3) {
            val gy = size.height * (i / 4f)
            drawLine(
                color = HairlineBorder.copy(alpha = 0.38f),
                start = Offset(0f, gy),
                end = Offset(size.width, gy),
                strokeWidth = 1f
            )
        }

        val dashEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
        if (gridUpper > 0.0 && gridLower > 0.0 && regime == MarketRegime.RANGE) {
            val yUp = yFor(gridUpper)
            val yLow = yFor(gridLower)
            drawLine(EmpireGold.copy(alpha = 0.65f), Offset(0f, yUp), Offset(size.width, yUp), 1.5f, pathEffect = dashEffect)
            drawLine(EmpireGold.copy(alpha = 0.65f), Offset(0f, yLow), Offset(size.width, yLow), 1.5f, pathEffect = dashEffect)
        }

        if (vwap > 0.0) {
            val yVwap = yFor(vwap)
            drawLine(
                color = SignalCyan.copy(alpha = 0.7f),
                start = Offset(0f, yVwap),
                end = Offset(size.width, yVwap),
                strokeWidth = 1.6f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
            )
        }

        val stepX = size.width / (prices.size - 1).coerceAtLeast(1)
        val linePath = Path()
        val fillPath = Path()
        prices.forEachIndexed { index, px ->
            val x = index * stepX
            val y = yFor(px)
            if (index == 0) {
                linePath.moveTo(x, y)
                fillPath.moveTo(x, size.height)
                fillPath.lineTo(x, y)
            } else {
                linePath.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
        }
        fillPath.lineTo(size.width, size.height)
        fillPath.close()

        drawPath(
            path = fillPath,
            brush = Brush.verticalGradient(
                colors = listOf(accent.copy(alpha = 0.28f), Color.Transparent)
            )
        )
        drawPath(
            path = linePath,
            color = accent,
            style = Stroke(width = 2.6f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )

        val lastY = yFor(prices.last())
        drawCircle(accent.copy(alpha = 0.30f), radius = 9f, center = Offset(size.width - 4f, lastY))
        drawCircle(accent, radius = 4f, center = Offset(size.width - 4f, lastY))
    }
}

@Composable
fun MetricTile(
    label: String,
    value: String,
    subValue: String? = null,
    valueColor: Color = TextPrimary,
    modifier: Modifier = Modifier
) {
    val tileShape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp, topEnd = 2.dp, bottomStart = 2.dp)
    Column(
        modifier = modifier
            .clip(tileShape)
            .background(ObsidianSurfaceBright.copy(alpha = 0.55f))
            .border(1.dp, HairlineBorder.copy(alpha = 0.85f), tileShape)
            .padding(horizontal = 11.dp, vertical = 9.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = TextMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge,
            fontFamily = MonoFontFamily,
            color = valueColor,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
        if (subValue != null) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subValue,
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun CapitalAllocationBar(
    capital: CapitalSnapshot,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(10.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(ObsidianSurfaceBright),
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Box(Modifier.weight(0.40f).height(10.dp).background(SignalCyan))
            Box(Modifier.weight(0.25f).height(10.dp).background(EmpireGold))
            Box(Modifier.weight(0.15f).height(10.dp).background(SignalEmerald))
            Box(Modifier.weight(0.20f).height(10.dp).background(SignalCrimson.copy(alpha = 0.85f)))
        }
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            AllocationLegend("Liquidez 40%", "$${"%.0f".format(capital.liquidityUsedUsd)}/${"%.0f".format(capital.liquidityMaxUsd)}", SignalCyan)
            AllocationLegend("Grillas 25%", "$${"%.0f".format(capital.gridUsedUsd)}/${"%.0f".format(capital.gridMaxUsd)}", EmpireGold)
            AllocationLegend("IOC L1 15%", "$${"%.0f".format(capital.latencyUsedUsd)}/${"%.0f".format(capital.latencyMaxUsd)}", SignalEmerald)
            AllocationLegend("Bóveda 20%", "$${"%.0f".format(capital.reserveUsd)}", SignalCrimson)
        }
    }
}

@Composable
private fun AllocationLegend(title: String, amount: String, color: Color) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(color))
            Spacer(modifier = Modifier.width(4.dp))
            Text(text = title, style = MaterialTheme.typography.labelSmall, color = TextSecondary)
        }
        Text(text = amount, style = MaterialTheme.typography.labelSmall, color = TextPrimary, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun ArtDecoDivider(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(
                Brush.horizontalGradient(
                    colors = listOf(Color.Transparent, GoldBorderBright, EmpireGoldBright, GoldBorderBright, Color.Transparent)
                )
            )
    )
}
