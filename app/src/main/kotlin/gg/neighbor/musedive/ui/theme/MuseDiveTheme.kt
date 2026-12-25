// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.waterfall
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Text styles. Short English labels on the panel are lowercase monospace and stay English in every language. */
object MuseType {
    val title = TextStyle(fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold)
    val phase = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold)
    val headline = TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
    val body = TextStyle(fontSize = 16.sp, lineHeight = 23.sp)
    val note = TextStyle(fontSize = 15.sp, lineHeight = 21.sp)
    val small = TextStyle(fontSize = 13.sp, lineHeight = 18.sp)
    val button = TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
    val keySmall = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
    val mono = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium)
    val brand = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold)
    val caption = TextStyle(fontSize = 30.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold)
}

@Composable
fun MuseDiveTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val palette = if (dark) Palette.Dark else Palette.Light
    val scheme = if (dark) darkColorScheme() else lightColorScheme()
    val colors = scheme.copy(
        primary = Signal.on,
        onPrimary = Color.White,
        primaryContainer = palette.key,
        onPrimaryContainer = palette.ink,
        secondary = palette.ink,
        onSecondary = palette.paper,
        background = palette.paper,
        onBackground = palette.ink,
        surface = palette.paper,
        onSurface = palette.ink,
        surfaceVariant = palette.surface,
        onSurfaceVariant = palette.ink2,
        surfaceContainerLowest = palette.surface,
        surfaceContainerLow = palette.surface,
        surfaceContainer = palette.surface,
        surfaceContainerHigh = palette.surface,
        surfaceContainerHighest = palette.key,
        outline = palette.ink2,
        outlineVariant = palette.hairline,
        error = Signal.stop,
    )
    val type = Typography(
        headlineMedium = MuseType.title,
        titleLarge = MuseType.phase,
        titleMedium = MuseType.headline,
        bodyLarge = MuseType.body,
        bodyMedium = MuseType.note,
        bodySmall = MuseType.small,
        labelLarge = MuseType.button,
        labelMedium = MuseType.mono,
    )
    CompositionLocalProvider(LocalPalette provides palette) {
        MaterialTheme(colorScheme = colors, typography = type) {
            // Use the window for breakpoints, and follow the animated IME only during layout.
            val safe = WindowInsets.systemBars.union(WindowInsets.displayCutout).union(WindowInsets.waterfall)
            BoxWithConstraints(Modifier.fillMaxSize().background(palette.paper).windowInsetsPadding(safe)) {
                val layout = AdaptiveLayout(maxWidth.value, maxHeight.value, LocalDensity.current.fontScale)
                CompositionLocalProvider(LocalContentColor provides palette.ink, LocalLayout provides layout) {
                    Box(Modifier.fillMaxSize().imePadding()) { content() }
                }
            }
        }
    }
}
