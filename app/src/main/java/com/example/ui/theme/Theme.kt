package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val ObsidianColorScheme = darkColorScheme(
    primary = ElectricCyan,
    onPrimary = OnElectricCyan,
    primaryContainer = ElectricCyanContainer,
    onPrimaryContainer = IceWhite,
    secondary = RoyalCobalt,
    onSecondary = OnRoyalCobalt,
    secondaryContainer = RoyalCobaltContainer,
    onSecondaryContainer = IceWhite,
    tertiary = PulseTeal,
    onTertiary = OnElectricCyan,
    tertiaryContainer = PulseTealContainer,
    onTertiaryContainer = IceWhite,
    background = ObsidianBg,
    onBackground = IceWhite,
    surface = ObsidianSurface,
    onSurface = IceWhite,
    surfaceVariant = ObsidianSurfaceHigh,
    onSurfaceVariant = MistSlate,
    surfaceContainerLowest = ObsidianBg,
    surfaceContainerLow = ObsidianSurface,
    surfaceContainer = ObsidianSurfaceHigh,
    surfaceContainerHigh = ObsidianSurfaceHighest,
    outline = ObsidianOutline,
    outlineVariant = ObsidianOutlineSubtle,
    error = StopCoral,
    onError = IceWhite,
    errorContainer = StopCoralContainer,
    onErrorContainer = IceWhite,
)

private val JoyrideShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

@Composable
fun JoyrideGeminiTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = ObsidianColorScheme,
        typography = JoyrideTypography,
        shapes = JoyrideShapes,
        content = content,
    )
}
