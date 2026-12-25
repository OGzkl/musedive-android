// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** One text on the screen, its box in dp (origin top-left of the whole display). [ref] is the app's node handle. */
data class ScreenItem(
    val text: String,
    val left: Double,
    val top: Double,
    val right: Double,
    val bottom: Double,
    val editable: Boolean = false,
    val focused: Boolean = false,
    val checked: Boolean = false,
    val selected: Boolean = false,
    val hint: Boolean = false,
    val password: Boolean = false,
    val ref: Any? = null,
    /** The package of the window the text is in, when known. */
    val app: String? = null,
    val resourceId: String? = null,
    val windowId: Int? = null,
    val role: String? = null,
    val row: Int? = null,
    val column: Int? = null,
    val enabled: Boolean = true,
    val clickable: Boolean = false,
    val scrollable: Boolean = false,
    val within: String? = null,
    val description: String? = null,
    val placeholder: String? = null,
    val listKey: String? = null,
) {
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2
    val width get() = right - left
    val height get() = bottom - top
}

/** What the screen shows right now, in dp. [packageName] is the active window's app; [visiblePackages] every window's. */
data class ScreenSnapshot(
    val width: Double,
    val height: Double,
    val items: List<ScreenItem>,
    val packageName: String? = null,
    val keyboardVisible: Boolean = false,
    val visiblePackages: Set<String> = setOfNotNull(packageName),
    val protectedContent: Boolean = false,
    val incomplete: Boolean = false,
    val visualFallbackSuggested: Boolean = false,
    val visualRegion: String? = null,
)

/** Turns the reader's raw nodes into the `texts` Muse gets: the iPhone's `{text, x, y, w, h}` shape and order. */
object ScreenItems {
    private val sensitive = Regex("验证码|动态口令|支付密码|银行卡号|one.time (code|password)|verification code|security code", RegexOption.IGNORE_CASE)
    fun protected(items: List<ScreenItem>) = items.any { it.password || sensitive.containsMatchIn(it.text) ||
        sensitive.containsMatchIn(it.description.orEmpty()) || sensitive.containsMatchIn(it.placeholder.orEmpty()) }
    const val MAX_ITEMS = 300
    const val MAX_CHARS = 200
    const val PASSWORD_TEXT = "[password field]"
    /** Texts whose centres are within this share of the screen height count as one row (the iPhone's 0.015). */
    const val ROW_SHARE = 0.015

    fun arrange(raw: List<ScreenItem>, width: Double, height: Double, full: Boolean = false): List<ScreenItem> {
        val cleaned = raw.mapNotNull { clip(it, width, height) }
            .map { if (it.password) it.copy(text = PASSWORD_TEXT) else it }
            .map { it.copy(text = shortened(it.text.trim())) }
            .filter { it.text.isNotEmpty() || it.editable || it.clickable }
        val sorted = ordered(withoutRepeats(cleaned), height)
        return if (full) sorted else sorted.take(MAX_ITEMS)
    }

    /**
     * Collapses multi-label items belonging to the same list row (non-empty `listKey` + `row`) into a single
     * compact row item ("Title · Subtitle"), and folds purely decorative display labels strictly inside a
     * clickable row container. Preserves editable, focused, password, and independent clickable targets.
     */
    fun collapseRows(items: List<ScreenItem>): List<ScreenItem> {
        if (items.size <= 1) return items
        data class RowGroupKey(val windowId: Int?, val app: String?, val listKey: String, val row: Int, val column: Int?)
        val groupIndices = linkedMapOf<RowGroupKey, MutableList<Int>>()
        for (i in items.indices) {
            val it = items[i]
            if (!it.password && !it.editable && !it.focused && it.listKey != null && it.row != null) {
                groupIndices.getOrPut(RowGroupKey(it.windowId, it.app, it.listKey, it.row, it.column)) { mutableListOf() }.add(i)
            }
        }
        val mergedByFirst = hashMapOf<Int, ScreenItem>()
        val dropped = hashSetOf<Int>()
        for (indices in groupIndices.values) {
            if (indices.size <= 1) continue
            val group = indices.map { items[it] }
            // Keep separate interactive buttons within the same row untouched; only collapse display-text rows.
            val clickableTexts = group.count { it.clickable }
            if (clickableTexts > 1) continue
            val parts = group.mapNotNull { it.text.trim().takeIf(String::isNotEmpty) }.distinct()
            if (parts.isEmpty()) continue
            val primary = group.firstOrNull { it.clickable } ?: group.first()
            val merged = primary.copy(
                text = shortened(parts.joinToString(" · ")),
                left = group.minOf { it.left },
                top = group.minOf { it.top },
                right = group.maxOf { it.right },
                bottom = group.maxOf { it.bottom },
                clickable = group.any { it.clickable },
                checked = group.any { it.checked },
                selected = group.any { it.selected },
                enabled = group.any { it.enabled },
            )
            mergedByFirst[indices.first()] = merged
            for (k in 1 until indices.size) dropped.add(indices[k])
        }
        val afterList = items.indices.mapNotNull { i ->
            if (i in dropped) null else mergedByFirst[i] ?: items[i]
        }
        // Fold non-interactive pure-display labels contained strictly inside a single clickable container.
        val absorbed = hashSetOf<Int>()
        val extraLabels = hashMapOf<Int, MutableList<String>>()
        for (i in afterList.indices) {
            val child = afterList[i]
            if (child.password || child.editable || child.focused || child.clickable || child.scrollable || child.text.isBlank()) continue
            var containerIdx = -1
            var containerArea = Double.MAX_VALUE
            for (j in afterList.indices) {
                if (j == i) continue
                val parent = afterList[j]
                if (!parent.clickable || parent.password || parent.editable || parent.windowId != child.windowId || parent.app != child.app) continue
                if (parent.left <= child.left && parent.top <= child.top && parent.right >= child.right && parent.bottom >= child.bottom) {
                    val area = parent.width * parent.height
                    if (area < containerArea) {
                        containerArea = area
                        containerIdx = j
                    }
                }
            }
            if (containerIdx >= 0) {
                absorbed.add(i)
                extraLabels.getOrPut(containerIdx) { mutableListOf() }.add(child.text)
            }
        }
        if (absorbed.isEmpty()) return afterList
        return afterList.indices.mapNotNull { i ->
            if (i in absorbed) return@mapNotNull null
            val item = afterList[i]
            val extras = extraLabels[i] ?: return@mapNotNull item
            val combined = (listOfNotNull(item.text.takeIf(String::isNotBlank)) + extras).distinct()
            item.copy(text = shortened(combined.joinToString(" · ")))
        }
    }

