package gg.neighbor.musedive.core.command

import java.util.UUID
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/** All encoding passes must use the same captured bitmap. */
class ShotRequest(val quality: Double, val budget: Int, val vision: VisionRequest? = null,
    val crop: String? = null, val valid: () -> Boolean) {
    var cropDp: ScreenItem? = null
    fun fit(captures: Int = 1, encode: (Int, Double) -> Screenshot): Screenshot {
        val midQuality = minOf(quality, .50)
        val lowQuality = minOf(quality, .35)
        val passes = buildList {
            add(ScreenCommands.CAPTURE_SIDE to quality)
            if (midQuality != quality) add(ScreenCommands.CAPTURE_SIDE to midQuality)
            add(ScreenCommands.FALLBACK_SIDE to lowQuality)
            add(ScreenCommands.COMPACT_SIDE to lowQuality)
        }.distinct()
        for ((index, pass) in passes.withIndex()) {
            if (!valid()) return Screenshot.Unavailable("screen_changed")
            val image = encode(pass.first, pass.second)
            if (image !is Screenshot.Jpeg) return image
            if (image.bytes.size <= budget)
                return Screenshot.Jpeg(image.bytes, image.width, image.height, index + 1, captures)
        }
        return Screenshot.Unavailable("exceeded_256kb_budget")
    }

    companion object {
        const val CAPTURE_SIDE = ScreenCommands.CAPTURE_SIDE
        const val TARGET_SHORT_SIDE = ScreenCommands.TARGET_SHORT_SIDE
        const val SCREEN_QUALITY = ScreenCommands.SCREEN_QUALITY
    }
}

