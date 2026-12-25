// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.a11y

import android.graphics.Rect
import android.graphics.Region
import android.graphics.RegionIterator
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

internal object VisibleArea {
    fun window(info: AccessibilityWindowInfo): Region {
        val bounds = Rect().also(info::getBoundsInScreen)
        if (Build.VERSION.SDK_INT < 30) return Region(bounds)
        return Region().also(info::getRegionInScreen).takeUnless { it.isEmpty } ?: Region(bounds)
    }

    fun normalized(box: Rect, width: Int, height: Int) = listOf(
        box.left.toDouble() / width, box.top.toDouble() / height,
        box.right.toDouble() / width, box.bottom.toDouble() / height,
    ).joinToString(",")

    fun offscreen(node: AccessibilityNodeInfo) = node.extras.getBoolean("offscreen", false)

    // A bounding rectangle can put the tap in a hole. Keep one contiguous, reachable rectangle.
    fun clip(box: Rect, area: Region): Boolean {
        if (box.isEmpty || area.quickReject(box)) return false
        if (area.quickContains(box)) return true
        val remaining = Region(area)
        if (!remaining.op(box, Region.Op.INTERSECT)) return false
        val iterator = RegionIterator(remaining)
        val piece = Rect()
        var best = 0L
        while (iterator.next(piece)) {
            val size = piece.width().toLong() * piece.height()
            if (size > best) {
                box.set(piece)
                best = size
            }
        }
        return best > 0
    }

    // Equal drawing orders are common in virtual hierarchies. Never infer opacity from index alone.
    fun children(parent: AccessibilityNodeInfo, area: Region, budget: IntArray,
                 visit: (Int, AccessibilityNodeInfo, Region) -> Unit) {
        val count = parent.childCount
        if (count == 0) return
        if (count > budget[0] || count > 512) { budget[0] = -1; return }
        val nodes = (0 until count).mapNotNull { i -> parent.getChild(i)?.let { i to it } }
        val layers = nodes.groupBy { it.second.drawingOrder }
        var open = area
        for (order in layers.keys.sortedDescending()) {
            val peers = layers.getValue(order)
            for ((i, child) in peers) {
                if (budget[0] <= 0) { budget[0] = -1; return }
                visit(i, child, open)
            }
            if (layers.size == 1) continue
            for ((_, child) in peers) {
                if (!child.isVisibleToUser || offscreen(child) ||
                    !(child.isClickable || child.isLongClickable || child.isEditable || child.isScrollable)) continue
                if (open === area) open = Region(area)
                open.op(Rect().also(child::getBoundsInScreen), Region.Op.DIFFERENCE)
            }
            if (open.isEmpty) break
        }
    }
}