    fun toJson(
        items: List<ScreenItem>,
        detailed: Boolean = false,
        height: Double = Double.MAX_VALUE,
        prefer: String? = null,
        compact: Boolean = false,
        pkg: String? = null,
    ): JsonArray {
        val source = if (compact) collapseRows(items) else items
        val ranked = source.indices.sortedBy { i ->
            val item = source[i]
            when {
                item.focused || item.editable -> 0
                !prefer.isNullOrBlank() && item.text.contains(prefer, ignoreCase = true) -> 1
                item.clickable && item.centerY >= height * .75 -> 2
                item.clickable || item.scrollable -> 3
                else -> 4
            }
        }
        val output = sortedMapOf<Int, JsonObject>()
        var budget = 160 * 1024
        for (i in ranked.take(MAX_ITEMS)) {
            val obj = describe(source[i], detailed, compact, pkg)
            val cost = estimateUtf8Bytes(obj) + 1
            if (cost <= budget) {
                output[i] = obj
                budget -= cost
            }
        }
        return JsonArray(output.values.toList())
    }

    private fun estimateUtf8Bytes(obj: JsonObject): Int = obj.toString().toByteArray().size

    // A selector only. VisualFrame.claim also checks the full live snapshot, window, epoch and TTL.
    fun handle(item: ScreenItem): String {
        val structure = listOf(item.role, item.app, item.windowId, item.within, item.listKey,
            item.row, item.column, item.resourceId, item.editable, item.clickable, item.description,
            item.left.roundToInt(), item.top.roundToInt(), item.right.roundToInt(), item.bottom.roundToInt())
        return "v1.${item.text.hashCode().toUInt().toString(36)}.${structure.hashCode().toUInt().toString(36)}"
    }

    private fun describe(item: ScreenItem, detailed: Boolean, compact: Boolean = false, pkg: String? = null): JsonObject =
        if (!detailed || item.password) entry(item, compact, pkg) else buildJsonObject {
            entry(item, compact, pkg).forEach { (key, value) -> put(key, value) }
            if (!compact && item.enabled && !item.scrollable) put("handle", JsonPrimitive(handle(item)))
            item.role?.let { put("role", JsonPrimitive(it)) }
            item.row?.let { put("row", JsonPrimitive(it)) }
            item.column?.let { put("column", JsonPrimitive(it)) }
            put("enabled", JsonPrimitive(item.enabled))
            put("clickable", JsonPrimitive(item.clickable))
            if (item.scrollable) put("scrollable", JsonPrimitive(true))
            item.within?.let { put("within", JsonPrimitive(shortenId(it, compact, pkg))) }
            item.description?.let { put("description", JsonPrimitive(it)) }
            item.placeholder?.let { put("placeholder", JsonPrimitive(it)) }
        }

