// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

import gg.neighbor.musedive.core.command.ActionResults.Companion.fail
import gg.neighbor.musedive.core.link.LinkResult
import gg.neighbor.musedive.core.plan.RunReport
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive

/** `phone.tap`, `phone.key`, `phone.swipe`, `phone.back`, `phone.home` and `phone.open` (DESIGN.md 6.2). */
internal class ActionCommands(
    private val phone: PhoneActions,
    private val clock: Clock,
    private val results: ActionResults,
    private val owner: () -> OwnerPolicy,
    private val frames: VisualFrame,
) {
    /** With [focus], only taps and waits for quiet: `phone.type` reads the field next. */
    suspend fun tap(p: Params, focus: Boolean = false, onTarget: (ScreenItem) -> Unit = {}): JsonObject {
        val snap = results.readable() ?: return fail("could not read screen for label")
        if (snap.incomplete || snap.protectedContent) return fail("incomplete or protected screen")
        val filtered = TargetFilter.used(p)
        if (!TargetFilter.valid(p) || (filtered && listOf("x", "y", "frame_id", "image_x", "image_y").any(p::has)))
            return fail("invalid target filter")
        if (p.has("label") && p.label() == null) return fail("invalid label")
        val window = phone.windowId()
        val event = phone.lastEventMs()
        val rotation = phone.rotation()
        val referenced = if (p.has("ref")) {
            if (!p.has("observation_id") || filtered || listOf("x", "y", "label", "resource_id", "index",
                    "frame_id", "image_x", "image_y", "handle").any(p::has)) return fail("ref requires only observation_id")
            frames.resolve(p.string("ref"), snap) ?: return fail("stale or invalid ref")
        } else null
        val bound = p.has("observation_id")
        if (bound && !frames.claim(p.string("observation_id"), snap)) return fail("stale observation")
        if (p.has("index") && (!bound || (!filtered && p.label() == null) || p.has("resource_id")))
            return fail("index requires a selector and observation_id")
        if ((p.has("x") || p.has("y")) && p.has("label") && !p.has("resource_id"))
            return fail("ambiguous tap")
        var target: ScreenItem? = null
        val id = p.string("resource_id")?.let {
            if (it.startsWith("id/") && snap.packageName != null) "${snap.packageName}:$it" else it
        }
        if (p.has("resource_id") && id.isNullOrBlank()) return fail("invalid resource")
        val visual = p.has("frame_id") || p.has("image_x") || p.has("image_y")
        val raw: Point = if (referenced != null) {
            if (focus && !referenced.editable) return fail("ref is not editable")
            target = referenced
            Point(referenced.centerX, referenced.centerY)
        } else if (p.has("handle")) {
            if (!bound || focus || filtered || visual || id != null || listOf("x", "y", "label", "index").any(p::has))
                return fail("handle requires observation_id and no other selector")
            val hit = snap.items.singleOrNull {
                !it.password && it.enabled && !it.scrollable && ScreenItems.handle(it) == p.string("handle")
            } ?: return fail("stale or ambiguous handle")
            target = hit
            Point(hit.centerX, hit.centerY)
        } else if (visual) {
            if (focus || listOf("x", "y", "label", "resource_id").any(p::has)) return fail("ambiguous visual tap")
            frames.consume(p, snap) ?: return fail("stale or invalid frame; observe again")
        } else if (id != null) {
            val matches = snap.items.filter {
                !it.password && it.app != null && it.app == snap.packageName && it.resourceId == id &&
                    TargetFilter.matches(it, p, snap.height) &&
                    (p.label() == null || it.text == p.label())
            }
            if (matches.size > 1) return TargetFilter.ambiguous(matches, snap, frames)
            val hit = matches.singleOrNull() ?: return fail("missing or ambiguous resource")
            if (phone.activePackage() != hit.app || owner().paused || owner().blocksAny(phone.visiblePackages()))
                return fail(BLOCKED)
            target = hit
            Point(hit.centerX, hit.centerY)
        } else if (filtered || p.label() != null) {
            val candidates = snap.items.filter { !it.password && TargetFilter.matches(it, p, snap.height) }
            val found = p.label()?.let { ScreenText.exactMatches(candidates, listOf(it)) } ?: candidates
            if (found.isEmpty()) return fail("label not found on screen")
            if (found.size > 1 && !p.has("index")) return TargetFilter.ambiguous(found, snap, frames)
            val index = if (p.has("index")) p.int("index")?.takeIf { it.toDouble() == p.number("index") }
                ?: return fail("invalid index") else 0
            val hit = found.getOrNull(index) ?: return fail("invalid index")
            target = hit
            Point(hit.centerX, hit.centerY)
        } else {
            val x = p.number("x")
            val y = p.number("y")
            if (x == null || y == null) return fail("phone.tap requires x and y, or label")
            if (!bound) return fail("dp coordinates require observation_id")
            Point(x, y)
        }
        if (!raw.x.isFinite() || !raw.y.isFinite()) return fail("invalid coordinates")
        if (raw.x < 0 || raw.y < 0 || raw.x >= snap.width || raw.y >= snap.height) return fail("outside display")
        val goal = raw
        if (target != null && !TargetResolver.isTargetValid(target, snap, phone.activePackage(), window, allowPassword = true))
            return fail("inactive target")
        val longMs = p.int("long_press_ms")
        val kind = when {
            longMs != null && longMs >= 100 -> TapKind.Long(longMs.coerceAtMost(2000))
            p.flag("double") == true -> TapKind.Double
            else -> TapKind.Single
        }
        val fixedMs = p.number("wait_s")?.coerceIn(0.1, 5.0)?.let { (it * 1000).toLong() }
        val before = results.signatureOf(snap)
        val start = clock.nowMs()
        if (window < 0 || window != phone.windowId() || (phone.strictFreshness && event != phone.lastEventMs()) ||
            rotation != phone.rotation() || snap.packageName != phone.activePackage() ||
            owner().paused || owner().blocksAny(phone.visiblePackages())) return fail("screen changed before tap")
        val beforeFocus = if (focus) phone.focusedField() else null
        val beforeInputEpoch = if (focus) phone.inputEpoch() else 0L
        if (focus && referenced != null) onTarget(referenced)
        val via = phone.tap(goal.x, goal.y, kind, target) ?: return fail("tap failed: the touch could not be delivered")
        val fields = mapOf(
            "tapped_x" to JsonPrimitive(goal.x.roundToInt()),
            "tapped_y" to JsonPrimitive(goal.y.roundToInt()),
            "confirmed_pointer" to JsonPrimitive(true),
            "width" to JsonPrimitive(snap.width.roundToInt()),
            "height" to JsonPrimitive(snap.height.roundToInt()),
            "via" to JsonPrimitive(via),
        )
        if (focus) {
            val limit = if (beforeFocus == null) FOCUS_TAP_WAIT_MS else minOf(phone.speed.quietMs, FOCUS_SWITCH_WAIT_MS)
            TargetResolver.awaitFocusArrival(phone, clock, beforeFocus, beforeInputEpoch, limit)
            // The IME can change the input epoch after the first focus event. Bind the field only once quiet.
            if (referenced != null && !referenced.focused) Settle.waitForQuiet(phone, clock, start)
            return LinkResult.ok(JsonObject(fields))
        }
        return results.finish(start, before, fields, fixedMs, expect = Expectation.from(p))
    }

    suspend fun key(p: Params): JsonObject {
        val name = p.string("key")?.trim()?.ifEmpty { null }
            ?: return fail("phone.key requires a valid key name (e.g. enter, backspace, back, ctrl+v)")
        val action = KeyMap.resolve(name) ?: return fail(KeyMap.unsupportedMessage(name))
        val before = results.signature()
        val start = clock.nowMs()
        val via = when (action) {
            is KeyAction.Global -> if (phone.global(action.action)) "global_action" else null
            KeyAction.Enter -> phone.focusedField()?.let { phone.enter(it) }
            else -> phone.key(action, phone.focusedField())
        } ?: return fail("key failed: $name is not available on this screen (is a text field focused?)")
        return results.finish(start, before, mapOf("key" to JsonPrimitive(name), "via" to JsonPrimitive(via)), expect = Expectation.from(p))
    }

    suspend fun swipe(p: Params): JsonObject {
        val size = phone.displaySizeDp()
        val stroke = p.string("direction")?.let { dir ->
            SwipeGeometry.direction(dir, size.x, size.y) ?: return fail("unknown direction: $dir (use down, up, left, right)")
        } ?: run {
            val fx = p.number("from_x")
            val fy = p.number("from_y")
            val tx = p.number("to_x")
            val ty = p.number("to_y")
            if (fx == null || fy == null || tx == null || ty == null) {
                return fail("phone.swipe requires direction or from_x/from_y/to_x/to_y")
            }
            SwipeGeometry.clamp(Point(fx, fy), size.x, size.y) to SwipeGeometry.clamp(Point(tx, ty), size.x, size.y)
        }
        val before = results.signature()
        val start = clock.nowMs()
        val (from, to) = stroke
        if (!phone.swipe(from.x, from.y, to.x, to.y, SwipeGeometry.durationMs(p.int("speed")), p.flag("fling") == true)) {
            return fail("swipe failed: the gesture could not be delivered")
        }
        return results.finish(start, before, expect = Expectation.from(p))
    }

    suspend fun back(p: Params = Params(JsonObject(emptyMap()))): JsonObject {
        val before = results.signature()
        val start = clock.nowMs()
        if (!phone.global(GlobalAction.BACK)) return fail("back failed: Android refused the Back action")
        return results.finish(start, before, expect = Expectation.from(p))
    }

    suspend fun home(): JsonObject {
        val before = results.signature()
        val start = clock.nowMs()
        val pressed = phone.global(GlobalAction.HOME)
        val reached = pressed && waitUntil(HOME_WAIT_MS) { phone.activePackage() in phone.homePackages() }
        val report = if (reached) {
            RunReport(RunReport.Outcome.VERIFIED, RunReport.Reason.OK)
        } else {
            RunReport(RunReport.Outcome.NOT_VERIFIED, if (pressed) RunReport.Reason.HOME_NOT_REACHED else RunReport.Reason.INPUT_FAILED, 0)
        }
        val fields = mapOf("outcome" to JsonPrimitive(report.outcome.wire), "reason" to JsonPrimitive(report.reason.wire))
        return results.finish(start, before, fields, verified = reached, error = report.failureText(1))
    }

    private val routes = RouteMemory()

    private suspend fun direct(p: Params): JsonObject {
        val uri = p.string("uri") ?: return fail("invalid uri")
        val route = DirectRoute.find(p.string("package"), uri) ?: return fail("route not allowed")
        if (p.has("page") || p.has("name") && p.string("name") != route.pkg)
            return fail("conflicting route selectors")
        if (route.pkg in owner().blockedPackages) return fail(BLOCKED)
        val remembered = routes.recent(route, clock.nowMs())
        suspend fun installed() = phone.launcherApps().firstOrNull { it.packageName == route.pkg }
        // A remembered direct path skips launcher enumeration, never Android's package/export check.
        val app = if (remembered == true) null else installed() ?: return fail("target app not installed")
        val before = results.signature()
        val start = clock.nowMs()
        if (route.pkg in owner().blockedPackages) return fail(BLOCKED)
        val direct = remembered != false && phone.openRoute(route, uri)
        if (!direct) {
            val fallback = app ?: installed() ?: return fail("target app not installed")
            if (route.pkg in owner().blockedPackages || !phone.launch(fallback))
                return fail("route unavailable and launcher failed")
        }
        if (!waitUntil(OPEN_WAIT_MS) { phone.activePackage() == route.pkg })
            return fail("target app not in foreground; observe before retrying")
        if (remembered != false) routes.remember(route, direct, clock.nowMs())
        val fields = mapOf(
            "package" to JsonPrimitive(route.pkg),
            "via" to JsonPrimitive(if (direct) "deep_link" else "launcher_fallback"),
            "route_reused" to JsonPrimitive(remembered != null),
            "outcome" to JsonPrimitive("foreground_only"),
            "next" to JsonPrimitive(if (direct) "verify_destination" else "navigate_from_current_screen"),
        )
        return results.finish(start, before, fields, expect = Expectation.from(p))
    }

    suspend fun open(p: Params): JsonObject {
        if (p.has("uri") || p.has("package")) return direct(p)
        val rawPage = p.string("page")?.trim()?.ifEmpty { null }
        if (p.has("page") && rawPage == null) return fail("invalid system page")
        val explicitPage = if (rawPage != null) SystemPage.parse(rawPage) ?: return fail("unknown system page: $rawPage") else null
        val name = p.string("name")?.trim()?.ifEmpty { null }
        val systemPage = explicitPage ?: SystemPage.fromOpenName(name)
        if (systemPage != null) {
            if (systemPage.pkg in owner().blockedPackages) return fail(BLOCKED)
            val before = results.signature()
            val start = clock.nowMs()
            if (phone.openPage(systemPage) && waitUntil(OPEN_WAIT_MS) { phone.foregroundMatches(systemPage.pkg) }) {
                val fields = mapOf<String, JsonElement>(
                    "opened" to JsonPrimitive(systemPage.wire),
                    "package" to JsonPrimitive(systemPage.pkg),
                    "page" to JsonPrimitive(systemPage.wire),
                    "via" to JsonPrimitive("system_intent"),
                    "outcome" to JsonPrimitive("verified"),
                    "reason" to JsonPrimitive("ok"),
                )
                return results.finish(start, before, fields, verified = true, expect = Expectation.from(p))
            }
            if (explicitPage != null || name == null) return fail("could not open ${systemPage.wire}: appNotOpened")
        }
        if (name == null) return fail("phone.open requires app name")
        val app = when (val match = AppMatcher.match(phone.launcherApps(), name)) {
            is AppMatcher.Result.Found -> match.app
            is AppMatcher.Result.NotFound -> return fail(notFound(name, match.closest))
        }
        if (app.packageName in owner().blockedPackages) return fail(BLOCKED)
        val before = results.signature()
        val start = clock.nowMs()
        if (!phone.launch(app) || !waitUntil(OPEN_WAIT_MS) { phone.activePackage() == app.packageName }) {
            return fail("could not open $name: appNotOpened")
        }
        val fields = mapOf<String, JsonElement>(
            "opened" to JsonPrimitive(app.label),
            "package" to JsonPrimitive(app.packageName),
            "outcome" to JsonPrimitive("verified"),
            "reason" to JsonPrimitive("ok"),
        )
        return results.finish(start, before, fields, verified = true, expect = Expectation.from(p))
    }

    private suspend fun waitUntil(ms: Long, test: suspend () -> Boolean): Boolean {
        val until = clock.nowMs() + ms
        while (true) {
            val seen = phone.lastEventMs()
            if (test()) return true
            val left = until - clock.nowMs()
            if (left <= 0) return false
            phone.awaitChange(clock, seen, minOf(POLL_MS, left))
        }
    }

    companion object {
        const val BLOCKED = "blocked by the owner's settings"
        const val HOME_WAIT_MS = 3_000L
        const val FOCUS_TAP_WAIT_MS = 500L
        const val FOCUS_SWITCH_WAIT_MS = 250L
        /** An app's first window can take several seconds on a cold start of a slow phone. */
        const val OPEN_WAIT_MS = 8_000L
        const val POLL_MS = 100L

        /** Muse tends to ask for system apps by their English name, which a Japanese phone does not show. */
        fun notFound(name: String, closest: List<String>): String {
            val base = "could not open $name: appNotFound"
            val similar = if (closest.isEmpty()) "" else ". Similar app names on this phone: ${closest.joinToString(", ")}"
            val hint = if (name.all { it.code < 0x80 }) {
                ". Use the name shown under the app's icon on this phone, or its package name; system apps may carry a " +
                    "translated name (設定 for Settings)."
            } else {
                ""
            }
            return base + similar + hint
        }

        fun isOk(result: JsonObject) = result["ok"]?.jsonPrimitive?.boolean == true
    }
}
