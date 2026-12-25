package gg.neighbor.musedive.ui.theme

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** Window dimensions after system bars and cutouts, independent of the animated IME. */
@Immutable
internal data class AdaptiveLayout(val width: Float, val height: Float, val fontScale: Float) {
    val short = height < 440f
    val compact = width < 350f || short
    val chatWidth = width.coerceAtMost(600f).dp
    val pageWidth = width.coerceAtMost(680f).dp
    val gutter = (width * .05f).coerceIn(12f, 32f).dp
    val panelPadding = when {
        width < 350f -> 12.dp
        width >= 600f -> 20.dp
        else -> 16.dp
    }
    val vertical = when {
        short -> 4.dp
        height < 600f -> 8.dp
        else -> 16.dp
    }
    val introSp = (chatWidth.value / 15f).coerceIn(22f, 28f).roundToInt()
    val bubbleFraction = .86f
    val actionHeight = if (short) 48.dp else 60.dp
    val keyPadding = if (compact || fontScale > 1.25f) 8.dp else 12.dp

    fun portraitSize(width: Float) = minOf((width * .52f).coerceIn(150f, 230f), width)

    // Use the measured space between the header and composer, including when the keyboard opens.
    fun portrait(availableWidth: Float, availableHeight: Float): PortraitLayout {
        val text = (introSp + 8) * 2 * fontScale + vertical.value * 2
        val large = minOf(portraitSize(availableWidth),
            (availableHeight - text).coerceAtLeast(72f))
        val small = minOf((availableWidth * .35f).coerceIn(100f, 150f), large,
            (availableHeight * .38f).coerceAtLeast(56f))
        val top = ((availableHeight - large - text) / 2).coerceAtLeast(0f)
        return PortraitLayout(large, small, top)
    }

    companion object {
        fun overlayDp(shortSide: Float, working: Boolean): Int =
            if (working) (shortSide * .23f).roundToInt().coerceIn(68, 96)
            else (shortSide * .13f).roundToInt().coerceIn(48, 60)
    }
}

@Immutable
internal data class PortraitLayout(val large: Float, val small: Float, val top: Float)
internal val LocalLayout = staticCompositionLocalOf<AdaptiveLayout> { error("MuseDiveTheme is required") }

/** Measure the actual button group inside its panel rather than the entire device. */
@Composable
internal fun ActionGroup(count: Int, modifier: Modifier = Modifier, content: @Composable (Modifier) -> Unit) {
    val layout = LocalLayout.current
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val gap = Space.s
        val required = (if (count == 2) 108 else 68) * layout.fontScale.coerceAtLeast(1f)
        if (maxWidth < required.dp * count + gap * (count - 1)) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
                content(Modifier.fillMaxWidth())
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                content(Modifier.weight(1f))
            }
        }
    }
}
