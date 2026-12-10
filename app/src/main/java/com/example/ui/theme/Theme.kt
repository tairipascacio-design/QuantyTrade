package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val MontanaEmpireColorScheme = darkColorScheme(
    primary = EmpireGold,
    onPrimary = ObsidianBg,
    primaryContainer = EmpireGoldDim,
    onPrimaryContainer = EmpireGoldBright,
    secondary = SignalEmerald,
    onSecondary = ObsidianBg,
    secondaryContainer = SignalEmeraldDim,
    onSecondaryContainer = SignalEmerald,
    tertiary = SignalCyan,
    onTertiary = ObsidianBg,
    tertiaryContainer = SignalCyanDim,
    onTertiaryContainer = SignalCyan,
    error = SignalCrimson,
    onError = TextPrimary,
    errorContainer = SignalCrimsonDim,
    onErrorContainer = SignalCrimson,
    background = ObsidianBg,
    onBackground = TextPrimary,
    surface = ObsidianSurface,
    onSurface = TextPrimary,
    surfaceVariant = ObsidianSurfaceElevated,
    onSurfaceVariant = TextSecondary,
    outline = HairlineBorder,
    outlineVariant = GoldBorderBright
)

@Composable
fun ApexFlowTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = MontanaEmpireColorScheme,
        typography = Typography,
        content = content
    )
}
