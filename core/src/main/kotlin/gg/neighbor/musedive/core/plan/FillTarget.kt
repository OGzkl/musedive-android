// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.plan

import gg.neighbor.musedive.core.command.*
import gg.neighbor.musedive.core.plan.RunReport.Reason

internal suspend fun fillTarget(
    phone: PhoneActions, clock: Clock, typer: TextTyper, text: String,
    shown: ScreenSnapshot, found: List<ScreenItem>, window: Int,
    pollMs: Long, remaining: () -> Long, check: () -> Unit,
) {
    val candidates = found.distinctBy { it.centerX.toInt() to it.centerY.toInt() }
    if (candidates.size > 1) throw PlanExecutor.Stop(Reason.LABEL_AMBIGUOUS)
    val target = candidates.singleOrNull() ?: throw PlanExecutor.Stop(Reason.LABEL_NOT_FOUND)
    if (phone.activePackage() != shown.packageName || target.password || !target.enabled || window != phone.windowId() ||
        (target.windowId != null && target.windowId != window) ||
        (target.app != null && target.app != shown.packageName)) throw PlanExecutor.Stop(Reason.POLICY)

    check()
    val beforeFocus = phone.focusedField()
    val beforeEpoch = phone.inputEpoch()
    val start = clock.nowMs()
    phone.tap(target.centerX, target.centerY, TapKind.Single, target) ?: throw PlanExecutor.Stop(Reason.INPUT_FAILED)
    if (beforeFocus != null) {
        val switchUntil = clock.nowMs() + minOf(phone.speed.quietMs, 250L, remaining())
        while (phone.inputEpoch() == beforeEpoch && phone.focusedField()?.ref == beforeFocus.ref && clock.nowMs() < switchUntil) {
            val seen = phone.lastEventMs()
            phone.awaitChange(clock, seen, minOf(pollMs, (switchUntil - clock.nowMs()).coerceAtLeast(1)))
        }
    }
    val field = typer.focused(minOf(TextTyper.FOCUS_WAIT_MS, remaining())) ?: throw PlanExecutor.Stop(Reason.INPUT_FAILED)
    if (field.password || phone.activePackage() != shown.packageName || phone.windowId() != window) throw PlanExecutor.Stop(Reason.POLICY)
    check()
    val ok = typer.type(field, text, TypeMethod.chain(null, phone.readiness().imeAccess)!!, clear = false).committed
    if (!ok) throw PlanExecutor.Stop(Reason.INPUT_FAILED)
    Settle.waitForQuiet(phone, clock, start, verified = true)
}
