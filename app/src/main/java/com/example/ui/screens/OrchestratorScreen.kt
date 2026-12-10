package com.example.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.core.ActivePosition
import com.example.core.EngineType
import com.example.core.MacroBias
import com.example.core.MarketRegime
import com.example.core.OrderSide
import com.example.core.RadarTokenSnapshot
import com.example.core.TradingSymbol
import com.example.risk.CapitalAllocator
import com.example.ui.components.ArtDecoDivider
import com.example.ui.components.CapitalAllocationBar
import com.example.ui.components.HyperliquidStatusStrip
import com.example.ui.components.LivePriceChartCanvas
import com.example.ui.components.MetricTile
import com.example.ui.components.SymbolSelectorRow
import com.example.ui.components.TerminalCard
import com.example.ui.components.formatPrice
import com.example.ui.components.regimeColor
import com.example.ui.components.regimeLabel
import com.example.ui.theme.EmpireCursiveFontFamily
import com.example.ui.theme.EmpireGold
import com.example.ui.theme.EmpireGoldBright
import com.example.ui.theme.EmpireGoldDim
import com.example.ui.theme.GoldBorderBright
import com.example.ui.theme.HairlineBorder
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.ObsidianSurface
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
fun OrchestratorScreen(
    state: TradingUiState,
    onSelectSymbol: (TradingSymbol) -> Unit,
    onFocusCoin: (String) -> Unit,
    onToggleAutoExecute: () -> Unit,
    onTriggerKillSwitch: () -> Unit,
    onResetCircuitBreaker: () -> Unit,
    modifier: Modifier = Modifier
) {
    val regimeColor = regimeColor(state.regime.regime)
    val ind = state.market.indicators
    val meta = state.market.assetMeta
    val cb = state.circuitBreaker
    val heroShape = CutCornerShape(topStart = 16.dp, bottomEnd = 16.dp, topEnd = 4.dp, bottomStart = 4.dp)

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
            // Scarface Miami 1983 Art Deco Hero Header — THE WORLD IS YOURS
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 162.dp)
                        .clip(heroShape)
                        .border(1.2.dp, GoldBorderBright, heroShape)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.img_empire_banner_1796871789447),
                        contentDescription = "The World Is Yours Art Deco Banner",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.matchParentSize()
                    )
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        ObsidianBg.copy(alpha = 0.48f),
                                        ObsidianBg.copy(alpha = 0.88f)
                                    )
                                )
                            )
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        // Full-width gleaming cursive title filling the top frame
                        Text(
                            text = "THE WORLD IS YOURS",
                            style = TextStyle(
                                fontFamily = EmpireCursiveFontFamily,
                                fontStyle = FontStyle.Italic,
                                fontWeight = FontWeight.Bold,
                                fontSize = 31.sp,
                                lineHeight = 36.sp,
                                letterSpacing = 1.2.sp,
                                shadow = Shadow(
                                    color = EmpireGold.copy(alpha = 0.65f),
                                    offset = Offset(0f, 2f),
                                    blurRadius = 14f
                                )
                            ),
                            color = EmpireGoldBright,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("hero_title_the_world_is_yours")
                        )

                        // Slightly more compact Pause/Armed + On/Off controls directly below THE WORLD IS YOURS
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = state.walletStatus.networkLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = TextSecondary
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Button(
                                    onClick = onToggleAutoExecute,
                                    modifier = Modifier
                                        .height(40.dp)
                                        .testTag("arm_engine_button"),
                                    shape = CutCornerShape(topStart = 7.dp, bottomEnd = 7.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (state.config.autoExecute) EmpireGold else ObsidianSurfaceBright,
                                        contentColor = if (state.config.autoExecute) ObsidianBg else TextPrimary
                                    ),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                                ) {
                                    Icon(
                                        imageVector = if (state.config.autoExecute) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                        contentDescription = if (state.config.autoExecute) "Pausar motor" else "Armar motor",
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = if (state.config.autoExecute) "ARMADO" else "PAUSA",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                IconButton(
                                    onClick = onTriggerKillSwitch,
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(CutCornerShape(topStart = 7.dp, bottomEnd = 7.dp))
                                        .background(SignalCrimson.copy(alpha = 0.22f))
                                        .border(1.dp, SignalCrimson, CutCornerShape(topStart = 7.dp, bottomEnd = 7.dp))
                                        .testTag("kill_switch_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.PowerSettingsNew,
                                        contentDescription = "Parada total de emergencia",
                                        tint = SignalCrimson,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }

                        Column {
                            ArtDecoDivider()
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "ASSET #${meta.assetIndex} • szDec=${meta.szDecimals} • tick=${meta.precision.tickSize}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = EmpireGoldBright
                                )
                                Text(
                                    text = "MAX ${meta.maxLeverage}x L1",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = SignalEmerald,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }

            // Perp Symbol Selector (100% Hyperliquid Perps)
            item {
                SymbolSelectorRow(
                    selected = state.config.selectedSymbol,
                    onSelect = onSelectSymbol
                )
            }

            // Hyperliquid L1 WS / HALTED / API Wallet / 24x7 Worker Strip
            item {
                HyperliquidStatusStrip(
                    health = state.market.health,
                    wallet = state.walletStatus
                )
            }

            // Central Regime Orchestrator Card
            item {
                TerminalCard(borderColor = regimeColor.copy(alpha = 0.65f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(9.dp).clip(CircleShape).background(regimeColor))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "ORQUESTADOR DE RÉGIMEN L1",
                                style = MaterialTheme.typography.labelMedium,
                                color = EmpireGold
                            )
                        }
                        if (state.regime.chaosLockRemainingSec > 0) {
                            Text(
                                text = "LOCK ${state.regime.chaosLockRemainingSec}s",
                                style = MaterialTheme.typography.labelMedium,
                                color = SignalCrimson,
                                fontWeight = FontWeight.Bold
                            )
                        } else {
                            MacroBiasChip(bias = state.regime.macroBias)
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = regimeLabel(state.regime.regime),
                        style = MaterialTheme.typography.headlineMedium,
                        color = regimeColor,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = state.regime.reason,
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        EngineStatusPill("M1 Liquidez Alo", state.regime.liquidityEnabled && !cb.isEngineLocked(EngineType.LIQUIDITY), SignalCyan, Modifier.weight(1f))
                        EngineStatusPill("M2 Micro-L1 IOC", state.regime.latencyEnabled && !cb.isEngineLocked(EngineType.LATENCY), SignalEmerald, Modifier.weight(1f))
                        EngineStatusPill("M3 Grillas Alo", state.regime.gridEnabled && !cb.isEngineLocked(EngineType.GRID), EmpireGoldBright, Modifier.weight(1f))
                    }
                }
            }

            // Live Global Multi-Token Radar (Top 10 Hyperliquid L1 + Active Triggers)
            item {
                GlobalUniverseRadarCard(
                    state = state,
                    focusedCoin = state.market.coin,
                    onFocusCoin = onFocusCoin
                )
            }

            // Live Price + Oracle vs L2 Mid Dislocation + Sparkline Chart
            item {
                TerminalCard(borderColor = GoldBorderBright.copy(alpha = 0.7f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Bottom
                    ) {
                        Column {
                            Text(
                                text = "${state.market.coin}-PERP • HYPERLIQUID L1",
                                style = MaterialTheme.typography.labelSmall,
                                color = EmpireGold
                            )
                            Text(
                                text = "$${formatPrice(state.market.midPrice.takeIf { it > 0 } ?: state.market.markPrice)}",
                                style = MaterialTheme.typography.displaySmall,
                                fontFamily = MonoFontFamily,
                                color = TextPrimary,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                text = "Oracle: $${formatPrice(state.market.oraclePrice)}",
                                style = MaterialTheme.typography.labelMedium,
                                color = TextSecondary
                            )
                            val disColor = if (abs(state.market.dislocationPct) >= state.latencyTelemetry.activeThresholdPct) {
                                SignalEmerald
                            } else EmpireGoldBright
                            Text(
                                text = "Δ Oracle ${"%+.3f".format(state.market.dislocationPct)}%",
                                style = MaterialTheme.typography.labelLarge,
                                color = disColor,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    LivePriceChartCanvas(
                        prices = state.market.recentPrices,
                        vwap = ind.vwap,
                        gridUpper = state.gridState.upperBound,
                        gridLower = state.gridState.lowerBound,
                        regime = state.regime.regime
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("VWAP: $${formatPrice(ind.vwap)}", style = MaterialTheme.typography.labelSmall, color = SignalCyan)
                        Text("POC: $${formatPrice(ind.poc)}", style = MaterialTheme.typography.labelSmall, color = EmpireGold)
                        Text("RAM 5m: ${ind.candles5mCount}v • 1H: ${ind.candles1hCount}v", style = MaterialTheme.typography.labelSmall, color = TextMuted)
                    }
                }
            }

            // P90 Auto-Calibration (Last 500 Ticks) + Circuit Breaker 4h Card
            item {
                val p90 = state.market.p90
                val breakerActive = cb.isGlobalLocked() || EngineType.entries.any { cb.isEngineLocked(it) }
                TerminalCard(borderColor = if (breakerActive) SignalCrimson else HairlineBorder) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = if (breakerActive) Icons.Filled.Warning else Icons.Filled.Bolt,
                                contentDescription = "Calibración P90 y Circuit Breaker",
                                tint = if (breakerActive) SignalCrimson else EmpireGoldBright,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "AUTO-CALIBRACIÓN P90 & BREAKER 4H",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (breakerActive) SignalCrimson else EmpireGoldBright,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Text(
                            text = "${p90.sampleCount}/${p90.targetSamples} TICKS",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (p90.isCalibrated) SignalEmerald else TextMuted
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { (p90.sampleCount.toFloat() / p90.targetSamples.toFloat()).coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp),
                        color = EmpireGold,
                        trackColor = ObsidianSurfaceBright
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MetricTile(
                            label = "P90 DESFASE L1",
                            value = "${"%.3f".format(p90.p90DislocationPct)}%",
                            subValue = if (p90.isCalibrated) "Calibrado" else "Aprendiendo",
                            valueColor = EmpireGoldBright,
                            modifier = Modifier.weight(1f)
                        )
                        MetricTile(
                            label = "P90 ATR RATIO",
                            value = "${"%.2f".format(p90.p90AtrRatio)}x",
                            subValue = "500 ticks RAM",
                            valueColor = SignalCyan,
                            modifier = Modifier.weight(1f)
                        )
                        MetricTile(
                            label = "DD DIARIO",
                            value = "${"%.2f".format(cb.dailyDrawdownPct)}%",
                            subValue = "Límite ${"%.1f".format(state.config.dailyDrawdownBreakerPct)}%",
                            valueColor = if (cb.dailyDrawdownPct >= state.config.dailyDrawdownBreakerPct * 0.7) SignalCrimson else SignalEmerald,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (breakerActive) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = cb.lockReason.ifEmpty { "Bloqueo de protección 4h activo" },
                                style = MaterialTheme.typography.bodySmall,
                                color = SignalCrimson,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            OutlinedButton(
                                onClick = onResetCircuitBreaker,
                                modifier = Modifier.height(48.dp).testTag("reset_breaker_button")
                            ) {
                                Text("LIBERAR", style = MaterialTheme.typography.labelSmall, color = EmpireGoldBright)
                            }
                        }
                    }
                }
            }

            // Quantitative Indicators Matrix (RAM State Buffer)
            item {
                TerminalCard {
                    Text(
                        text = "TELEMETRÍA EN RAM (HYPERLIQUID L1 PURO)",
                        style = MaterialTheme.typography.labelMedium,
                        color = EmpireGold
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MetricTile(
                            label = "ADX (14) 5m",
                            value = "%.1f".format(ind.adx5m),
                            subValue = "15m: ${"%.1f".format(ind.adx15m)}",
                            valueColor = when {
                                ind.adx5m > state.config.adxImpulseThreshold -> SignalEmerald
                                ind.adx5m < state.config.adxRangeThreshold -> EmpireGoldBright
                                else -> TextPrimary
                            },
                            modifier = Modifier.weight(1f)
                        )
                        MetricTile(
                            label = "ATR RATIO",
                            value = "${"%.2f".format(ind.atrRatio)}x",
                            subValue = "BBW: ${"%.2f".format(ind.bbw5m)}%",
                            valueColor = when {
                                ind.atrRatio > state.config.atrRatioChaosMin -> SignalCrimson
                                ind.atrRatio > state.config.atrRatioImpulseMin -> SignalEmerald
                                ind.atrRatio < state.config.atrRatioRangeMax -> EmpireGoldBright
                                else -> TextPrimary
                            },
                            modifier = Modifier.weight(1f)
                        )
                        MetricTile(
                            label = "OI Δ (3 MIN)",
                            value = "${"%+.2f".format(ind.oiChange3mPct)}%",
                            subValue = "Vol ${"%.1f".format(ind.volumeRatio5m)}x",
                            valueColor = if (ind.oiChange3mPct <= -state.config.oiDropCascadePct) SignalCrimson else TextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MetricTile(
                            label = "EMA 50 / 200 (1H)",
                            value = if (ind.ema50_1h >= ind.ema200_1h) "ALCISTA" else "BAJISTA",
                            subValue = "${formatPrice(ind.ema50_1h)} / ${formatPrice(ind.ema200_1h)}",
                            valueColor = if (ind.ema50_1h >= ind.ema200_1h) SignalEmerald else SignalCrimson,
                            modifier = Modifier.weight(1.3f)
                        )
                        MetricTile(
                            label = "FUNDING / H",
                            value = "${"%+.4f".format(state.market.fundingRateHourlyPct)}%",
                            subValue = if (abs(state.market.fundingRateHourlyPct) >= state.config.fundingExtremePct) "EXTREMO" else "NORMAL",
                            valueColor = if (abs(state.market.fundingRateHourlyPct) >= state.config.fundingExtremePct) EmpireGoldBright else SignalCyan,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // Capital Arbitrator & Adaptive Leverage Card
            item {
                TerminalCard(borderColor = GoldBorderBright.copy(alpha = 0.6f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Filled.Shield,
                                contentDescription = "Árbitro de capital",
                                tint = EmpireGoldBright,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "BÓVEDA Y ÁRBITRO (40/25/15/20)",
                                style = MaterialTheme.typography.labelMedium,
                                color = EmpireGoldBright
                            )
                        }
                        Text(
                            text = "LEV ${state.capital.recommendedLeverage}x",
                            style = MaterialTheme.typography.labelLarge,
                            color = SignalEmerald,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    CapitalAllocationBar(capital = state.capital)
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Capital: $${String.format("%,.2f", state.capital.totalEquityUsd)}",
                            style = MaterialTheme.typography.labelMedium,
                            color = TextPrimary
                        )
                        Text(
                            text = "Riesgo/Op: $${"%.2f".format(state.capital.riskPerTradeUsd)} (${"%.2f".format(state.config.riskPerTradePct)}%)",
                            style = MaterialTheme.typography.labelMedium,
                            color = TextSecondary
                        )
                    }
                }
            }

            // Clean borderless plain-text watermark (no borders, no boxes)
            item {
                Text(
                    text = stringResource(R.string.watermark_tug777),
                    style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 3.sp),
                    color = EmpireGold.copy(alpha = 0.45f),
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp)
                        .testTag("watermark_tug777")
                )
            }
        }
    }
}

@Composable
private fun MacroBiasChip(bias: MacroBias) {
    val (label, color) = when (bias) {
        MacroBias.BULLISH -> "MACRO LONG" to SignalEmerald
        MacroBias.BEARISH -> "MACRO SHORT" to SignalCrimson
        MacroBias.NEUTRAL -> "MACRO NEUTRAL" to TextSecondary
    }
    Box(
        modifier = Modifier
            .clip(CutCornerShape(topStart = 6.dp, bottomEnd = 6.dp))
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.55f), CutCornerShape(topStart = 6.dp, bottomEnd = 6.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = color, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun EngineStatusPill(
    title: String,
    active: Boolean,
    accent: Color,
    modifier: Modifier = Modifier
) {
    val shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(if (active) accent.copy(alpha = 0.14f) else ObsidianSurfaceBright.copy(alpha = 0.5f))
            .border(1.dp, if (active) accent.copy(alpha = 0.7f) else HairlineBorder, shape)
            .padding(horizontal = 6.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall,
            color = if (active) TextPrimary else TextMuted,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
        Text(
            text = if (active) "ACTIVO" else "PAUSA",
            style = MaterialTheme.typography.labelSmall,
            color = if (active) accent else TextMuted,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun GlobalUniverseRadarCard(
    state: TradingUiState,
    focusedCoin: String,
    onFocusCoin: (String) -> Unit
) {
    val radar = state.radar
    val activePositions = state.positions
    val slotsColor = if (activePositions.size >= CapitalAllocator.MAX_SIMULTANEOUS_POSITIONS) SignalCrimson else SignalEmerald

    TerminalCard(
        borderColor = GoldBorderBright.copy(alpha = 0.75f),
        modifier = Modifier.testTag("global_radar_card")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.Radar,
                    contentDescription = "Radar global multi-token Hyperliquid L1",
                    tint = EmpireGoldBright,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "RADAR GLOBAL L1 (TOP 10)",
                    style = MaterialTheme.typography.labelMedium,
                    color = EmpireGoldBright,
                    fontWeight = FontWeight.Bold
                )
            }
            Text(
                text = "CUPOS ${activePositions.size}/${CapitalAllocator.MAX_SIMULTANEOUS_POSITIONS}",
                style = MaterialTheme.typography.labelMedium,
                color = slotsColor,
                fontWeight = FontWeight.Bold
            )
        }

        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "Universo: ${radar.totalUniverseCount} pares • Líquidos (≥$5M Vol / ≥$1M OI): ${radar.liquidPairsCount} • WS Embudo: ${radar.subscribedCoins.size}",
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary
        )

        // Open Positions Trigger Strip: explicitly displays which token + engine triggered every open position
        if (activePositions.isNotEmpty()) {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "DISPAROS ACTIVOS EN CARTERA (MÁX 1 / TOKEN)",
                style = MaterialTheme.typography.labelSmall,
                color = EmpireGold
            )
            Spacer(modifier = Modifier.height(6.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                activePositions.forEach { pos ->
                    OpenPositionTriggerRow(pos = pos, onClick = { onFocusCoin(pos.coin) })
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        if (radar.top10Tokens.isEmpty()) {
            Text(
                text = "Escaneando universo perpetuo de Hyperliquid L1 cada 5s (metaAndAssetCtxs)...",
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                radar.top10Tokens.forEachIndexed { index, token ->
                    RadarTokenRow(
                        rank = index + 1,
                        token = token,
                        isFocused = token.coin.equals(focusedCoin, ignoreCase = true),
                        onClick = { onFocusCoin(token.coin) }
                    )
                }
            }
        }
    }
}

@Composable
private fun OpenPositionTriggerRow(
    pos: ActivePosition,
    onClick: () -> Unit
) {
    val sideColor = if (pos.side == OrderSide.LONG) SignalEmerald else SignalCrimson
    val pnlColor = if (pos.unrealizedPnlUsd >= 0.0) SignalEmerald else SignalCrimson
    val shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(sideColor.copy(alpha = 0.12f))
            .border(1.dp, sideColor.copy(alpha = 0.55f), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .testTag("radar_active_pos_${pos.coin}"),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "${pos.coin}-PERP • ${pos.side.label} ${pos.leverage}x (${pos.tif.wireValue})",
                style = MaterialTheme.typography.labelMedium,
                color = TextPrimary,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Disparado por: ${pos.engine.label}",
                style = MaterialTheme.typography.labelSmall,
                color = sideColor
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = "${"%+.2f".format(pos.unrealizedPnlUsd)} $",
                style = MaterialTheme.typography.labelMedium,
                fontFamily = MonoFontFamily,
                color = pnlColor,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "$${formatPrice(pos.currentPrice)}",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = MonoFontFamily,
                color = TextSecondary
            )
        }
    }
}

@Composable
private fun RadarTokenRow(
    rank: Int,
    token: RadarTokenSnapshot,
    isFocused: Boolean,
    onClick: () -> Unit
) {
    val rColor = regimeColor(token.regime)
    val shortRegime = when (token.regime) {
        MarketRegime.RANGE -> "RANGO"
        MarketRegime.IMPULSE -> "IMPULSO"
        MarketRegime.CHAOS -> "CAOS"
        MarketRegime.TRANSITION -> "TRANS"
    }
    val shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp)
    val borderColor = when {
        token.hasOpenPosition -> SignalEmerald.copy(alpha = 0.75f)
        isFocused -> EmpireGoldBright
        else -> HairlineBorder
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(if (isFocused) EmpireGoldDim.copy(alpha = 0.45f) else ObsidianSurfaceBright.copy(alpha = 0.35f))
            .border(1.dp, borderColor, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .testTag("radar_token_${token.coin}"),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1.35f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "#$rank ${token.coin}",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (isFocused) EmpireGoldBright else TextPrimary,
                    fontWeight = FontWeight.Bold
                )
                if (token.isSubscribedWs) {
                    Spacer(modifier = Modifier.width(5.dp))
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(SignalCyan)
                    )
                }
                if (token.hasOpenPosition && token.activePositionSide != null) {
                    Spacer(modifier = Modifier.width(6.dp))
                    val pColor = if (token.activePositionSide == OrderSide.LONG) SignalEmerald else SignalCrimson
                    Text(
                        text = token.activePositionSide.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = pColor,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            Text(
                text = "Vol ${formatCompactUsd(token.dayVolumeUsd)} • OI ${formatCompactUsd(token.openInterestUsd)} (${"%+.1f".format(token.oiChangePct)}%)",
                style = MaterialTheme.typography.labelSmall,
                color = TextMuted
            )
        }

        Column(
            modifier = Modifier.weight(0.9f),
            horizontalAlignment = Alignment.End
        ) {
            Text(
                text = "$${formatPrice(token.markPx)}",
                style = MaterialTheme.typography.labelMedium,
                fontFamily = MonoFontFamily,
                color = TextPrimary,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "Fund ${"%+.3f".format(token.fundingHourlyPct)}%",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = MonoFontFamily,
                color = if (abs(token.fundingHourlyPct) >= 0.04) EmpireGoldBright else TextSecondary
            )
        }

        Spacer(modifier = Modifier.width(8.dp))

        Box(
            modifier = Modifier
                .clip(CutCornerShape(topStart = 5.dp, bottomEnd = 5.dp))
                .background(rColor.copy(alpha = 0.16f))
                .border(1.dp, rColor.copy(alpha = 0.6f), CutCornerShape(topStart = 5.dp, bottomEnd = 5.dp))
                .padding(horizontal = 7.dp, vertical = 4.dp)
        ) {
            Text(
                text = shortRegime,
                style = MaterialTheme.typography.labelSmall,
                color = rColor,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

private fun formatCompactUsd(value: Double): String = when {
    value >= 1_000_000_000.0 -> "$${"%.1f".format(value / 1_000_000_000.0)}B"
    value >= 1_000_000.0 -> "$${"%.1f".format(value / 1_000_000.0)}M"
    value >= 1_000.0 -> "$${"%.0f".format(value / 1_000.0)}K"
    else -> "$${"%.0f".format(value)}"
}
