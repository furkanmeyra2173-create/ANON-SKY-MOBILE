package com.anon.sky.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// V3 design system: strict monochrome (black, white, gray only).
val SkyBg = Color(0xFF050505)          // main background
val SkyBottomBar = Color(0xFF050505)
val SkySurface = Color(0xFF111111)     // main panels
val SkySurfaceLow = Color(0xFF191919)  // cards
val SkySurfaceHigh = Color(0xFF222222) // secondary surfaces
val SkyBorder = Color(0xFF333333)
val SkyText = Color(0xFFFFFFFF)        // primary text
val SkyMuted = Color(0xFFA0A0A0)       // secondary text
val SkyDim = Color(0xFF666666)         // passive text/icons

// Semantic aliases. Every one of them resolves to white or a gray tone.
val SkyAccent = Color(0xFFFFFFFF)      // active state / primary action
val SkyOk = Color(0xFFFFFFFF)
val SkyWarn = Color(0xFFA0A0A0)
val SkyDanger = Color(0xFFCCCCCC)

private val SkyColors = darkColorScheme(
    primary = SkyAccent,
    onPrimary = Color(0xFF050505),
    secondary = SkyMuted,
    onSecondary = Color(0xFF050505),
    background = SkyBg,
    onBackground = SkyText,
    surface = SkySurface,
    onSurface = SkyText,
    surfaceVariant = SkySurfaceHigh,
    onSurfaceVariant = SkyMuted,
    outline = SkyBorder,
    outlineVariant = SkyBorder,
    surfaceTint = SkySurface,
    surfaceBright = SkySurfaceHigh,
    surfaceDim = SkyBg,
    surfaceContainerLowest = SkyBg,
    surfaceContainerLow = SkySurface,
    surfaceContainer = SkySurface,
    surfaceContainerHigh = SkySurfaceLow,
    surfaceContainerHighest = SkySurfaceHigh,
    inverseSurface = SkyText,
    inverseOnSurface = SkyBg,
    error = SkyDanger,
    onError = Color(0xFF050505),
    primaryContainer = SkySurfaceHigh,
    onPrimaryContainer = SkyText
)

@Composable
fun SkyTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = SkyColors, content = content)
}
