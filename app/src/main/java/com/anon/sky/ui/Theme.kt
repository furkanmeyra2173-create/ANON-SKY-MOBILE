package com.anon.sky.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Palette from the ANON SKY master specification.
val SkyBg = Color(0xFF080D18)
val SkyBottomBar = Color(0xFF0A1322)
val SkySurface = Color(0xFF101C2E)
val SkySurfaceHigh = Color(0xFF17283F)
val SkySurfaceLow = Color(0xFF0B1525)
val SkyBorder = Color(0xFF243E60)
val SkyBlue = Color(0xFF168BFF)
val SkyCyan = Color(0xFF38B8FF)
val SkyText = Color(0xFFF4F7FC)
val SkyMuted = Color(0xFFA9B8CC)
val SkyGreen = Color(0xFF4ADE80)
val SkyRed = Color(0xFFFF7085)
val SkyAmber = Color(0xFFFFC857)

private val SkyColors = darkColorScheme(
    primary = SkyBlue,
    onPrimary = Color.White,
    secondary = SkyCyan,
    onSecondary = Color(0xFF04131F),
    background = SkyBg,
    onBackground = SkyText,
    surface = SkySurface,
    onSurface = SkyText,
    surfaceVariant = SkySurfaceHigh,
    onSurfaceVariant = SkyMuted,
    outline = SkyBorder,
    error = SkyRed,
    onError = Color.White,
    primaryContainer = Color(0xFF123253),
    onPrimaryContainer = Color(0xFFBDE7FF)
)

@Composable
fun SkyTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = SkyColors, content = content)
}
