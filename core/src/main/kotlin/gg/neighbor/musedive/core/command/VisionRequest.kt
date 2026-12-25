package gg.neighbor.musedive.core.command

import kotlinx.serialization.json.*

/** No bitmap crosses the Android/core boundary. All coordinates refer to the published frame. */
class VisionRequest(val ocr: Boolean, val region: String?, val inspect: Boolean, val encode: Boolean,
    val targets: List<ScreenItem>, val viewport: Point, val scope: String) {
    var width = 0
    var height = 0
    var lines: List<ScreenItem>? = null
    var icons = emptyList<ScreenItem>()
    var grid: IntArray? = null
    var reused = false
    var reduced = false
    var elapsed = 0L
    fun scaled(items: List<ScreenItem>, frame: Screenshot.Frame): List<ScreenItem> {
        if (width <= 0 || height <= 0) return emptyList()
        val sx = frame.width.toDouble() / width
        val sy = frame.height.toDouble() / height
        return items.map { it.copy(left = it.left * sx, right = it.right * sx, top = it.top * sy, bottom = it.bottom * sy) }
    }
}

/** A delta always needs the exact preceding token; it cannot authorize input. */
internal class DeltaHistory(private val clock: Clock) {
    private data class Sample(val id: String, val key: String, val time: Long, val values: IntArray)
    private var pixels: Sample? = null
    private class Tree(val id: String, val key: String, val time: Long, val hashes: List<ByteArray>)
    private var tree: Tree? = null
    fun clear() { pixels = null; tree = null }
    fun update(p: Params, key: String, out: MutableMap<String, JsonElement>, grid: IntArray?) {
        val now = clock.nowMs()
        fun valid(s: Sample?, id: String?) = s != null && s.key == key && id == s.id && now - s.time in 0..10000
        val rows = out["texts"] as JsonArray
        val id = (out["observation_id"] as? JsonPrimitive)?.content ?: return clear()
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val hashes = rows.map { digest.digest(it.toString().toByteArray()) }
        val old = tree
        if (old != null && old.key == key && old.id == p.string("since_observation_id") && now - old.time in 0..10000) {
            val changed = rows.indices.filter { !hashes[it].contentEquals(old.hashes.getOrNull(it)) }
            if (changed.size * 2 <= rows.size) {
                out.remove("texts")
                out["text_delta"] = buildJsonObject {
                    put("base", old.id)
                    put("size", rows.size)
                    put("replace", buildJsonObject { changed.forEach { put(it.toString(), rows[it]) } })
                }
            }
        }
        tree = Tree(id, key, now, hashes)
        val frame = (out["frame_id"] as? JsonPrimitive)?.content ?: return
        if (grid == null || grid.size != 16 * 24) return
        val before = pixels
        if (before != null && valid(before, p.string("compare_frame_id"))) {
            val diff = grid.indices.filter { i ->
                val a = grid[i]
                val b = before.values[i]
                (0..16 step 8).any { kotlin.math.abs(((a shr it) and 255) - ((b shr it) and 255)) >= 12 }
            }
            out["changed_tiles"] = JsonArray(diff.map(::JsonPrimitive))
            out["visual_changed"] = JsonPrimitive(diff.isNotEmpty())
        } else if (p.has("compare_frame_id")) out["comparison_unavailable"] = JsonPrimitive(true)
        pixels = Sample(frame, key, now, grid)
    }
}
