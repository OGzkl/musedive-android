// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

/**
 * Shared target resolution, safety validation and fast focus-arrival logic used across
 * `ActionCommands.tap`, `PlanExecutor.tap` and `fillTarget` so all three execution paths enforce identical rules.
 */
internal object TargetResolver {
    sealed class Result {
        data class Hit(val item: ScreenItem) : Result()
        data object Missing : Result()
        data class Ambiguous(val candidates: List<ScreenItem>) : Result()
        data object PolicyBlocked : Result()
    }

    /** Resolves exact [labels] on [snap], deduplicating by dp center and enforcing window/app/enabled/password checks. */
    fun resolveLabels(
        snap: ScreenSnapshot,
        labels: List<String>,
        activePackage: String?,
        windowId: Int,
    ): Result {
        val matches = ScreenText.exactMatches(snap.items, labels)
            .distinctBy { it.centerX.toInt() to it.centerY.toInt() }
        if (matches.isEmpty()) return Result.Missing
        if (matches.size > 1) return Result.Ambiguous(matches)
        val target = matches.single()
        return if (isTargetValid(target, snap, activePackage, windowId)) Result.Hit(target) else Result.PolicyBlocked
    }

    /** Verifies a resolved [target] belongs to the active, enabled, non-password control in [windowId]. */
    fun isTargetValid(
        target: ScreenItem,
        snap: ScreenSnapshot,
        activePackage: String?,
        windowId: Int,
        allowPassword: Boolean = false,
    ): Boolean {
        if (!allowPassword && target.password) return false
        if (!target.enabled) return false
        if (activePackage != null && activePackage != snap.packageName) return false
        if (target.windowId != null && target.windowId != windowId) return false
        if (target.app != null && target.app != snap.packageName) return false
        return true
    }

    /** Event-driven fast wait for input focus to arrive or switch after tapping an editable field. */
    suspend fun awaitFocusArrival(
        phone: PhoneActions,
        clock: Clock,
        beforeFocus: TextField?,
        beforeEpoch: Long,
        maxWaitMs: Long,
        pollMs: Long = 50L,
    ) {
        if (maxWaitMs <= 0) return
        val until = clock.nowMs() + maxWaitMs
        while (true) {
            val arrived = if (beforeFocus == null) {
                phone.focusedField() != null
            } else {
                phone.inputEpoch() != beforeEpoch || phone.focusedField()?.ref != beforeFocus.ref
            }
            if (arrived) return
            val left = until - clock.nowMs()
            if (left <= 0) return
            val seen = phone.lastEventMs()
            phone.awaitChange(clock, seen, minOf(pollMs, left))
        }
    }
}