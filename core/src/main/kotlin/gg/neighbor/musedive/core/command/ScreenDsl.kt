package gg.neighbor.musedive.core.command

import kotlinx.serialization.json.*
import kotlin.math.roundToInt

internal object ScreenDsl {
    private fun quote(s: String) = JsonPrimitive(s.take(ScreenItems.MAX_CHARS)).toString()
        .replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")

    fun attach(s: ScreenSnapshot, out: MutableMap<String, JsonElement>, prefer: String?): Map<String, Int> {
        // Carry source indices through folding, never use merged bounds for an action.
        val rows = ScreenItems.collapseRows(s.items.mapIndexed { i, item -> item.copy(ref = i) })
        val containers = rows.mapNotNull { it.within }.groupingBy { it }.eachCount()
            .filter { it.value > 1 && it.key.length > 12 }.keys.withIndex().associate { it.value to it.index }
        val refs = mutableMapOf<String, Int>()
        val lines = sortedMapOf<Int, String>()
        var budget = 160 * 1024
        for (i in rows.indices.sortedBy {
            val v = rows[it]
            when {
                v.focused || v.editable -> 0
                !prefer.isNullOrBlank() && v.text.contains(prefer, true) -> 1
                v.clickable -> 2
                else -> 3
            }
        }.take(ScreenItems.MAX_ITEMS)) {
            val v = rows[i]
            val index = v.ref as Int
            val raw = s.items[index]
            val ref = if ("observation_id" in out && raw.enabled && !raw.password && !raw.scrollable &&
                (raw.app == null || raw.app == s.packageName)) "@${i + 1}" else "-"
            val role = when {
                raw.editable -> "inp"
                raw.role == "Switch" -> "sw"
                raw.role == "CheckBox" -> "chk"
                raw.scrollable -> "list"
                raw.clickable -> "btn"
                else -> "txt"
            }
            val label = if (raw.password) ScreenItems.PASSWORD_TEXT else v.text.ifBlank {
                raw.description.orEmpty().ifBlank { raw.resourceId?.substringAfter(":id/").orEmpty() }
            }
            val flags = buildList {
                if (raw.checked) add("on")
                if (raw.selected) add("sel")
                if (raw.focused) add("focus")
                if (raw.hint) add("hint")
                if (!raw.enabled) add("disabled")
                if (raw.clickable && role !in listOf("btn","inp")) add("clk")
                raw.row?.let { add("r$it") }
                raw.within?.takeUnless { it == "android:id/content" }?.let {
                    add("in=" + (containers[it]?.let { n -> "#$n" } ?: quote(it.substringAfter(":id/"))))
                }
            }
            val line = buildString {
                append("$ref $role ${quote(label)}")
                if (flags.isNotEmpty()) append(flags.joinToString(",", " [", "]"))
                append(" (${raw.centerX.roundToInt()},${raw.centerY.roundToInt()})")
            }
            val cost = JsonPrimitive(line).toString().toByteArray().size + 2
            if (cost > budget) continue
            budget -= cost
            lines[i] = line
            if (ref != "-") refs[ref] = index
        }
        if (containers.isNotEmpty()) out["containers"] = buildJsonObject {
            for ((id, n) in containers) put("#$n", id.substringAfter(":id/").take(80))
        }
        out["screen_dsl"] = JsonPrimitive(lines.values.joinToString("\n"))
        out["retained"] = JsonPrimitive(lines.size)
        out["truncated"] = JsonPrimitive(s.incomplete || lines.size < rows.size)
        return refs
    }
}
