package com.sunlocator.ar.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val SpaceVoid = Color(0xFF090D16)
val SpaceSurface = Color(0xFF111827)
val SpaceSurfaceVariant = Color(0xFF1A2438)
val SpaceBorder = Color(0xFF2B3A55)

val SolarGold = Color(0xFFFFD54F)
val SunriseAmber = Color(0xFFFF9800)
val SunsetCoral = Color(0xFFFF5722)
val SkyCyan = Color(0xFF4FC3F7)
val SummerPink = Color(0xFFFF80AB)
val CompassRed = Color(0xFFFF5252)
val StatusGreen = Color(0xFF69F0AE)
val TextPrimary = Color(0xFFF3F6FC)
val TextSecondary = Color(0xFF9FB0CC)

private val SunLocatorDarkColorScheme = darkColorScheme(
    primary = SolarGold,
    onPrimary = Color(0xFF1A1200),
    primaryContainer = Color(0xFF3E2D00),
    onPrimaryContainer = Color(0xFFFFE599),
    secondary = SkyCyan,
    onSecondary = Color(0xFF002433),
    secondaryContainer = Color(0xFF0E3548),
    onSecondaryContainer = Color(0xFFB3E5FC),
    tertiary = SunriseAmber,
    onTertiary = Color(0xFF291300),
    background = SpaceVoid,
    onBackground = TextPrimary,
    surface = SpaceSurface,
    onSurface = TextPrimary,
    surfaceVariant = SpaceSurfaceVariant,
    onSurfaceVariant = TextSecondary,
    outline = SpaceBorder,
    error = CompassRed,
    onError = Color.White
)

@Composable
fun SunLocatorTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = SunLocatorDarkColorScheme,
        content = content
    )
}
