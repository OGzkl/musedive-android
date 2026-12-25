// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

import gg.neighbor.musedive.core.command.ActionResults.Companion.fail
import gg.neighbor.musedive.core.link.LinkResult
import java.util.Base64
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** `phone.screen`, `camera.capture` and `device.health`. */
internal class ScreenCommands(
    private val phone: PhoneActions,
    private val results: ActionResults,
    private val owner: () -> OwnerPolicy,
    private val museConnected: () -> Boolean,
    private val frames: VisualFrame,
    private val clock: Clock,
    /** Stores a JPEG in the owner's Muse VM; returns its path there, or null. */
    private val upload: suspend (ByteArray) -> String?,
) {
    private val history = DeltaHistory(clock)
    suspend fun sample(snap: ScreenSnapshot): IntArray? {
        val state = frames.state(snap) ?: return null
        val v = VisionRequest(false, null, true, false, emptyList(), Point(snap.width, snap.height), "wait")
        val result = phone.screenshot(ShotRequest(SCREEN_QUALITY, 0, v) { frames.valid(state) })
        if (result !is Screenshot.Local || !frames.valid(state)) return null
        return v.grid?.map { it and 0xf0f0f0 }?.toIntArray()
    }
    suspend fun screen(p: Params): JsonObject {
        val snap = results.readable() ?: return fail("could not read the screen")
        val initial = frames.state(snap)
        if (initial == null) history.clear()
        val key = initial?.let { "${it.pkg}/${it.window}/${it.rotation}/${it.width}/${it.height}/${it.generation}/${it.visible.sorted()}" }.orEmpty()
        val texts = ScreenItems.toJson(snap.items, p.flag("detailed") == true, snap.height, p.string("prefer")?.take(100))
        val payload = linkedMapOf<String, JsonElement>(
            "width" to JsonPrimitive(snap.width.roundToInt()),
            "height" to JsonPrimitive(snap.height.roundToInt()),
            "texts" to texts,
            "truncated" to JsonPrimitive(snap.incomplete || texts.size < snap.items.size),
            "tree_complete" to JsonPrimitive(!snap.incomplete),
            "retained" to JsonPrimitive(texts.size),
        )
        if (snap.keyboardVisible) payload["keyboard_visible"] = JsonPrimitive(true)
        if (snap.protectedContent) payload["protected_content"] = JsonPrimitive(true)
        val speed = phone.speed
        frames.observe(snap)?.let { payload["observation_id"] = JsonPrimitive(it) }
        val ocr = p.flag("ocr") == true
        if (p.has("ocr_region") && (!ocr || p.string("ocr_region") == null)) return fail("invalid OCR region")
        val inspect = p.flag("vision") == true || p.has("compare_frame_id")
        val adaptive = ocr || inspect || p.has("since_observation_id") || p.flag("detailed") == true
        val toVm = p.flag("upload") ?: (!adaptive && speed == ActionSpeed.STABLE)
        val inline = p.flag("include_image") ?: (!adaptive && (speed == ActionSpeed.STABLE ||
            (speed == ActionSpeed.BALANCED && snap.items.isEmpty() && !toVm)))
        val vision = if (inspect || ocr) VisionRequest(ocr, p.string("ocr_region"), inspect, inline || toVm,
            snap.items.filter { it.app == snap.packageName && it.windowId == initial?.window && it.enabled &&
                it.clickable && it.text.isBlank() && !it.editable && !it.password }.take(16),
            Point(snap.width, snap.height), key) else null
        if (inline || toVm || vision != null) {
            val overhead = JsonObject(payload).toString().toByteArray().size + 2048
            val budget = if (inline) minOf(INLINE_JPEG_BUDGET, ((256 * 1024 - overhead) / 4 * 3).coerceAtLeast(0))
                else Int.MAX_VALUE
            when (val shot = shot(snap, SCREEN_QUALITY, budget, payload, vision)) {
                is Screenshot.Frame -> {
                    if (vision != null) {
                        payload["vision_ms"] = JsonPrimitive(vision.elapsed)
                        payload["vision_reduced"] = JsonPrimitive(vision.reduced)
                        if (inspect) payload["icon_candidates"] = ScreenItems.toJson(vision.scaled(vision.icons, shot))
                    }
                    if (ocr) {
                        val lines = vision?.lines?.let { vision.scaled(it, shot) }
                        payload["ocr_reused"] = JsonPrimitive(vision?.reused == true)
                        if (lines != null && ScreenItems.protected(lines)) {
                            frames.clear()
                            history.clear()
                            return fail("protected content")
                        }
                        if (lines == null) payload["ocr_unavailable"] = JsonPrimitive(true)
                        else payload["ocr_pixels"] = ScreenItems.toJson(lines.take(40))
                    }
                    if (inline && shot is Screenshot.Jpeg) {
                        payload["format"] = JsonPrimitive("jpeg-base64")
                        payload["data_base64"] = JsonPrimitive(Base64.getEncoder().encodeToString(shot.bytes))
                    }
                    if (toVm && shot is Screenshot.Jpeg) {
                        val path = upload(shot.bytes)
                        if (!frames.stillCurrent(results.readable())) {
                            frames.clear()
                            return fail("screen changed during upload")
                        }
                        path?.let { payload["vm_image_path"] = JsonPrimitive(it) }
                    }
                }
                is Screenshot.Unavailable -> {
                    if (shot.reason == "screen_changed") return fail("screen changed during capture")
                    val key = if (shot.reason == "exceeded_256kb_budget") "image_omitted" else "image_unavailable"
                    payload[key] = JsonPrimitive(shot.reason)
                }
            }
        }
        if (initial != null && frames.valid(initial)) history.update(p, key, payload, vision?.grid)
        else history.clear()
        return LinkResult.ok(JsonObject(payload))
    }

    suspend fun capture(p: Params): JsonObject {
        val quality = p.number("quality")?.takeIf { it.isFinite() }?.coerceIn(0.3, 0.85) ?: 0.65
        val snap = results.readable() ?: return fail("could not read screen")
        val meta = mutableMapOf<String, JsonElement>()
        return when (val shot = shot(snap, quality, INLINE_JPEG_BUDGET, meta)) {
            is Screenshot.Local -> fail("capture requires an encoded frame")
            is Screenshot.Jpeg -> LinkResult.ok(JsonObject(meta + mapOf(
                "format" to JsonPrimitive("jpeg-base64"),
                "data_base64" to JsonPrimitive(Base64.getEncoder().encodeToString(shot.bytes)),
                "width" to JsonPrimitive(shot.width),
                "height" to JsonPrimitive(shot.height),
            )))
            is Screenshot.Unavailable -> fail("camera.capture unavailable: ${shot.reason}")
        }
    }

    fun health(): JsonObject {
        val r = phone.readiness()
        val size = phone.displaySizeDp()
        val paused = owner().paused
        return LinkResult.ok(JsonObject(mapOf(
            "ready" to JsonPrimitive(r.accessibility && !paused),
            "platform" to JsonPrimitive("android"),
            "sdk_int" to JsonPrimitive(r.sdkInt),
            "accessibility_enabled" to JsonPrimitive(r.accessibility),
            "screen_sharing" to JsonPrimitive(r.accessibility),
            "screenshot_supported" to JsonPrimitive(r.screenshotSupported),
            "ime_access" to JsonPrimitive(r.imeAccess),
            "muse_connected" to JsonPrimitive(museConnected()),
            "paused" to JsonPrimitive(paused),
            "screen_width" to JsonPrimitive(size.x.roundToInt()),
            "screen_height" to JsonPrimitive(size.y.roundToInt()),
        )))
    }

    private suspend fun shot(snap: ScreenSnapshot, quality: Double, budget: Int,
        meta: MutableMap<String, JsonElement>, vision: VisionRequest? = null): Screenshot {
        val initial = frames.state(snap) ?: return Screenshot.Unavailable("protected_or_changed")
        val at = clock.nowMs()
        val shot = phone.screenshot(ShotRequest(quality, budget, vision) { frames.valid(initial) })
        if (!frames.valid(initial)) return Screenshot.Unavailable("screen_changed")
        if (shot is Screenshot.Frame) {
            val fresh = results.readable() ?: return Screenshot.Unavailable("screen_changed")
            if (frames.state(fresh) != initial) return Screenshot.Unavailable("screen_changed")
            frames.publish(initial, at, shot, meta)
        }
        return shot
    }

    companion object {
        /** Longest side and quality of `phone.screen`'s JPEG (the iPhone's 768 px at 0.62: about 60–120 KB). */
        const val SCREEN_SIDE = 768
        const val SCREEN_QUALITY = 0.62
        /** `camera.capture`'s longest side, as the iPhone's. */
        const val CAPTURE_SIDE = 768
        /**
         * Largest JPEG sent inline: base64 makes it about 253 KB, which leaves room for the JSON around it inside
         * the 256 KiB `link.result` budget (LinkResult.fitted).
         */
        const val INLINE_JPEG_BUDGET = 190_000
    }
}
