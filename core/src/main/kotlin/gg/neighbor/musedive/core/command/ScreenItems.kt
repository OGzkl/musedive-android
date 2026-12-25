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

    fun toJson(items: List<ScreenItem>, detailed: Boolean = false, height: Double = Double.MAX_VALUE,
        prefer: String? = null): JsonArray {
        val ranked = items.indices.sortedBy { i ->
            val item = items[i]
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
            val obj = describe(items[i], detailed)
            val cost = obj.toString().toByteArray().size + 1
            if (cost <= budget) {
                output[i] = obj
                budget -= cost
            }
        }
        return JsonArray(output.values.toList())
    }

    private fun describe(item: ScreenItem, detailed: Boolean): JsonObject =
        if (!detailed || item.password) entry(item) else buildJsonObject {
            entry(item).forEach { (key, value) -> put(key, value) }
            item.role?.let { put("role", JsonPrimitive(it)) }
            item.row?.let { put("row", JsonPrimitive(it)) }
            item.column?.let { put("column", JsonPrimitive(it)) }
            put("enabled", JsonPrimitive(item.enabled))
            put("clickable", JsonPrimitive(item.clickable))
            if (item.scrollable) put("scrollable", JsonPrimitive(true))
            item.within?.let { put("within", JsonPrimitive(it)) }
            item.description?.let { put("description", JsonPrimitive(it)) }
            item.placeholder?.let { put("placeholder", JsonPrimitive(it)) }
        }

    fun entry(item: ScreenItem): JsonObject = buildJsonObject {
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
        else item.resourceId?.let { put("resource_id", JsonPrimitive(it)) }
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
    fun of(snapshot: ScreenSnapshot): Int = snapshot.items.map {
        listOf(it.text, it.left.roundToInt(), it.top.roundToInt(), it.right.roundToInt(), it.bottom.roundToInt(),
            it.checked, it.selected, it.focused)
    }.hashCode() * 31 + (snapshot.packageName?.hashCode() ?: 0)
}
