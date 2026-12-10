package com.example.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.core.CircuitBreakerState
import com.example.core.EngineConfig
import com.example.core.HyperliquidWalletStatus
import com.example.ui.components.ArtDecoDivider
import com.example.ui.components.TerminalCard
import com.example.ui.components.shortAddress
import com.example.ui.theme.EmpireGold
import com.example.ui.theme.EmpireGoldBright
import com.example.ui.theme.EmpireGoldDim
import com.example.ui.theme.GoldBorderBright
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.ObsidianSurfaceBright
import com.example.ui.theme.SignalCrimson
import com.example.ui.theme.SignalCyan
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import kotlin.math.roundToInt

@Composable
fun ConfigScreen(
    config: EngineConfig,
    walletStatus: HyperliquidWalletStatus,
    circuitBreaker: CircuitBreakerState,
    onSetMainnet: (Boolean) -> Unit,
    onUpdateConfig: ((EngineConfig) -> EngineConfig) -> Unit,
    onResetCircuitBreaker: () -> Unit,
    onResetDefaults: () -> Unit,
    modifier: Modifier = Modifier
) {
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
                        text = "BÓVEDA HYPERLIQUID L1",
                        style = MaterialTheme.typography.headlineSmall,
                        color = EmpireGoldBright,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "API Wallet (Agent), Red L1, Auto-Calibración P90 y Circuit Breaker 4h",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
            }

            // Native Hyperliquid L1 API Wallet Autonomy Card (Secrets Panel / BuildConfig)
            item {
                TerminalCard(borderColor = if (walletStatus.apiWalletConfigured) SignalEmerald else GoldBorderBright) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Filled.Key,
                                contentDescription = "Hyperliquid API Wallet",
                                tint = EmpireGoldBright,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "API WALLET L1 (PHANTOM AGENT EIP-712)",
                                style = MaterialTheme.typography.labelMedium,
                                color = EmpireGoldBright,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Text(
                            text = if (walletStatus.apiWalletConfigured) "AUTÓNOMA" else "SHADOW",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (walletStatus.apiWalletConfigured) SignalEmerald else SignalCrimson,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    WalletInfoRow("Red Activa", walletStatus.networkLabel, EmpireGoldBright)
                    WalletInfoRow("Agente Firmante (API)", shortAddress(walletStatus.agentAddress), if (walletStatus.apiWalletConfigured) SignalEmerald else TextMuted)
                    WalletInfoRow("Cuenta Master", shortAddress(walletStatus.masterAccountAddress), TextPrimary)
                    if (walletStatus.vaultAddress.isNotEmpty()) {
                        WalletInfoRow("Vault / Subcuenta", shortAddress(walletStatus.vaultAddress), SignalCyan)
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    ArtDecoDivider()
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Seguridad No-Custodial: La API Wallet se inyecta desde el panel Secrets (.env) vía BuildConfig. Solo puede firmar órdenes/cancelaciones/apalancamiento en /exchange y jamás puede retirar fondos.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextMuted
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    // Mainnet vs Testnet Switcher (100% Hyperliquid L1)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { onSetMainnet(true) },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("network_mainnet"),
                            shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (config.isMainnet) EmpireGoldDim else ObsidianSurfaceBright.copy(alpha = 0.4f),
                                contentColor = if (config.isMainnet) EmpireGoldBright else TextSecondary
                            )
                        ) {
                            Text("HL MAINNET", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = { onSetMainnet(false) },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("network_testnet"),
                            shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (!config.isMainnet) SignalCyan.copy(alpha = 0.16f) else ObsidianSurfaceBright.copy(alpha = 0.4f),
                                contentColor = if (!config.isMainnet) SignalCyan else TextSecondary
                            )
                        ) {
                            Text("HL TESTNET", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            // P90 Auto-Calibration & 4h Circuit Breaker Controls
            item {
                TerminalCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "AUTO-CALIBRACIÓN PERCENTIL P90 (500 TICKS)",
                                style = MaterialTheme.typography.labelMedium,
                                color = SignalCyan,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Ajusta dinámicamente el desfase Oracle/Mid, Delta y ATR en RAM.",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextMuted
                            )
                        }
                        Switch(
                            checked = config.p90AutoCalibrationEnabled,
                            onCheckedChange = { enabled -> onUpdateConfig { it.copy(p90AutoCalibrationEnabled = enabled) } },
                            modifier = Modifier.testTag("p90_toggle_switch"),
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = ObsidianBg,
                                checkedTrackColor = EmpireGold
                            )
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    ArtDecoDivider()
                    Spacer(modifier = Modifier.height(10.dp))

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Security, contentDescription = "Circuit Breaker", tint = SignalCrimson, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "CIRCUIT BREAKER AUTOMÁTICO (PAUSA 4 HORAS)",
                            style = MaterialTheme.typography.labelMedium,
                            color = SignalCrimson,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    ThresholdSlider(
                        label = "Drawdown Diario Máximo Global (%)",
                        valueText = "${"%.2f".format(config.dailyDrawdownBreakerPct)}%",
                        value = config.dailyDrawdownBreakerPct.toFloat().coerceIn(1.0f, 6.0f),
                        range = 1.0f..6.0f,
                        accent = SignalCrimson,
                        onValueChange = { v ->
                            val snapped = (v * 4f).roundToInt() / 4.0
                            onUpdateConfig { it.copy(dailyDrawdownBreakerPct = snapped) }
                        }
                    )
                    ThresholdSlider(
                        label = "Pérdidas Consecutivas por Motor (Lock 4h)",
                        valueText = "${config.consecutiveLossBreakerCount} pérdidas",
                        value = config.consecutiveLossBreakerCount.toFloat().coerceIn(2f, 6f),
                        range = 2f..6f,
                        accent = SignalCrimson,
                        onValueChange = { v -> onUpdateConfig { it.copy(consecutiveLossBreakerCount = v.roundToInt()) } }
                    )
                    if (circuitBreaker.dailyDrawdownPct > 0.0 || circuitBreaker.isGlobalLocked()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        OutlinedButton(
                            onClick = onResetCircuitBreaker,
                            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("config_reset_breaker_button"),
                            shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp)
                        ) {
                            Text("REINICIAR CONTADORES BREAKER 4H", style = MaterialTheme.typography.labelSmall, color = EmpireGoldBright)
                        }
                    }
                }
            }

            // Equity, Risk & Fail-Closed HALTED Latency Guard
            item {
                TerminalCard {
                    Text(
                        text = "CAPITAL, RIESGO Y GUARDIA HALTED",
                        style = MaterialTheme.typography.labelMedium,
                        color = SignalEmerald,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    ThresholdSlider(
                        label = "Capital de Referencia (USD)",
                        valueText = "$${String.format("%,.0f", config.totalEquityUsd)}",
                        value = config.totalEquityUsd.toFloat().coerceIn(1000f, 100000f),
                        range = 1000f..100000f,
                        accent = EmpireGold,
                        onValueChange = { v ->
                            val snapped = (v / 500f).roundToInt() * 500.0
                            onUpdateConfig { it.copy(totalEquityUsd = snapped) }
                        }
                    )
                    ThresholdSlider(
                        label = "Riesgo Fijo por Operación hasta SL (%)",
                        valueText = "${"%.2f".format(config.riskPerTradePct)}%",
                        value = config.riskPerTradePct.toFloat().coerceIn(0.5f, 2.0f),
                        range = 0.5f..2.0f,
                        accent = SignalEmerald,
                        onValueChange = { v ->
                            val snapped = (v * 20f).roundToInt() / 20.0
                            onUpdateConfig { it.copy(riskPerTradePct = snapped) }
                        }
                    )
                    ThresholdSlider(
                        label = "Latencia Máxima WS antes de HALTED",
                        valueText = "${config.maxLatencyMs} ms",
                        value = config.maxLatencyMs.toFloat().coerceIn(100f, 600f),
                        range = 100f..600f,
                        accent = SignalCyan,
                        onValueChange = { v ->
                            val snapped = ((v / 25f).roundToInt() * 25L)
                            onUpdateConfig { it.copy(maxLatencyMs = snapped) }
                        }
                    )
                }
            }

            // Orchestrator & Engine Thresholds
            item {
                TerminalCard {
                    Text(
                        text = "UMBRALES CUANTITATIVOS L1",
                        style = MaterialTheme.typography.labelMedium,
                        color = EmpireGoldBright,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    ThresholdSlider(
                        label = "ADX Máximo RANGO (Grillas Alo)",
                        valueText = "${config.adxRangeThreshold.toInt()}",
                        value = config.adxRangeThreshold.toFloat().coerceIn(12f, 24f),
                        range = 12f..24f,
                        accent = EmpireGold,
                        onValueChange = { v -> onUpdateConfig { it.copy(adxRangeThreshold = v.roundToInt().toDouble()) } }
                    )
                    ThresholdSlider(
                        label = "ADX Mínimo IMPULSO (Liquidez + IOC)",
                        valueText = "${config.adxImpulseThreshold.toInt()}",
                        value = config.adxImpulseThreshold.toFloat().coerceIn(22f, 40f),
                        range = 22f..40f,
                        accent = SignalEmerald,
                        onValueChange = { v -> onUpdateConfig { it.copy(adxImpulseThreshold = v.roundToInt().toDouble()) } }
                    )
                    ThresholdSlider(
                        label = "Caída OI 3m Cascada Liquidez (%)",
                        valueText = "-${"%.2f".format(config.oiDropCascadePct)}%",
                        value = config.oiDropCascadePct.toFloat().coerceIn(0.5f, 3.5f),
                        range = 0.5f..3.5f,
                        accent = SignalCyan,
                        onValueChange = { v ->
                            val snapped = (v * 10f).roundToInt() / 10.0
                            onUpdateConfig { it.copy(oiDropCascadePct = snapped) }
                        }
                    )
                }
            }

            // Restore Defaults
            item {
                OutlinedButton(
                    onClick = onResetDefaults,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("reset_defaults_button"),
                    shape = CutCornerShape(topStart = 10.dp, bottomEnd = 10.dp)
                ) {
                    Text(
                        text = "RESTAURAR ESPECIFICACIÓN IMPERIO L1",
                        style = MaterialTheme.typography.labelMedium,
                        color = EmpireGoldBright,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun WalletInfoRow(label: String, value: String, valueColor: Color) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        Text(text = value, style = MaterialTheme.typography.labelMedium, color = valueColor, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun ThresholdSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    accent: Color,
    onValueChange: (Float) -> Unit
) {
    Column(modifier = Modifier.padding(vertical = 4.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(text = label, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
            Text(text = valueText, style = MaterialTheme.typography.labelLarge, color = accent, fontWeight = FontWeight.Bold)
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = accent,
                activeTrackColor = accent,
                inactiveTrackColor = ObsidianSurfaceBright
            )
        )
    }
}
