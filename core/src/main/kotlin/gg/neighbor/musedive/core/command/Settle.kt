// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

enum class ActionSpeed(val firstMs: Long, val quietMs: Long, val pollMs: Long) {
    STABLE(600, 250, 50), BALANCED(400, 175, 35), FAST(275, 125, 25)
}

/**
 * When the screen is still enough to read after an action, from the time of the latest accessibility event.
 * Uses structural-hash stability detection (ignoring ticking clocks/counters via [TreeSignature.structural])
 * to converge early under continuous animations or noisy updates.
 */
object Settle {
    enum class Decision { WAITING, SETTLED, CAPPED }

    /** How long a still screen may take to start answering an action (quiet < this < cap). */
    const val FIRST_CHANGE_MS = 600L
    /** Event-free time that ends an animation. */
    const val QUIET_MS = 250L
    /** Upper bound for continuous motion. */
    const val CAP_MS = 2_500L
    const val POLL_MS = 50L
    private const val STRUCTURAL_PROBE_START_MS = 450L
    private const val FAST_PROBE_START_MS = 120L

    fun decision(actionMs: Long, latestMs: Long, nowMs: Long, verified: Boolean = false,
                 speed: ActionSpeed = ActionSpeed.STABLE): Decision {
        val ready = if (verified || latestMs > actionMs) latestMs + speed.quietMs else actionMs + speed.firstMs
        val deadline = actionMs + CAP_MS
        if (ready <= nowMs && ready < deadline) return Decision.SETTLED
        return if (nowMs >= deadline) Decision.CAPPED else Decision.WAITING
    }

    /** Waits until the screen settles or the cap passes; true when it settled. */
    suspend fun waitForQuiet(
        phone: PhoneActions,
        clock: Clock,
        actionMs: Long,
        verified: Boolean = false,
        beforeStructural: Int? = null,
        onStable: ((ScreenSnapshot) -> Unit)? = null,
    ): Boolean {
        val speed = phone.speed
        val fastPath = speed != ActionSpeed.STABLE
        val adaptive = fastPath && !verified && beforeStructural != null && onStable != null
        val probeStart = if (fastPath) maxOf(FAST_PROBE_START_MS, speed.quietMs)
            else maxOf(STRUCTURAL_PROBE_START_MS, speed.quietMs * 2)
        val probeGap = if (fastPath) minOf(speed.quietMs, 100L) else speed.quietMs
        var stableKey: Triple<String?, Int, Int>? = null
        var lastProbeMs: Long? = null
        while (true) {
            val latest = phone.lastEventMs()
            val now = clock.nowMs()
            when (decision(actionMs, latest, now, verified, speed)) {
                Decision.SETTLED -> return true
                Decision.CAPPED -> return false
                Decision.WAITING -> {
                    // Some apps update the tree without sending an accessibility event.
                    val silent = adaptive && latest <= actionMs && (lastProbeMs == null || stableKey != null)
                    if ((latest > actionMs || silent) && now - actionMs >= probeStart && (lastProbeMs == null || now - lastProbeMs >= probeGap)) {
                        val snap = phone.snapshot()
                        lastProbeMs = clock.nowMs()
                        if (snap != null && !snap.incomplete && !snap.protectedContent && snap.items.isNotEmpty()) {
                            val sig = TreeSignature.structural(snap)
                            val key = Triple(snap.packageName, phone.windowId(), sig)
                            val changed = beforeStructural == null || sig != beforeStructural
                            if (key == stableKey && (!fastPath || changed)) {
                                if (phone.lastEventMs() == latest && phone.activePackage() == snap.packageName &&
                                    phone.visiblePackages() == snap.visiblePackages) onStable?.invoke(snap)
                                return true
                            }
                            stableKey = key.takeUnless { silent && !changed }
                        } else {
                            stableKey = null
                        }
                    }
                    val ready = if (verified || latest > actionMs) latest + speed.quietMs else actionMs + speed.firstMs
                    val remaining = minOf(ready, actionMs + CAP_MS) - clock.nowMs()
                    val probeIn = if (silent) (lastProbeMs?.plus(probeGap) ?: (actionMs + probeStart)) - now else 100L
                    if (remaining > 0) phone.awaitChange(clock, latest, minOf(remaining, probeIn).coerceIn(1L, 100L))
                }
            }
        }
    }
}
