// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * The instrument look (MuseDive for iPhone's docs/DESIGN.md): a grey body, lighter modules and keys, one black
 * display, and colour only for signals and the main action.
 */
@Immutable
data class Palette(
    val paper: Color,
    val surface: Color,
    val key: Color,
    val ink: Color,
    val ink2: Color,
    val hairline: Color,
    val dark: Boolean,
) {
    companion object {
        val Light = Palette(
            paper = Color(0xFFFBF9F5),
            surface = Color.White,
            key = Color(0xFFF1EDE6),
            ink = Color(0xFF26221E),
            // 6.0:1 on paper, 6.7:1 on surface.
            ink2 = Color(0xFF535351),
            hairline = Color(0xFFE5DED4),
            dark = false,
        )
        val Dark = Palette(
            paper = Color(0xFF1B1917),
            surface = Color(0xFF292622),
            key = Color(0xFF36312C),
            ink = Color(0xFFF2F2F2),
            // 9.4:1 on paper, 8.6:1 on surface.
            ink2 = Color(0xFFB8B8B5),
            hairline = Color(0xFF2E2E2E),
            dark = true,
        )
    }
}

/** Colours that stay the same in light and dark. Filled keys carry black text on these. */
object Signal {
    val hero = Color(0xFFECC599)
    val stop = Color(0xFFF03A2E)
    /** A lamp that is off: its rim. */
    val socket = Color(0xFF757575)
    /** Switches that are on. */
    val on = Color(0xFF21854D)
    /** A step that is done. */
    val done = Color(0xFF31C66B)
    val night = Color(0xFF102931)
}

/** 8 dp grid: 24 outside, 16 inside a module. */
object Space {
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
    val side @androidx.compose.runtime.Composable get() = LocalLayout.current.gutter
}

object Radius {
    val key = 26.dp
    val module = 22.dp
    val display = 22.dp
}

val LocalPalette = staticCompositionLocalOf { Palette.Light }
