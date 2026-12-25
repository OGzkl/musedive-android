// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.plan

import gg.neighbor.musedive.core.command.AppMatcher
import gg.neighbor.musedive.core.command.Clock
import gg.neighbor.musedive.core.command.GlobalAction
import gg.neighbor.musedive.core.command.OwnerPolicy
import gg.neighbor.musedive.core.command.PhoneActions
import gg.neighbor.musedive.core.command.ScreenSnapshot
import gg.neighbor.musedive.core.command.ScreenText
import gg.neighbor.musedive.core.command.Settle
import gg.neighbor.musedive.core.command.ActionSpeed
import gg.neighbor.musedive.core.command.SwipeGeometry
import gg.neighbor.musedive.core.command.TapKind
import gg.neighbor.musedive.core.command.TextTyper
import gg.neighbor.musedive.core.command.TreeSignature
import gg.neighbor.musedive.core.command.TypeMethod
import gg.neighbor.musedive.core.plan.PilotPlan.Step
import gg.neighbor.musedive.core.plan.RunReport.Reason

/**
 * Runs a plan step by step on Android, checking each on the screen before the next (the iPhone's PlanExecutor,
 * with accessibility actions instead of a pointer). "verified" only when the plan's last action was confirmed:
 * HOME and OPEN check themselves, SEE checks what came before it.
 */
