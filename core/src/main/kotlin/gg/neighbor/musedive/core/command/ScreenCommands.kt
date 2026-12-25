// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

import gg.neighbor.musedive.core.command.ActionResults.Companion.fail
import gg.neighbor.musedive.core.link.LinkResult
import java.util.Base64
import kotlin.math.roundToInt
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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
    private val history: DeltaHistory = DeltaHistory(clock),
    private val trace: CommandTrace? = null,
    /** Stores a JPEG in the owner's Muse VM; returns its path there, or null. */
    private val upload: suspend (ByteArray) -> String?,
) {
    suspend fun sample(snap: ScreenSnapshot): IntArray? {
        val state = frames.state(snap) ?: return null
        val v = VisionRequest(false, null, true, false, emptyList(), Point(snap.width, snap.height), "wait")
        val result = phone.screenshot(ShotRequest(SCREEN_QUALITY, 0, v) { frames.valid(state) })
        if (result !is Screenshot.Local || !frames.valid(state)) return null
        return v.grid?.map { it and 0xf0f0f0 }?.toIntArray()
    }
    suspend fun screen(p: Params): JsonObject {
        val first = results.readable()
        val snap = first ?: run {
            // One bounded, read-only recovery during window replacement. Never replay an input.
            val event = phone.lastEventMs()
            phone.awaitChange(clock, event, 90)
            val policy = owner()
            if (policy.paused || !phone.readiness().accessibility || policy.blocksAny(phone.visiblePackages()))
                return fail(ActionCommands.BLOCKED)
            results.readable() ?: return fail("could not read the screen")
        }
        val initial = frames.state(snap)
        if (initial == null) history.clear()
        val key = frames.key(initial)
        val detailed = p.flag("detailed") == true
        val dsl = p.string("format") == "dsl"
        if (p.has("format") && !dsl && p.string("format") != "json") return fail("invalid format")
        if (dsl && (detailed || p.has("since_observation_id"))) return fail("use json for detailed or delta")
        val compact = dsl || p.flag("compact") == true
        val layout = p.string("layout")
        if (p.has("layout") && layout !in setOf("cards", "chat")) return fail("invalid layout")
        fun serializeTree() = ScreenItems.toJson(snap.items, detailed, snap.height, p.string("prefer")?.take(100), compact, snap.packageName)
        val payload = linkedMapOf<String, JsonElement>(
            "width" to JsonPrimitive(snap.width.roundToInt()),
            "height" to JsonPrimitive(snap.height.roundToInt()),
            "tree_complete" to JsonPrimitive(!snap.incomplete),
        )
        if (first == null) payload["recovered"] = JsonPrimitive(true)
        fun attachTree() {
            if ("texts" in payload || "screen_dsl" in payload) return
            if (dsl) {
                frames.bind(ScreenDsl.attach(snap, payload, p.string("prefer")?.take(100)))
                return
            }
            val texts = serializeTree()
            payload["texts"] = texts
            payload["truncated"] = JsonPrimitive(snap.incomplete || (!compact && texts.size < snap.items.size))
            payload["retained"] = JsonPrimitive(texts.size)
        }
        if (layout != null && initial != null) payload["layout"] = VisualEvidence.layout(snap, layout)
        if (compact) {
            payload["compact"] = JsonPrimitive(true)
            snap.packageName?.let { payload["package"] = JsonPrimitive(it) }
        }
        if (snap.keyboardVisible) payload["keyboard_visible"] = JsonPrimitive(true)
        if (snap.protectedContent) payload["protected_content"] = JsonPrimitive(true)
        val speed = phone.speed
        frames.observe(snap)?.let { payload["observation_id"] = JsonPrimitive(it) }
        val autoVisual = initial != null && speed == ActionSpeed.BALANCED && layout == null &&
            !compact && !detailed && listOf("ocr", "vision", "compare_frame_id", "include_image", "upload",
                "since_observation_id", "ocr_region").none(p::has)
        val autoOcr = autoVisual && (snap.visualFallbackSuggested || snap.items.isEmpty())
        val autoIcons = autoVisual && snap.items.any { it.clickable && it.text.isBlank() &&
            it.description.isNullOrBlank() && !it.password && !it.editable }
        val ocr = p.flag("ocr") == true || autoOcr
        if (p.has("ocr_region") && (!ocr || p.string("ocr_region") == null)) return fail("invalid OCR region")
        val inspect = p.flag("vision") == true || p.has("compare_frame_id") || autoIcons
        val adaptive = layout != null || p.flag("ocr") == true || p.flag("vision") == true || p.has("compare_frame_id") || p.has("since_observation_id") || detailed || compact
        val toVm = p.flag("upload") ?: (!adaptive && speed == ActionSpeed.STABLE)
        val needsVisual = snap.items.isEmpty() || snap.visualFallbackSuggested
        val inline = p.flag("include_image") ?: (!adaptive && (speed == ActionSpeed.STABLE ||
            (speed == ActionSpeed.BALANCED && needsVisual && !toVm)))
        val vision = if (inspect || ocr) VisionRequest(ocr, if (autoOcr) snap.visualRegion else p.string("ocr_region"), inspect, inline || toVm,
            snap.items.filter { it.app == snap.packageName && it.windowId == initial?.window && it.enabled &&
                it.clickable && it.text.isBlank() && !it.editable && !it.password }.take(16),
            Point(snap.width, snap.height), key) else null
        if (inline || toVm || vision != null) {
            if (inline) attachTree()
            val overhead = if (inline) JsonObject(payload).toString().toByteArray().size + 2048 else 0
            val budget = if (inline) minOf(INLINE_JPEG_BUDGET, ((256 * 1024 - overhead) / 4 * 3).coerceAtLeast(0))
                else Int.MAX_VALUE
            when (val shot = shot(snap, SCREEN_QUALITY, budget, payload, vision)) {
                is Screenshot.Frame -> {
                    if (ocr) {
                        val lines = vision?.lines?.let { vision.scaled(it, shot) }
                        payload["ocr_reused"] = JsonPrimitive(vision?.reused == true)
                        if (lines != null && ScreenSafety.risky(lines)) {
                            frames.clear()
                            history.clear()
                            throw HumanRequired()
                        }
                        if (lines == null) payload["ocr_unavailable"] = JsonPrimitive(true)
                        else payload["ocr_pixels"] = ScreenItems.toJson(lines.take(40))
                    }
                    if (!frames.stillValid()) return fail("screen changed during capture")
                    val uploadResult = coroutineScope {
                        val uploadJob = if (toVm && shot is Screenshot.Jpeg) async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { upload(shot.bytes) } else null
                        attachTree()
                        if (vision != null) {
                            val evidence = VisualEvidence.match(snap, vision)
                            if (evidence.isNotEmpty()) payload["visual_evidence"] = evidence
                            payload["vision_ms"] = JsonPrimitive(vision.elapsed)
                            payload["vision_reduced"] = JsonPrimitive(vision.reduced)
                            if (inspect) payload["icon_candidates"] = ScreenItems.toJson(vision.scaled(vision.icons, shot))
                        }
                        if (inline && shot is Screenshot.Jpeg) {
                            payload["format"] = JsonPrimitive("jpeg-base64")
                            payload["data_base64"] = JsonPrimitive(Base64.getEncoder().encodeToString(shot.bytes))
                        }
                        uploadJob?.await()
                    }
                    if (toVm && shot is Screenshot.Jpeg) {
                        if (!frames.stillValid()) {
                            frames.clear()
                            return fail("screen changed during upload")
                        }
                        uploadResult?.let { payload["vm_image_path"] = JsonPrimitive(it) }
                    }
                }
                is Screenshot.Unavailable -> {
                    if (shot.reason == "protected_content") throw HumanRequired()
                    if (shot.reason == "screen_changed") return fail("screen changed during capture")
                    val key = if (shot.reason == "exceeded_256kb_budget") "image_omitted" else "image_unavailable"
                    payload[key] = JsonPrimitive(shot.reason)
                }
            }
        }
        attachTree()
        frames.attachFocus(snap, payload)
        results.attachToasts(snap, payload)
        if (!dsl && initial != null && frames.valid(initial)) history.update(p, key, payload, vision?.grid)
        else history.clear()
        return LinkResult.ok(JsonObject(payload))
    }

    suspend fun capture(p: Params): JsonObject {
        val quality = p.number("quality")?.takeIf { it.isFinite() }?.coerceIn(0.3, 0.85) ?: SCREEN_QUALITY
        val snap = results.readable() ?: return fail("could not read screen")
        val crop = p.string("region")
        if (p.has("region") && (crop == null || OcrRegion.parse(crop, 10000, 10000) == null))
            return fail("invalid capture region")
        val meta = mutableMapOf<String, JsonElement>()
        return when (val shot = shot(snap, quality, INLINE_JPEG_BUDGET, meta, crop = crop)) {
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
            "shizuku_active" to JsonPrimitive(r.shizukuActive),
            "muse_connected" to JsonPrimitive(museConnected()),
            "paused" to JsonPrimitive(paused),
            "screen_width" to JsonPrimitive(size.x.roundToInt()),
            "screen_height" to JsonPrimitive(size.y.roundToInt()),
            "metrics" to JsonObject(buildMap {
                trace?.summary()?.let { m ->
                    put("samples", JsonPrimitive(m.count))
                    put("ok", JsonPrimitive(m.okCount))
                    put("p50_ms", JsonPrimitive(m.p50Ms))
                    put("p95_ms", JsonPrimitive(m.p95Ms))
                    put("read_p50_ms", JsonPrimitive(m.readP50Ms))
                    put("settle_p50_ms", JsonPrimitive(m.settleP50Ms))
                }
                for ((k, v) in phone.eventMetrics()) put("events_$k", JsonPrimitive(v))
            }),
        )))
    }

    private suspend fun shot(snap: ScreenSnapshot, quality: Double, budget: Int,
        meta: MutableMap<String, JsonElement>, vision: VisionRequest? = null, crop: String? = null): Screenshot {
        val initial = frames.state(snap) ?: return Screenshot.Unavailable("protected_or_changed")
        val at = clock.nowMs()
        val request = ShotRequest(quality, budget, vision, crop) { frames.valid(initial) }
        val shot = phone.screenshot(request)
        if (shot is Screenshot.Frame && crop != null && request.cropDp == null)
            return Screenshot.Unavailable("region_not_supported")
        if (!frames.valid(initial)) return Screenshot.Unavailable("screen_changed")
        if (shot is Screenshot.Frame) {
            frames.publish(initial, at, shot, meta, request.cropDp)
        }
        return shot
    }

    companion object {
        /** Target long-side cap and 540 px short-side sweet spot (540x1200 on 20:9 displays). */
        const val SCREEN_SIDE = 1200
        const val SCREEN_QUALITY = 0.78
        /** `camera.capture`'s primary long-side cap (paired with [TARGET_SHORT_SIDE]). */
        const val CAPTURE_SIDE = 1200
        const val FALLBACK_SIDE = 960
        const val COMPACT_SIDE = 768
        const val TARGET_SHORT_SIDE = 540
        /**
         * Largest JPEG sent inline: base64 makes it about 253 KB, which leaves room for the JSON around it inside
         * the 256 KiB `link.result` budget (LinkResult.fitted).
         */
        const val INLINE_JPEG_BUDGET = 190_000
    }
}
