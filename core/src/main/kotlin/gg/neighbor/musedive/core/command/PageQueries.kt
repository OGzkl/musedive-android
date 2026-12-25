package gg.neighbor.musedive.core.command

import gg.neighbor.musedive.core.link.LinkResult
import kotlinx.serialization.json.*

internal class PageQueries(private val phone: PhoneActions, private val clock: Clock,
    private val owner: () -> OwnerPolicy) {
    private fun blocked(): Boolean {
        val policy = owner()
        return policy.paused || !phone.readiness().accessibility || policy.blocksAny(phone.visiblePackages())
    }
    private fun invalid(s: ScreenSnapshot) = s.incomplete || s.protectedContent || ScreenItems.protected(s.items) ||
        owner().blocksAny(s.visiblePackages) || blocked()

    suspend fun waitFor(p: Params, sample: (suspend (ScreenSnapshot) -> IntArray?)? = null): JsonObject {
        val keys = listOf("package", "text_gone", "resource_id", "label")
        if (!TargetFilter.valid(p) || (!TargetFilter.used(p) && keys.none(p::has)) ||
            keys.any { p.has(it) && p.string(it).isNullOrBlank() }) return LinkResult.error("invalid wait conditions")
        val ms = if (!p.has("timeout_ms")) 5000 else p.int("timeout_ms")?.takeIf {
            it in 100..10000 && it.toDouble() == p.number("timeout_ms")
        } ?: return LinkResult.error("invalid timeout")
        val until = clock.nowMs() + ms
        val start = phone.activePackage()
        val pkg = p.string("package") ?: start ?: return LinkResult.error("no foreground package")
        var window = if (start == pkg) phone.windowId() else -1
        var previous = false
        var pixels: IntArray? = null
        var prior: IntArray? = null
        var previousTree: Int? = null
        val gone = p.string("text_gone")
        val label = p.label()
        val id = p.string("resource_id")?.let { if (it.startsWith("id/")) "$pkg:$it" else it }
        while (clock.nowMs() <= until) {
            if (blocked()) return LinkResult.error("wait blocked")
            val event = phone.lastEventMs()
            val current = phone.windowId()
            val screen = phone.snapshot()
            if (screen != null && invalid(screen)) return LinkResult.error("protected or incomplete page")
            if (window >= 0 && (phone.activePackage() != pkg || current != window || phone.windowId() != window))
                return LinkResult.error("page changed while waiting")
            val ready = screen != null && screen.packageName == pkg && phone.activePackage() == pkg &&
                current >= 0 && phone.windowId() == current
            if (ready) window = current
            val items = screen?.items.orEmpty().filter { (it.app == null || it.app == pkg) &&
                (it.windowId == null || it.windowId == current) }
            val hit = ready && items.isNotEmpty() &&
                (gone == null || ScreenText.exactMatches(items, listOf(gone)).isEmpty()) &&
                items.any { (label == null || ScreenText.fold(it.text) == ScreenText.fold(label)) &&
                    (id == null || it.resourceId == id) && TargetFilter.matches(it, p, screen!!.height) }
            val visual = p.flag("visual_stable") == true
            var stable = !visual
            if (visual && hit) {
                val next = sample?.invoke(checkNotNull(screen)) ?: return LinkResult.error("visual check unavailable")
                val tree = TreeSignature.of(screen)
                stable = previousTree == tree && visuallyQuiet(prior, pixels, next)
                prior = pixels.takeIf { previousTree == tree }
                pixels = next
                previousTree = tree
            } else {
                prior = null
                pixels = null
                previousTree = null
            }
            if (previous && hit && stable && clock.nowMs() <= until && !blocked() &&
                phone.activePackage() == pkg && phone.windowId() == current)
                return LinkResult.ok(buildJsonObject { put("outcome", "verified"); put("package", pkg) })
            previous = hit
            val left = until - clock.nowMs()
            if (left <= 0) break
            if (hit && visual) clock.sleep(minOf(345L, left)) else phone.awaitChange(clock, event, minOf(100L, left))
        }
        return LinkResult.error("condition timeout")
    }

    suspend fun readList(p: Params): JsonObject {
        val max = if (!p.has("max_scrolls")) 2 else p.int("max_scrolls")?.takeIf {
            it in 0..3 && it.toDouble() == p.number("max_scrolls")
        } ?: return LinkResult.error("invalid scroll limit")
        val stop = p.string("stop_text")
        if (p.has("stop_text") && stop.isNullOrBlank()) return LinkResult.error("invalid stop text")
        val pkg = "com.android.settings"
        val window = phone.windowId()
        val touch = phone.touchEpoch()
        val rotation = phone.rotation()
        fun changed() = blocked() || window < 0 || phone.activePackage() != pkg || phone.windowId() != window ||
            phone.touchEpoch() != touch || phone.rotation() != rotation
        val until = clock.nowMs() + 8000
        val rows = mutableListOf<String>()
        var path: String? = null
        var previous = emptyList<String>()
        var count = 0
        var bytes = 0
        fun result(reason: String) = if (changed()) LinkResult.error("list interrupted") else LinkResult.ok(buildJsonObject {
            put("rows", JsonArray(rows.map(::JsonPrimitive)))
            put("scrolls", count)
            put("stopped_by", reason)
            put("partial", reason != "target_found")
        })
        while (true) {
            if (changed()) return LinkResult.error("settings list interrupted")
            val event = phone.lastEventMs()
            val screen = phone.snapshot() ?: return LinkResult.error("no list screen")
            if (invalid(screen) || changed() || screen.packageName != pkg || screen.keyboardVisible)
                return LinkResult.error("list unavailable")
            if (clock.nowMs() >= until) return result("timeout")
            val items = screen.items.filter { it.windowId == window && it.app == pkg &&
                it.listKey != null && !it.editable && it.text.isNotBlank() }
            val current = items.mapNotNull { it.listKey }.distinct().singleOrNull()
                ?: return LinkResult.error("need a single visible settings list")
            if (path != null && current != path) return LinkResult.error("list changed")
            path = current
            val page = items.groupBy { (it.row?.let { n -> "row$n" } ?: "y${(it.centerY / 8).toInt()}") to it.column }
                .values.map { line -> line.joinToString(" · ") { it.text }.take(400) }
            if (page == previous) return result("no_progress")
            val offset = if (previous.isEmpty()) 0 else overlap(previous, page) ?: return result("uncertain_overlap")
            if (offset == page.size) return result("no_progress")
            for (row in page.drop(offset)) {
                bytes += JsonPrimitive(row).toString().toByteArray().size + 1
                if (bytes > 48000 || rows.size >= 160) return result("budget")
                rows.add(row)
            }
            if (changed()) return LinkResult.error("list interrupted")
            if (stop != null && items.any { it.text == stop }) return result("target_found")
            if (count >= max) return result("scroll_limit")
            if (phone.lastEventMs() != event) return result("unstable")
            val at = clock.nowMs()
            if (!phone.scrollList(window, current, touch)) return LinkResult.error("scroll not confirmed")
            count++
            previous = page
            if (!Settle.waitForQuiet(phone, clock, at) || changed()) return LinkResult.error("scroll interrupted")
        }
    }

    companion object {
        // Ignore a small recurring animation, but never hide motion spreading across the page.
        fun visuallyQuiet(first: IntArray?, last: IntArray?, current: IntArray): Boolean {
            if (last == null || last.size != current.size || current.isEmpty()) return false
            val changed = current.indices.filter { current[it] != last[it] }
            if (changed.size * 100 < current.size * 2) return true
            if (first == null || first.size != current.size || changed.size * 10 > current.size) return false
            return changed.all { first[it] != last[it] && first[it] == current[it] }
        }

        /** Prefer a unique contiguous suffix. One sticky leading header may precede a two-row match. */
        fun overlap(old: List<String>, next: List<String>): Int? {
            for (skip in 0..minOf(3, next.size)) {
                if (skip > 1 && old.take(skip) != next.take(skip)) continue
                val matches = ((if (skip == 0) 1 else 2)..minOf(old.size - if (skip > 1) skip else 0, next.size - skip)).filter { n ->
                    old.takeLast(n) == next.subList(skip, skip + n)
                }
                if (matches.size > 1) return null
                val n = matches.singleOrNull() ?: continue
                if (n == 1 && (old.count { it == old.last() } != 1 || next.count { it == old.last() } != 1)) return null
                return n + skip
            }
            return null
        }
    }
}
