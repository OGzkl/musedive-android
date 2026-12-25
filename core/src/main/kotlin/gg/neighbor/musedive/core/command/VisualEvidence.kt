// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.command

import kotlinx.serialization.json.*

/** Visual suggestions are evidence, never synthesized accessibility actions. */
internal object VisualEvidence {
    fun match(snapshot: ScreenSnapshot, vision: VisionRequest): JsonArray = buildJsonArray {
        if (vision.width <= 0 || vision.height <= 0) return@buildJsonArray
        val sx = snapshot.width / vision.width
        val sy = snapshot.height / vision.height
        val candidates = snapshot.items.filter { !it.password && it.width > 0 && it.height > 0 }
        val observations = vision.lines.orEmpty().take(40).map { "ocr" to it } +
            vision.icons.take(16).map { "icon" to it }
        for ((source, pixel) in observations) {
            if (pixel.text.isBlank() || pixel.password || pixel.width <= 0 || pixel.height <= 0) continue
            val box = pixel.copy(left = pixel.left * sx, right = pixel.right * sx,
                top = pixel.top * sy, bottom = pixel.bottom * sy, resourceId = null)
            val area = box.width * box.height
            var highest = 0.0
            var best = 0.0
            var tied = false
            var target: ScreenItem? = null
            for (node in candidates) {
                val w = minOf(node.right, box.right) - maxOf(node.left, box.left)
                val h = minOf(node.bottom, box.bottom) - maxOf(node.top, box.top)
                if (w <= 0 || h <= 0) continue
                val common = w * h
                val nodeArea = node.width * node.height
                val iou = common / (area + nodeArea - common)
                highest = maxOf(highest, iou)
                if (iou < .5 && common < .8 * minOf(area, nodeArea)) continue
                if (!node.clickable || node.scrollable || node.editable || !node.enabled ||
                    node.app != snapshot.packageName || node.text.isNotBlank() || !node.description.isNullOrBlank()) continue
                if (iou > best) {
                    best = iou
                    target = node
                    tied = false
                } else if (iou == best) tied = true
            }
            if (tied || (target == null && highest >= .1)) continue
            add(buildJsonObject {
                put("source", if (target == null) "vis_only" else source)
                put("box_dp", ScreenItems.entry(box))
                target?.let { put("handle", ScreenItems.handle(it)) }
            })
        }
    }

    /** Keep alignment separate from identity. A right aligned message need not be the owner's. */
    fun layout(screen: ScreenSnapshot, mode: String) = buildJsonArray {
        val visible = screen.items.filter { it.app == screen.packageName && !it.password && it.text.isNotBlank() }
            .sortedWith(compareBy<ScreenItem> { it.top }.thenBy { it.left }).take(80)
        if (mode == "chat") {
            for (node in visible) add(buildJsonObject {
                put("text", node.text.take(120))
                put("side", when {
                    node.centerX < screen.width * .25 -> "left"
                    node.centerX > screen.width * .75 -> "right"
                    else -> "unknown"
                })
            })
        } else {
            val cards = visible.filter { it.listKey != null && it.row != null }.groupBy {
                Triple(it.listKey, it.row, it.column)
            }
            for ((key, members) in cards) add(buildJsonObject {
                put("row", key.second)
                key.third?.let { put("column", it) }
                put("labels", JsonArray(members.map { JsonPrimitive(it.text.take(120)) }))
            })
        }
    }
}
