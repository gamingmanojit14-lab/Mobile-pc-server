package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val LoopCastDarkColorScheme = darkColorScheme(
    primary = ElectricCyan,
    onPrimary = Color(0xFF041D29),
    primaryContainer = ElectricCyanDim,
    onPrimaryContainer = Color(0xFFC8EEFF),
    secondary = BroadcastCrimson,
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = BroadcastCrimsonDim,
    onSecondaryContainer = Color(0xFFFFDCE2),
    tertiary = StudioEmerald,
    onTertiary = Color(0xFF04210F),
    tertiaryContainer = StudioEmeraldDim,
    onTertiaryContainer = Color(0xFFBBF7D0),
    background = StudioObsidian,
    onBackground = StudioTextPrimary,
    surface = StudioPanel,
    onSurface = StudioTextPrimary,
    surfaceVariant = StudioSurfaceHigh,
    onSurfaceVariant = StudioTextSecondary,
    surfaceContainerLowest = StudioObsidian,
    surfaceContainerLow = StudioPanel,
    surfaceContainer = StudioSurfaceHigh,
    surfaceContainerHigh = StudioSurfaceHighest,
    outline = StudioBorder,
    outlineVariant = Color(0xFF222938),
    error = BroadcastCrimson,
    onError = Color.White,
    errorContainer = BroadcastCrimsonDim,
    onErrorContainer = Color(0xFFFFDCE2)
)

private val LoopCastLightColorScheme = lightColorScheme(
    primary = Color(0xFF0284C7),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD8F1FF),
    onPrimaryContainer = Color(0xFF001E2E),
    secondary = Color(0xFFE11D48),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFE0E6),
    onSecondaryContainer = Color(0xFF3F0010),
    tertiary = Color(0xFF16A34A),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFDCFCE7),
    onTertiaryContainer = Color(0xFF052E16),
    background = LightCanvas,
    onBackground = LightTextPrimary,
    surface = LightPanel,
    onSurface = LightTextPrimary,
    surfaceVariant = LightSurfaceHigh,
    onSurfaceVariant = LightTextSecondary,
    outline = LightBorder,
    outlineVariant = Color(0xFFE5EAF2),
    error = Color(0xFFE11D48),
    onError = Color.White
)

val StudioShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(26.dp)
)

@Composable
fun LoopCastStudioTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) LoopCastDarkColorScheme else LoopCastLightColorScheme
    MaterialTheme(
        colorScheme = colorScheme,
        typography = StudioTypography,
        shapes = StudioShapes,
        content = content
    )
}
