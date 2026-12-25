package gg.neighbor.musedive.core.command

import kotlinx.serialization.json.*

internal object TargetFilter {
    private val strings = listOf("role", "within", "description", "placeholder", "region")
    private val flags = listOf("editable", "clickable", "focused")
    fun used(p: Params) = (strings + flags + "row").any(p::has)
    fun valid(p: Params) = strings.all { !p.has(it) || !p.string(it).isNullOrBlank() } &&
        flags.all { !p.has(it) || p.flag(it) != null } &&
        (!p.has("row") || p.int("row")?.let { it >= 0 && it.toDouble() == p.number("row") } == true) &&
        (!p.has("region") || p.string("region") in listOf("top", "middle", "bottom"))

    private fun region(item: ScreenItem, height: Double) = when {
        item.centerY < height / 3 -> "top"
        item.centerY < height * 2 / 3 -> "middle"
        else -> "bottom"
    }
    fun matches(item: ScreenItem, p: Params, height: Double) =
        (!p.has("role") || item.role == p.string("role")) &&
        (!p.has("within") || item.within == p.string("within")) &&
        (!p.has("description") || item.description == p.string("description")) &&
        (!p.has("placeholder") || item.placeholder == p.string("placeholder")) &&
        (!p.has("row") || item.row == p.int("row")) &&
        (!p.has("region") || region(item, height) == p.string("region")) &&
        (!p.has("editable") || item.editable == p.flag("editable")) &&
        (!p.has("focused") || item.focused == p.flag("focused")) &&
        (!p.has("clickable") || item.clickable == p.flag("clickable"))

    fun ambiguous(found: List<ScreenItem>, snap: ScreenSnapshot, frames: VisualFrame): JsonObject {
        val info = buildJsonObject {
            put("count", found.size)
            frames.observe(snap)?.let { put("observation_id", it) }
            put("candidates", buildJsonArray {
                found.take(8).forEachIndexed { index, item ->
                    add(buildJsonObject {
                        put("index", index)
                        put("region", region(item, snap.height))
                        item.row?.let { put("row", it) }
                        item.role?.let { put("role", it) }
                        item.within?.let { put("within", it) }
                        item.resourceId?.let { put("resource_id", it) }
                    })
                }
            })
        }
        return ActionResults.fail("ambiguous label: ${found.size} candidates", info)
    }
}
