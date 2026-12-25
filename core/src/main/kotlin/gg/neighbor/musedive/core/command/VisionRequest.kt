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

/**
 * A delta always needs the exact preceding token; it cannot authorize input.
 * Supports both in-place replacements (`replace`) and shift-resilient block reuse (`copy` + `replace`) so list
 * insertions or small scrolls do not fall back to resending the entire screen.
 */
internal class DeltaHistory(private val clock: Clock) {
    private data class Sample(val id: String, val key: String, val time: Long, val values: IntArray)
    private var pixels: Sample? = null
    private class Tree(val id: String, val key: String, val time: Long, val hashes: LongArray, val raw: List<String>)
    private var tree: Tree? = null

    fun clear() { pixels = null; tree = null }

    /** Seed the delta baseline from an action result that already returned `texts` and `observation_id`. */
    fun record(key: String, id: String, rows: JsonArray) {
        if (key.isEmpty()) return clear()
        val raw = rows.map { it.toString() }
        val hashes = LongArray(raw.size) { fnv1a64(raw[it]) }
        tree = Tree(id, key, clock.nowMs(), hashes, raw)
    }

    fun update(p: Params, key: String, out: MutableMap<String, JsonElement>, grid: IntArray?) {
        val now = clock.nowMs()
        fun valid(s: Sample?, id: String?) = s != null && s.key == key && id == s.id && now - s.time in 0..10000
        val rows = out["texts"] as JsonArray
        val id = (out["observation_id"] as? JsonPrimitive)?.content ?: return clear()
        val raw = rows.map { it.toString() }
        val hashes = LongArray(raw.size) { fnv1a64(raw[it]) }
        val old = tree
        if (old != null && old.key == key && old.id == p.string("since_observation_id") && now - old.time in 0..10000) {
            val inPlaceChanged = rows.indices.filter { i ->
                i >= old.hashes.size || hashes[i] != old.hashes[i] || raw[i] != old.raw[i]
            }
            if (inPlaceChanged.size * 2 <= rows.size) {
                out.remove("texts")
                out["text_delta"] = buildJsonObject {
                    put("base", old.id)
                    put("size", rows.size)
                    put("replace", buildJsonObject { inPlaceChanged.forEach { put(it.toString(), rows[it]) } })
                }
            } else if (rows.size >= 4 && old.raw.size >= 2) {
                buildShiftDelta(old, rows, hashes, raw)?.let { delta ->
                    out.remove("texts")
                    out["text_delta"] = delta
                }
            }
        }
        tree = Tree(id, key, now, hashes, raw)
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

    private fun buildShiftDelta(old: Tree, rows: JsonArray, hashes: LongArray, raw: List<String>): JsonObject? {
        val index = HashMap<Long, MutableList<Int>>(old.hashes.size * 2)
        for (j in old.hashes.indices) {
            index.getOrPut(old.hashes[j]) { mutableListOf() }.add(j)
        }
        val copies = mutableListOf<Triple<Int, Int, Int>>()
        val replaced = mutableListOf<Int>()
        var i = 0
        while (i < rows.size) {
            val candidates = index[hashes[i]]
            var bestOld = -1
            var bestLen = 0
            if (candidates != null) {
                for (start in candidates) {
                    var len = 0
                    while (i + len < rows.size && start + len < old.raw.size &&
                        hashes[i + len] == old.hashes[start + len] && raw[i + len] == old.raw[start + len]) {
                        len++
                    }
                    if (len > bestLen) {
                        bestLen = len
                        bestOld = start
                    }
                }
            }
            if (bestLen >= 2) {
                copies.add(Triple(bestOld, i, bestLen))
                i += bestLen
            } else {
                replaced.add(i)
                i++
            }
        }
        if (copies.isEmpty() || replaced.size * 2 + copies.size > rows.size) return null
        return buildJsonObject {
            put("base", old.id)
            put("size", rows.size)
            put("copy", JsonArray(copies.map { (oldStart, newStart, len) ->
                JsonArray(listOf(JsonPrimitive(oldStart), JsonPrimitive(newStart), JsonPrimitive(len)))
            }))
            put("replace", buildJsonObject { replaced.forEach { put(it.toString(), rows[it]) } })
        }
    }

    private fun fnv1a64(s: String): Long {
        var h = -3750763034362895579L // 0xcbf29ce484222325
        for (i in s.indices) {
            h = (h xor s[i].code.toLong()) * 1099511628211L
        }
        return h
    }
}