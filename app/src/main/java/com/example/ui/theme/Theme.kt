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
    onPrimary = Color(0xFF002029),
    primaryContainer = ElectricCyanDim,
    onPrimaryContainer = Color(0xFFB8F3FF),
    secondary = BroadcastCrimson,
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = BroadcastCrimsonDim,
    onSecondaryContainer = Color(0xFFFFD9DF),
    tertiary = StudioEmerald,
    onTertiary = Color(0xFF002110),
    tertiaryContainer = StudioEmeraldDim,
    onTertiaryContainer = Color(0xFF9CFFC2),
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
    outlineVariant = Color(0xFF1F293D),
    error = BroadcastCrimson,
    onError = Color.White,
    errorContainer = BroadcastCrimsonDim,
    onErrorContainer = Color(0xFFFFD9DF)
)

private val LoopCastLightColorScheme = lightColorScheme(
    primary = Color(0xFF006780),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFC2EDFA),
    onPrimaryContainer = Color(0xFF001F28),
    secondary = Color(0xFFC61D3D),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFD9DF),
    onSecondaryContainer = Color(0xFF40000D),
    tertiary = Color(0xFF006D39),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFF9DF6BE),
    onTertiaryContainer = Color(0xFF00210E),
    background = LightCanvas,
    onBackground = LightTextPrimary,
    surface = LightPanel,
    onSurface = LightTextPrimary,
    surfaceVariant = LightSurfaceHigh,
    onSurfaceVariant = LightTextSecondary,
    outline = LightBorder,
    error = Color(0xFFC61D3D),
    onError = Color.White
)

val StudioShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(22.dp)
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
