// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

enum class ActionSpeed(val firstMs: Long, val quietMs: Long, val pollMs: Long) {
    STABLE(600, 250, 50), BALANCED(400, 175, 35), FAST(275, 125, 25)
}

/**
 * When the screen is still enough to read after an action, from the time of the latest accessibility event (the
 * iPhone's `ActionSettle`, which watches video frames instead). Values are the iPhone's, to be re-measured on
 * Android phones.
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

    fun decision(actionMs: Long, latestMs: Long, nowMs: Long, verified: Boolean = false,
                 speed: ActionSpeed = ActionSpeed.STABLE): Decision {
        val ready = if (verified || latestMs > actionMs) latestMs + speed.quietMs else actionMs + speed.firstMs
        val deadline = actionMs + CAP_MS
        if (ready <= nowMs && ready < deadline) return Decision.SETTLED
        return if (nowMs >= deadline) Decision.CAPPED else Decision.WAITING
    }

    /** Waits until the screen settles or the cap passes; true when it settled. */
    suspend fun waitForQuiet(phone: PhoneActions, clock: Clock, actionMs: Long, verified: Boolean = false): Boolean {
        val speed = phone.speed
        while (true) {
            val latest = phone.lastEventMs()
            when (decision(actionMs, latest, clock.nowMs(), verified, speed)) {
                Decision.SETTLED -> return true
                Decision.CAPPED -> return false
                Decision.WAITING -> {
                    val ready = if (verified || latest > actionMs) latest + speed.quietMs else actionMs + speed.firstMs
                    val remaining = minOf(ready, actionMs + CAP_MS) - clock.nowMs()
                    phone.awaitChange(clock, latest, remaining.coerceIn(1L, 100L))
                }
            }
        }
    }
}
