// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

import gg.neighbor.musedive.core.link.LinkResult
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** What the owner allows right now. */
data class OwnerPolicy(val paused: Boolean = false, val blockedPackages: Set<String> = emptySet()) {
    fun blocksAny(packages: Collection<String?>): Boolean = packages.any { it != null && it in blockedPackages }

    /** [snap] without anything of a blocked app: nothing at all when the active window is one. */
    fun readable(snap: ScreenSnapshot): ScreenSnapshot = when {
        snap.packageName in blockedPackages -> snap.copy(items = emptyList())
        snap.items.any { it.app in blockedPackages } -> snap.copy(items = snap.items.filter { it.app !in blockedPackages })
        else -> snap
    }
}

/** Optional post-action assertion evaluated on-device to eliminate an extra round-trip verification turn. */
internal data class Expectation(
    val text: String? = null,
    val gone: String? = null,
    val pkg: String? = null,
    val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) {
    fun isEmpty(): Boolean = text == null && gone == null && pkg == null

    companion object {
        const val DEFAULT_TIMEOUT_MS = 3_000L
        private const val MIN_TIMEOUT_MS = 500L
        private const val MAX_TIMEOUT_MS = 10_000L

        fun from(p: Params): Expectation? {
            val text = p.string("expect_text")?.trim()?.ifEmpty { null }
            val gone = p.string("expect_gone")?.trim()?.ifEmpty { null }
            val pkg = p.string("expect_package")?.trim()?.ifEmpty { null }
            if (text == null && gone == null && pkg == null) return null
            val timeoutMs = p.number("expect_timeout_s")?.takeIf { it.isFinite() }
                ?.let { (it * 1000.0).toLong().coerceIn(MIN_TIMEOUT_MS, MAX_TIMEOUT_MS) }
                ?: DEFAULT_TIMEOUT_MS
            return Expectation(text, gone, pkg, timeoutMs)
        }
    }
}

/**
 * The end of every action, as the iPhone's `actionResult`: wait for the screen to settle (or an inline [Expectation]
 * to match), then return its texts, `settled`, a reusable `observation_id` and, when known, `screen_changed`.
 * A screen of a blocked app is never read.
 */