/** Published JPEG coordinates refer to the full upright display as observed at capture time. */
internal class VisualFrame(private val phone: PhoneActions, private val clock: Clock,
    private val gate: CommandGate, private val owner: () -> OwnerPolicy) {
    data class State(val pkg: String, val window: Int, val rotation: Int, val width: Double, val height: Double,
        val tree: Int, val structural: Int, val keyboard: Boolean, val visible: Set<String>, val generation: Long, val event: Long) {
        fun sameStructure(other: State?): Boolean = other != null &&
            pkg == other.pkg && window == other.window && rotation == other.rotation &&
            width == other.width && height == other.height && structural == other.structural &&
            keyboard == other.keyboard && visible == other.visible && generation == other.generation
    }
    private data class Frame(val id: String, val state: State, val at: Long, val width: Int, val height: Int, val crop: ScreenItem?)
    private var current: Frame? = null

    private data class Observation(val id: String, val state: State, val at: Long, val items: List<ScreenItem>, var refs: Map<String, Int> = emptyMap())
    private var observation: Observation? = null

    fun key(s: State?): String =
        s?.let { "${it.pkg}/${it.window}/${it.rotation}/${it.width}/${it.height}/${it.generation}/${it.visible.sorted()}" }.orEmpty()

    fun observe(snap: ScreenSnapshot): String? {
        val state = state(snap) ?: return null
        val id = UUID.randomUUID().toString()
        observation = Observation(id, state, clock.nowMs(), snap.items.map { it.copy(ref = null) })
        return id
    }
    fun attachFocus(snap: ScreenSnapshot, out: MutableMap<String, JsonElement>) {
        val index = snap.items.indexOfFirst { it.editable && it.focused && !it.password }
        if (index < 0 || snap.protectedContent) return
        val item = snap.items[index]
        out["is_hint_only"] = JsonPrimitive(item.hint)
        out["focused"] = JsonPrimitive(true)
        val obs = observation ?: return
        if (out["observation_id"] != JsonPrimitive(obs.id) || !item.enabled || item.scrollable ||
            item.app != null && item.app != snap.packageName) return
        val ref = if ("screen_dsl" in out) obs.refs.entries.firstOrNull { it.value == index }?.key ?: return
            else "@${index + 1}".also { obs.refs = mapOf(it to index) }
        out["focused_ref"] = JsonPrimitive(ref)
    }

    fun hasFreshImage(): Boolean = current?.let { clock.nowMs() - it.at in 0L..10000L && valid(it.state) } == true

    fun bind(refs: Map<String, Int>) { observation?.refs = refs }

    fun resolve(ref: String?, snap: ScreenSnapshot): ScreenItem? {
        val old = observation ?: return null
        val i = old.refs[ref] ?: return null
        // Folded labels may originate in siblings. Reject even timer-normalized drift.
        if (old.items != snap.items.map { it.copy(ref = null) }) return null
        return snap.items[i]
    }

    fun claim(id: String?, snap: ScreenSnapshot): Boolean {
        val old = observation ?: return false
        clear()
        if (id != old.id || clock.nowMs() - old.at !in 0L..10_000L) return false
        val nowState = state(snap) ?: return false
        if (phone.strictFreshness) {
            return nowState == old.state && snap.items.map { it.copy(ref = null) } == old.items
        }
        return old.state.sameStructure(nowState) && sameStructuralItems(old.items, snap.items)
    }
    fun clear() { current = null; observation = null }
    fun stillCurrent(snap: ScreenSnapshot?): Boolean {
        val cur = current ?: return false
        val nowState = snap?.let(::state) ?: return false
        return if (phone.strictFreshness) cur.state == nowState else cur.state.sameStructure(nowState)
    }
    fun stillValid(): Boolean = current?.state?.let(::valid) == true
    /** Cached pre-action signature requires zero intervening events so `screen_changed` stays exact. */
    fun cachedSignature(): State? =
        observation?.state?.takeIf { valid(it, strict = true) }
            ?: current?.state?.takeIf { valid(it, strict = true) }

    fun state(s: ScreenSnapshot): State? {
        val pkg = s.packageName ?: return null
        if (s.incomplete || s.protectedContent || ScreenItems.protected(s.items) || s.width <= 0 || s.height <= 0) return null
        val state = State(pkg, phone.windowId(), phone.rotation(), s.width, s.height, TreeSignature.of(s),
            TreeSignature.structural(s), s.keyboardVisible, s.visiblePackages.toSet(), gate.generation, phone.lastEventMs())
        return state.takeIf { valid(it) }
    }

    fun valid(s: State, strict: Boolean = phone.strictFreshness): Boolean {
        val policy = owner()
        return !policy.paused && phone.readiness().accessibility && s.generation == gate.generation &&
            s.pkg !in policy.blockedPackages && s.pkg == phone.activePackage() &&
            s.window >= 0 && s.window == phone.windowId() && s.rotation in 0..3 && s.rotation == phone.rotation() &&
            (!strict || s.event == phone.lastEventMs()) && !policy.blocksAny(s.visible) && phone.visiblePackages() == s.visible
    }

    fun publish(s: State, at: Long, shot: Screenshot.Frame, out: MutableMap<String, JsonElement>, crop: ScreenItem? = null) {
        val frame = Frame(UUID.randomUUID().toString(), s, at, shot.width, shot.height, crop)
        if (crop != null) out["crop_dp"] = ScreenItems.entry(crop)
        current = frame
        out["frame_id"] = JsonPrimitive(frame.id)
        out["image_width"] = JsonPrimitive(frame.width)
        out["image_height"] = JsonPrimitive(frame.height)
        out["rotation_quarters"] = JsonPrimitive(s.rotation)
    }

    fun consume(p: Params, snap: ScreenSnapshot): Point? {
        val f = current ?: return null
        if (f.id != p.string("frame_id")) return null
        clear()
        val nowState = state(snap) ?: return null
        val stateOk = if (phone.strictFreshness) nowState == f.state else f.state.sameStructure(nowState)
        if (clock.nowMs() - f.at !in 0L..10_000L || !stateOk) return null
        val x = p.number("image_x") ?: return null
        val y = p.number("image_y") ?: return null
        if (!x.isFinite() || !y.isFinite() || x < 0 || y < 0 || x >= f.width || y >= f.height) return null
        f.crop?.let { return Point(it.left + x * it.width / f.width, it.top + y * it.height / f.height) }
        return Point(x * snap.width / f.width, y * snap.height / f.height)
    }

    private fun sameStructuralItems(old: List<ScreenItem>, current: List<ScreenItem>): Boolean {
        if (old.size != current.size) return false
        for (i in old.indices) {
            val a = old[i]
            val b = current[i]
            if (a.left != b.left || a.top != b.top || a.right != b.right || a.bottom != b.bottom ||
                a.row != b.row || a.column != b.column || a.windowId != b.windowId || a.app != b.app ||
                a.role != b.role || a.resourceId != b.resourceId || a.within != b.within || a.listKey != b.listKey ||
                a.clickable != b.clickable || a.editable != b.editable || a.enabled != b.enabled ||
                a.password != b.password || TreeSignature.foldDynamic(a.text) != TreeSignature.foldDynamic(b.text)) {
                return false
            }
        }
        return true
    }
}