class PlanExecutor(
    private val phone: PhoneActions,
    private val clock: Clock,
    /** Checked before every step and every look at the screen: a pause or a blocked app on screen stops the plan. */
    private val owner: () -> OwnerPolicy = { OwnerPolicy() },
    private val typer: TextTyper = TextTyper(phone, clock),
    private val tuning: Tuning = Tuning(),
    private val onCompleted: (Int, Int?) -> Unit = { _, _ -> },
) {
    data class Tuning(
        /** How long a page may take to show a label a TAP names. */
        val loadMs: Long = 3_000,
        /** How long a SEE waits for its label (a page that loads its content after opening). */
        val seeMs: Long = 6_000,
        /** How long an app may take to come to the front after launch. */
        val openMs: Long = 8_000,
        val pollMs: Long = 150,
    )

    internal class Stop(val reason: Reason) : Exception(reason.wire)

    @Volatile private var cancelled = false
    private var deadlineMs = Long.MAX_VALUE
    /** The screen before the last unconfirmed action; a SEE must find the label on a screen that differs from it. */
    private var baseline: Int? = null
    private var unchecked = false
    private val visited = mutableSetOf<Triple<Int, Int, Int>>()

    fun cancel() {
        cancelled = true
    }

    suspend fun run(plan: PilotPlan, deadlineMs: Long, startAt: Int = 0, resumeBaseline: Int? = null): RunReport {
        this.deadlineMs = deadlineMs
        visited.clear()
        baseline = resumeBaseline
        unchecked = false
        val done = mutableListOf<RunReport.StepResult>()
        plan.steps.forEachIndexed { index, step ->
            if (index < startAt) return@forEachIndexed
            val started = clock.nowMs()
            val reason = try {
                check()
                perform(step, plan.steps.getOrNull(index + 1))
                Reason.OK
            } catch (stop: Stop) {
                stop.reason
            }
            done += RunReport.StepResult(index, reason, clock.nowMs() - started)
            if (reason != Reason.OK) return RunReport(RunReport.Outcome.NOT_VERIFIED, reason, index, done)
            onCompleted(index + 1, baseline)
        }
        if (unchecked) return RunReport(RunReport.Outcome.NOT_VERIFIED, Reason.NOTHING_CHECKED, null, done)
        return RunReport(RunReport.Outcome.VERIFIED, Reason.OK, null, done)
    }

    private suspend fun perform(step: Step, next: Step?) {
        when (step) {
            Step.Home -> home()
            is Step.Open -> open(step.names)
            is Step.OpenPage -> openPage(step.page)
            is Step.Tap -> tap(step.labels, next as? Step.See)
            is Step.See -> see(step.labels)
            is Step.Ensure -> ensurePage(step)
            Step.Back -> stroke { phone.global(GlobalAction.BACK) }
            is Step.Scroll -> stroke { scroll(step.direction) }
            is Step.Wait -> clock.sleep(minOf((step.seconds * 1000).toLong(), remaining()))
            is Step.Type -> act(verified = true) {
                val field = typer.focused() ?: throw Stop(Reason.INPUT_FAILED)
                typer.type(field, step.text, TypeMethod.chain(null, phone.readiness().imeAccess)!!, clear = false).committed
            }
            is Step.Fill -> fill(step.labels, step.text)
            Step.Enter -> act {
                val field = typer.focused() ?: throw Stop(Reason.INPUT_FAILED)
                phone.enter(field) != null
            }
        }
    }

    private suspend fun home() {
        val start = clock.nowMs()
        if (!phone.global(GlobalAction.HOME)) throw Stop(Reason.INPUT_FAILED)
        verifyWindow(start, tuning.loadMs, Reason.HOME_NOT_REACHED, phone.homePackages()::contains)
        confirmed()
    }

    private suspend fun open(names: List<String>) {
        val apps = phone.launcherApps()
        val app = names.firstNotNullOfOrNull { (AppMatcher.match(apps, it) as? AppMatcher.Result.Found)?.app }
            ?: throw Stop(Reason.APP_NOT_FOUND)
        if (app.packageName in owner().blockedPackages) throw Stop(Reason.POLICY)
        val start = clock.nowMs()
        if (!phone.launch(app)) throw Stop(Reason.APP_NOT_OPENED)
        verifyWindow(start, tuning.openMs, Reason.APP_NOT_OPENED) { it == app.packageName }
        confirmed()
    }

    private suspend fun openPage(page: gg.neighbor.musedive.core.command.SystemPage) {
        if (page.pkg in owner().blockedPackages) throw Stop(Reason.POLICY)
        val start = clock.nowMs()
        if (!phone.openPage(page)) throw Stop(Reason.APP_NOT_OPENED)
        verifyWindow(start, tuning.openMs, Reason.APP_NOT_OPENED) { it == page.pkg }
        confirmed()
    }

    private suspend fun fill(labels: List<String>, text: String) {
        var found = emptyList<gg.neighbor.musedive.core.command.ScreenItem>()
        val shown = waitFor(tuning.loadMs) { snap -> ScreenText.exactMatches(snap.items, labels).also { found = it }.isNotEmpty() }
            ?: throw Stop(Reason.LABEL_NOT_FOUND)
        baseline = TreeSignature.of(shown)
        fillTarget(phone, clock, typer, text, shown, found, phone.windowId(), tuning.pollMs, ::remaining, ::check)
        unchecked = true
    }

    /** Navigation only. A goal that was already present never triggers another tap. */
    private suspend fun ensurePage(step: Step.Ensure) {
        if (unchecked) throw Stop(Reason.NOTHING_CHECKED)
        val pkg = phone.activePackage() ?: throw Stop(Reason.APP_NOT_OPENED)
        val goal = listOf(step.goal)
        val controls = listOf(step.control)
        fun matches(s: ScreenSnapshot, labels: List<String>): List<gg.neighbor.musedive.core.command.ScreenItem> {
            if (s.packageName != pkg || phone.activePackage() != pkg || s.items.any { it.password })
                throw Stop(Reason.POLICY)
            return ScreenText.exactMatches(s.items, labels).filter {
                !it.editable && (it.app == null || it.app == pkg)
            }.distinctBy { it.centerX to it.centerY }
        }
        val window = phone.windowId()
        val shown = waitFor(tuning.loadMs) {
            matches(it, goal).isNotEmpty() || matches(it, controls).isNotEmpty()
        } ?: throw Stop(Reason.LABEL_NOT_FOUND)
        if (matches(shown, goal).isEmpty()) {
            val hit = matches(shown, controls).singleOrNull() ?: throw Stop(Reason.LABEL_AMBIGUOUS)
            check()
            val fresh = snapshot() ?: throw Stop(Reason.LABEL_NOT_FOUND)
            if (matches(fresh, goal).isEmpty()) {
                val target = matches(fresh, controls).singleOrNull() ?: throw Stop(Reason.LABEL_AMBIGUOUS)
                if (phone.windowId() != window || hit.copy(ref = null) != target.copy(ref = null))
                    throw Stop(Reason.NO_EFFECT)
                val key = Triple(TreeSignature.of(fresh), target.centerX.toInt(), target.centerY.toInt())
                if (!visited.add(key)) throw Stop(Reason.NO_EFFECT)
                check()
                phone.tap(target.centerX, target.centerY, TapKind.Single, target) ?: throw Stop(Reason.INPUT_FAILED)
            }
        }
        var lastWindow: Int? = null
        waitFor(tuning.seeMs) { snap ->
            val id = phone.windowId()
            val present = matches(snap, goal).size == 1 && id >= 0
            val stable = present && lastWindow == id
            lastWindow = if (present) id else null
            stable
        } ?: throw Stop(Reason.NOT_SEEN)
        confirmed()
    }

    private suspend fun tap(labels: List<String>, expected: Step.See?) {
        var found = emptyList<gg.neighbor.musedive.core.command.ScreenItem>()
        val shown = waitFor(tuning.loadMs) { snap -> ScreenText.exactMatches(snap.items, labels).also { found = it }.isNotEmpty() }
            ?: throw Stop(Reason.LABEL_NOT_FOUND)
        val window = phone.windowId()
        val shownEvent = matchedEvent
        val spots = found.map { it.centerX.toInt() to it.centerY.toInt() }.distinct()
        if (spots.size > 1) throw Stop(Reason.LABEL_AMBIGUOUS)
        // Skip a redundant second full-tree read when no event, window, or package change occurred since shown.
        val fresh = if (phone.lastEventMs() == shownEvent && phone.windowId() == window &&
            phone.activePackage() == shown.packageName) {
            shown
        } else {
            // A transient empty tree during a redraw is safe to read again. Never replay input.
            waitFor(minOf(600L, tuning.loadMs)) {
                if (it.packageName != shown.packageName) throw Stop(Reason.POLICY)
                ScreenText.exactMatches(it.items, labels).isNotEmpty()
            } ?: throw Stop(Reason.LABEL_NOT_FOUND)
        }
        if (fresh.packageName != shown.packageName) throw Stop(Reason.POLICY)
        val candidates = ScreenText.exactMatches(fresh.items, labels).distinctBy { it.centerX to it.centerY }
        if (candidates.size > 1) throw Stop(Reason.LABEL_AMBIGUOUS)
        val target = candidates.singleOrNull() ?: throw Stop(Reason.LABEL_NOT_FOUND)
        if (target.password || !target.enabled || window != phone.windowId() ||
            (target.windowId != null && target.windowId != window) ||
            (target.app != null && target.app != fresh.packageName)) throw Stop(Reason.POLICY)
        val signature = TreeSignature.of(fresh)
        if (!visited.add(Triple(signature, target.centerX.toInt(), target.centerY.toInt()))) throw Stop(Reason.NO_EFFECT)
        baseline = signature
        check()
        val start = clock.nowMs()
        phone.tap(target.centerX, target.centerY, TapKind.Single, target) ?: throw Stop(Reason.INPUT_FAILED)
        // A changed tree with the expected label can precede the accessibility event.
        // Still execute SEE independently after the quiet interval.
        if (expected != null && phone.speed != ActionSpeed.STABLE) {
            check()
            val observed = snapshot()
            if (observed != null && TreeSignature.of(observed) != baseline &&
                ScreenText.exactMatches(observed.items, expected.labels).isNotEmpty()) {
                clock.sleep(minOf(phone.speed.quietMs, remaining()))
                check()
                Settle.waitForQuiet(phone, clock, start, verified = true)
                unchecked = true
                return
            }
        }
        Settle.waitForQuiet(phone, clock, start)
        unchecked = true
    }

    private suspend fun see(labels: List<String>) {
        val before = baseline
        waitFor(minOf(tuning.seeMs, remaining())) { snap ->
            ScreenText.exactMatches(snap.items, labels).isNotEmpty() && (before == null || TreeSignature.of(snap) != before)
        } ?: throw Stop(Reason.NOT_SEEN)
        confirmed()
    }

    /** BACK and SCROLL: the screen must change, or the stroke did nothing. */
    private suspend fun stroke(action: suspend () -> Boolean) {
        val before = snapshot()?.let(TreeSignature::of)
        val start = clock.nowMs()
        if (!action()) throw Stop(Reason.NO_EFFECT)
        Settle.waitForQuiet(phone, clock, start)
        val after = snapshot()?.let(TreeSignature::of)
        if (before != null && after == before) throw Stop(Reason.NO_EFFECT)
        baseline = before
        unchecked = true
    }

    private suspend fun act(verified: Boolean = false, action: suspend () -> Boolean) {
        baseline = snapshot()?.let(TreeSignature::of)
        val start = clock.nowMs()
        if (!action()) throw Stop(Reason.INPUT_FAILED)
        Settle.waitForQuiet(phone, clock, start, verified)
        unchecked = true
    }

    private suspend fun scroll(direction: PilotPlan.Direction): Boolean {
        val forward = direction == PilotPlan.Direction.DOWN
        if (phone.scroll(forward)) return true
        val snap = snapshot() ?: return false
        val (from, to) = SwipeGeometry.direction(if (forward) "down" else "up", snap.width, snap.height) ?: return false
        return phone.swipe(from.x, from.y, to.x, to.y, SwipeGeometry.durationMs(null))
    }

    private suspend fun verifyWindow(start: Long, timeout: Long, failure: Reason, matches: (String) -> Boolean) {
        // A splash or chooser can replace the first matching window during the transition.
        // Poll lightweight activePackage() + awaitChange instead of dumping full accessibility trees on every tick.
        val until = clock.nowMs() + timeout
        while (true) {
            if (!waitForPackage((until - clock.nowMs()).coerceAtLeast(0), matches)) throw Stop(failure)
            Settle.waitForQuiet(phone, clock, start, verified = true)
            check()
            if (phone.activePackage()?.let(matches) == true) return
            if (clock.nowMs() >= until) throw Stop(failure)
        }
    }

    private suspend fun waitForPackage(timeout: Long, matches: (String) -> Boolean): Boolean {
        val until = clock.nowMs() + minOf(timeout, remaining())
        while (true) {
            check()
            if (phone.activePackage()?.let(matches) == true) return true
            val left = until - clock.nowMs()
            if (left <= 0) return false
            val seen = phone.lastEventMs()
            phone.awaitChange(clock, seen, minOf(tuning.pollMs, left))
        }
    }

    private fun confirmed() {
        baseline = null
        unchecked = false
    }

    private var matchedEvent = 0L

    private suspend fun waitFor(ms: Long, test: (ScreenSnapshot) -> Boolean): ScreenSnapshot? {
        val until = clock.nowMs() + minOf(ms, remaining())
        while (true) {
            check()
            val priorEvent = phone.lastEventMs()
            snapshot()?.takeIf(test)?.let { matchedEvent = priorEvent; return it }
            if (clock.nowMs() >= until) return null
            val interval = when (phone.speed) {
                ActionSpeed.STABLE -> tuning.pollMs
                ActionSpeed.BALANCED -> minOf(tuning.pollMs, 100L)
                ActionSpeed.FAST -> minOf(tuning.pollMs, 75L)
            }
            phone.awaitChange(clock, priorEvent, minOf(interval, (until - clock.nowMs()).coerceAtLeast(1)))
        }
    }

    private fun remaining() = (deadlineMs - clock.nowMs()).coerceAtLeast(0)

    private fun check() {
        if (cancelled) throw Stop(Reason.CANCELLED)
        if (clock.nowMs() >= deadlineMs) throw Stop(Reason.DEADLINE)
        allowed(phone.visiblePackages())
    }

    /** The screen, unless the owner paused or a blocked app shows on it: then the plan stops before reading it. */
    private suspend fun snapshot(): ScreenSnapshot? = phone.snapshot()?.also {
        allowed(it.visiblePackages)
        if (it.incomplete || it.protectedContent) throw Stop(Reason.POLICY)
    }

    private fun allowed(visible: Set<String>) {
        val policy = owner()
        if (policy.paused || policy.blocksAny(visible)) throw Stop(Reason.POLICY)
    }
}
