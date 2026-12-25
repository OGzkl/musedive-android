// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.widthIn

/** A signal lamp: lit with a soft glow, or a dark socket. */
@Composable
fun Lamp(color: Color, lit: Boolean = true, modifier: Modifier = Modifier, size: Dp = 8.dp) {
    Canvas(modifier.size(size)) {
        val r = this.size.minDimension / 2
        if (lit) {
            drawCircle(Brush.radialGradient(listOf(color.copy(alpha = 0.55f), Color.Transparent), center, r * 2.2f), r * 2.2f)
        }
        drawCircle(if (lit) color else Signal.socket, r)
        if (!lit) drawCircle(Color.Black.copy(alpha = 0.65f), r - 2.dp.toPx())
        if (lit) drawCircle(Color.White.copy(alpha = 0.45f), r * 0.32f, center + Offset(-r * 0.3f, -r * 0.3f))
    }
}

/** A panel on the body: a lighter plate with rounded corners holding one group of controls. */
@Composable
fun Module(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .background(LocalPalette.current.surface, ContinuousShape(Radius.module))
            .padding(LocalLayout.current.panelPadding),
        verticalArrangement = Arrangement.spacedBy(Space.s),
        content = content,
    )
}

/** A group's heading: a fixed lowercase code ("01  language") and its title in the reader's language. */
@Composable
fun SectionHeading(code: String, title: String, modifier: Modifier = Modifier) {
    Text(title, modifier.padding(top = Space.xl, bottom = Space.s, start = Space.xs)
        .semantics { heading() }, style = MuseType.headline, color = LocalPalette.current.ink)
}

/** "01" on a dark tab, numbering setup steps. */
@Composable
fun NumberChip(number: Int, modifier: Modifier = Modifier) {
    val palette = LocalPalette.current
    Text(
        "%02d".format(number),
        style = MuseType.mono,
        color = palette.paper,
        modifier = modifier.background(palette.ink, ContinuousShape(4.dp)).padding(horizontal = 5.dp, vertical = 2.dp),
    )
}

/** One status line: a lamp that is lit when [ok], the name, and what it is now; optional small print below. */
@Composable
fun StatusRow(name: String, ok: Boolean, value: String, onOff: String, raw: String? = null) {
    val palette = LocalPalette.current
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { stateDescription = onOff }) {
        Row(Modifier.defaultMinSize(minHeight = 28.dp), verticalAlignment = Alignment.CenterVertically) {
            Lamp(Signal.done, lit = ok, modifier = Modifier.clearAndSetSemantics { })
            Spacer(Modifier.width(Space.s + Space.xs))
            Text(name, style = MuseType.note, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(Space.s))
            Text(value, Modifier.widthIn(max = LocalLayout.current.pageWidth * .38f), style = MuseType.note, color = palette.ink2)
        }
        raw?.let { Text(it, style = MuseType.mono, color = palette.ink2, modifier = Modifier.padding(start = 20.dp, top = 2.dp)) }
    }
}

/** A row that leaves the app or opens another page: the title and a small ↗ or › key cap. */
@Composable
fun ActionRow(title: String, onClick: () -> Unit, outward: Boolean = true, enabled: Boolean = true) {
    val palette = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .defaultMinSize(minHeight = 48.dp)
            .padding(vertical = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MuseType.note, color = if (enabled) palette.ink else palette.ink2, modifier = Modifier.weight(1f))
        Text(
            if (outward) "↗" else "›",
            style = MuseType.mono,
            color = palette.ink,
            modifier = Modifier
                .background(palette.key, ContinuousShape(6.dp))
                .padding(horizontal = 7.dp, vertical = 3.dp)
                .clearAndSetSemantics { },
        )
    }
}