internal class ActionResults(
    private val phone: PhoneActions,
    private val clock: Clock,
    private val owner: () -> OwnerPolicy,
    private val frames: VisualFrame? = null,
    private val history: DeltaHistory? = null,
    private val onSettle: (Long) -> Unit = {},
) {
    /** The screen as Muse may see it: nothing of an app the owner blocked. */
    suspend fun readable(): ScreenSnapshot? = phone.snapshot()?.let(::filtered)

    private fun filtered(value: ScreenSnapshot): ScreenSnapshot = owner().readable(value).let { snap ->
        if (snap.protectedContent || ScreenItems.protected(snap.items))
            snap.copy(items = snap.items.filter { it.password }.map {
                it.copy(text = ScreenItems.PASSWORD_TEXT, resourceId = null)
            }, protectedContent = true)
        else snap
    }

    val feedback = ActionFeedback()
    data class Signature(val tree: Int, val state: VisualFrame.State?)
    fun signatureOf(snap: ScreenSnapshot): Signature {
        val state = frames?.state(snap)
        return Signature(state?.tree ?: TreeSignature.of(snap), state)
    }
    suspend fun signature() = frames?.cachedSignature()?.let { Signature(it.tree, it) } ?: readable()?.let(::signatureOf)

    fun attachToasts(snap: ScreenSnapshot, out: MutableMap<String, JsonElement>) {
        val pkg = snap.packageName ?: return
        val policy = owner()
        if (snap.protectedContent || snap.incomplete || policy.paused || policy.blocksAny(snap.visiblePackages) ||
            pkg in policy.blockedPackages || ScreenSafety.privateWindow(snap.visiblePackages, pkg) ||
            ScreenSafety.risky(snap.items) || phone.activePackage() != pkg) return
        val messages = phone.transientMessages(pkg)
        if (messages.isNotEmpty()) out["toasts"] = kotlinx.serialization.json.JsonArray(messages.map(::JsonPrimitive))
    }

    suspend fun finish(
        startMs: Long,
        before: Signature?,
        fields: Map<String, JsonElement> = emptyMap(),
        fixedMs: Long? = null,
        verified: Boolean = false,
        error: String? = null,
        expect: Expectation? = null,
    ): JsonObject {
        val payload = LinkedHashMap(fields)
        val settleStart = clock.nowMs()
        val settled: Boolean
        val snap: ScreenSnapshot?
        if (expect != null && !expect.isEmpty() && error == null) {
            val outcome = awaitExpectation(expect)
            payload["expect_matched"] = JsonPrimitive(outcome.matched)
            if (outcome.matched) {
                settled = Settle.waitForQuiet(phone, clock, startMs, verified = true)
                snap = outcome.snapshot?.takeIf { phone.activePackage() == it.packageName && phone.lastEventMs() <= outcome.atMs }
                    ?: readable()
            } else {
                settled = clock.nowMs() - phone.lastEventMs() >= phone.speed.quietMs
                snap = outcome.snapshot?.takeIf { it.packageName == phone.activePackage() &&
                    phone.lastEventMs() <= outcome.atMs } ?: readable()
            }
        } else {
            var stable: ScreenSnapshot? = null
            settled = if (fixedMs != null) {
                clock.sleep(fixedMs)
                clock.nowMs() - phone.lastEventMs() >= Settle.QUIET_MS
            } else {
                Settle.waitForQuiet(phone, clock, startMs, verified, before?.state?.structural) { stable = it }
            }
            snap = stable?.let(::filtered) ?: readable()
            if (stable != null) payload["stable_read_reused"] = JsonPrimitive(true)
        }
        onSettle((clock.nowMs() - settleStart).coerceAtLeast(0))

        val rows = ScreenItems.collapseRows(snap?.items.orEmpty())
        val texts = ScreenItems.toJson(rows, height = snap?.height ?: 0.0)
        payload["texts"] = texts
        if (snap != null && (snap.incomplete || texts.size < rows.size)) payload["truncated"] = JsonPrimitive(true)
        payload["settled"] = JsonPrimitive(settled)
        if (before != null && snap != null) payload["screen_changed"] = JsonPrimitive(TreeSignature.of(snap) != before.tree)
        if (snap?.keyboardVisible == true) payload["keyboard_visible"] = JsonPrimitive(true)
        val state = snap?.let { frames?.state(it) }
        feedback.record(before?.state, state, payload, error != null)
        if (payload["expect_matched"] == JsonPrimitive(false) || "loop_warning" in payload) {
            payload["next"] = JsonPrimitive(when {
                payload["committed"] == JsonPrimitive(true) -> "verify_only_do_not_resubmit"
                snap == null || snap.incomplete -> "observe_again"
                snap.visualFallbackSuggested || snap.items.isEmpty() -> "inspect_with_local_ocr"
                else -> "replan_from_returned_screen"
            })
        }
        if (snap != null && frames != null) {
            attachToasts(snap, payload)
            val obsId = if (state != null) frames.observe(snap) else null
            if (obsId != null) {
                payload["observation_id"] = JsonPrimitive(obsId)
                frames.attachFocus(snap, payload)
                history?.record(frames.key(state), obsId, texts)
            } else {
                history?.clear()
            }
        }
        val body = JsonObject(payload)
        return if (error == null) LinkResult.ok(body) else LinkResult.error(error, body)
    }

    private data class ExpectOutcome(val matched: Boolean, val snapshot: ScreenSnapshot?, val atMs: Long)

    private suspend fun awaitExpectation(expect: Expectation): ExpectOutcome {
        val until = clock.nowMs() + expect.timeoutMs
        var lastSnap: ScreenSnapshot? = null
        var readAt = Long.MIN_VALUE
        while (true) {
            val policy = owner()
            if (policy.paused || !phone.readiness().accessibility || policy.blocksAny(phone.visiblePackages())) {
                return ExpectOutcome(false, lastSnap, readAt)
            }
            val pkgOk = expect.pkg == null || phone.activePackage() == expect.pkg ||
                (expect.text == null && expect.gone == null && phone.foregroundMatches(expect.pkg))
            if (pkgOk) {
                readAt = clock.nowMs()
                if (expect.text == null && expect.gone == null) {
                    val s = readable()
                    return ExpectOutcome(true, s, readAt)
                }
                val s = readable()
                lastSnap = s
                if (s != null && !s.incomplete) {
                    val textOk = expect.text == null || ScreenText.exactMatches(s.items, listOf(expect.text)).isNotEmpty()
                    val goneOk = expect.gone == null || ScreenText.exactMatches(s.items, listOf(expect.gone)).isEmpty()
                    if (textOk && goneOk) return ExpectOutcome(true, s, readAt)
                }
            }
            val left = until - clock.nowMs()
            if (left <= 0) return ExpectOutcome(false, lastSnap, readAt)
            val seen = phone.lastEventMs()
            phone.awaitChange(clock, seen, minOf(100L, left))
        }
    }

    companion object {
        fun fail(message: String, payload: Map<String, JsonElement>? = null): JsonObject =
            LinkResult.error(message, payload?.let(::JsonObject))
    }
}