    fun entry(item: ScreenItem, compact: Boolean = false, pkg: String? = null): JsonObject = buildJsonObject {
        put("text", JsonPrimitive(item.text))
        put("x", JsonPrimitive(item.centerX.roundToInt()))
        put("y", JsonPrimitive(item.centerY.roundToInt()))
        put("w", JsonPrimitive(item.width.roundToInt()))
        put("h", JsonPrimitive(item.height.roundToInt()))
        if (item.editable) put("editable", JsonPrimitive(true))
        if (item.focused) put("focused", JsonPrimitive(true))
        if (item.checked) put("checked", JsonPrimitive(true))
        if (item.selected) put("selected", JsonPrimitive(true))
        if (item.hint) put("hint", JsonPrimitive(true))
        if (item.password) put("password", JsonPrimitive(true))
        else item.resourceId?.let { id ->
            // In compact mode omit redundant resource_id on labeled text items; keep shortened id on unlabelled icon controls.
            if (!compact || item.text.isBlank()) {
                put("resource_id", JsonPrimitive(shortenId(id, compact, pkg ?: item.app)))
            }
        }
    }

    private fun shortenId(id: String, compact: Boolean, pkg: String?): String {
        if (!compact || pkg.isNullOrBlank()) return id
        val prefix = "$pkg:id/"
        return if (id.startsWith(prefix)) "id/" + id.removePrefix(prefix) else id
    }

    private fun shortened(text: String) = if (text.length > MAX_CHARS) text.take(MAX_CHARS - 1) + "…" else text

    private fun clip(item: ScreenItem, width: Double, height: Double): ScreenItem? {
        val l = item.left.coerceIn(0.0, width)
        val r = item.right.coerceIn(0.0, width)
        val t = item.top.coerceIn(0.0, height)
        val b = item.bottom.coerceIn(0.0, height)
        if (r - l < 1 || b - t < 1) return null
        return item.copy(left = l, top = t, right = r, bottom = b)
    }

    /** A container repeating a text inside its own box adds nothing: the innermost box stays (first one on a tie). */
    private fun withoutRepeats(items: List<ScreenItem>): List<ScreenItem> {
        val groups = items.indices.groupBy { items[it].text }
        return items.filterIndexed { i, outer ->
            outer.text.isBlank() || groups.getValue(outer.text).none { j ->
                val inner = items[j]
                j != i && inner.windowId == outer.windowId && inner.resourceId == outer.resourceId &&
                    inner.row == outer.row && inner.editable == outer.editable &&
                    outer.left <= inner.left && outer.top <= inner.top && outer.right >= inner.right && outer.bottom >= inner.bottom &&
                    (inner.width < outer.width || inner.height < outer.height || j < i)
            }
        }
    }

    /**
     * Top to bottom, then left to right within a row. Rows are formed by walking down from the topmost text, so
     * the order is total (a pairwise "close enough" comparison is not transitive and breaks sorting).
     */
    private fun ordered(items: List<ScreenItem>, height: Double): List<ScreenItem> {
        val band = height * ROW_SHARE
        val byY = items.sortedWith(compareBy<ScreenItem> { it.centerY }.thenBy { it.centerX })
        val rows = mutableListOf<MutableList<ScreenItem>>()
        for (item in byY) {
            val row = rows.lastOrNull()
            if (row != null && item.centerY - row.first().centerY <= band) row += item else rows += mutableListOf(item)
        }
        return rows.flatMap { row -> row.sortedBy { it.centerX } }
    }
}

/** A fingerprint of what is on the screen, to tell whether an action changed it. */
object TreeSignature {
    private val volatileStandalone = Regex("""\d{1,2}:\d{2}(:\d{2})?|\d+(\.\d+)?\s*(%|s|ms|秒|KB/s|MB/s|B/s)""")

    /** Folds standalone ticking clocks, countdowns, percentages and transfer rates without blurring labels like "Step 1". */
    fun foldDynamic(text: String): String {
        if (text.isEmpty() || !text.any { it in '0'..'9' }) return text
        val trimmed = text.trim()
        return if (volatileStandalone.matches(trimmed)) "<#>" else text
    }

    fun of(snapshot: ScreenSnapshot): Int = snapshot.items.map {
        listOf(it.text, it.left.roundToInt(), it.top.roundToInt(), it.right.roundToInt(), it.bottom.roundToInt(),
            it.checked, it.selected, it.focused)
    }.hashCode() * 31 + (snapshot.packageName?.hashCode() ?: 0)

    /** Layout + static semantics signature resilient to ticking clocks, video timers and progress counters. */
    fun structural(snapshot: ScreenSnapshot): Int = snapshot.items.map {
        listOf(foldDynamic(it.text), it.left.roundToInt(), it.top.roundToInt(), it.right.roundToInt(), it.bottom.roundToInt(),
            it.checked, it.selected, it.focused, it.editable, it.clickable, it.role, it.row, it.column)
    }.hashCode() * 31 + (snapshot.packageName?.hashCode() ?: 0)
}