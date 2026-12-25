// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One phone action at a time, in the order Muse sent them. A call waits at most its limit for its turn, and every
 * waiting call is dropped when Muse goes away or the owner presses Stop (its result would reach no one).
 */
class CommandGate {
    class Ticket internal constructor(internal val limitMs: Long) {
        internal val wake = CompletableDeferred<Unit>()
        @Volatile internal var expired = false
    }

    private val lock = Any()
    private val pending = ArrayDeque<Ticket>()
    private var occupied = false
    private var isolated = false
    fun invalidateFrames() = synchronized(lock) { generation++ }
    @Volatile var generation: Long = 0
        private set

    /** Keep exclusive ownership until leave(), including the post-resume check. */
    fun isolate() = synchronized(lock) {
        check(occupied)
        isolated = true
        expireAll()
    }

    /** Takes a place in line now, before any other wait, so that arrival order holds. */
    fun reserve(limitMs: Long): Ticket = Ticket(limitMs).also {
        synchronized(lock) {
            if (isolated || pending.size >= 16) it.expired = true else pending.addLast(it)
        }
    }

    /** True when it is this ticket's turn; then [leave] must follow. False after the limit or when expired. */
    suspend fun enter(ticket: Ticket): Boolean {
        val mustWait = synchronized(lock) { !ticket.expired && (occupied || pending.firstOrNull() !== ticket) }
        var woke = !mustWait
        try {
            if (mustWait) woke = withTimeoutOrNull(ticket.limitMs) { ticket.wake.await() } != null
        } catch (e: CancellationException) {
            synchronized(lock) {
                pending.remove(ticket)
                wakeNext()
            }
            throw e
        }
        synchronized(lock) {
            if (woke && !occupied && pending.firstOrNull() === ticket && !ticket.expired) {
                pending.removeFirst()
                occupied = true
                return true
            }
            pending.remove(ticket)
            wakeNext()
            return false
        }
    }

    fun leave() = synchronized(lock) {
        isolated = false
        occupied = false
        wakeNext()
    }

    fun expireAll() = synchronized(lock) {
        generation++
        val gone = pending.toList()
        pending.clear()
        gone.forEach {
            it.expired = true
            it.wake.complete(Unit)
        }
    }

    val waiting: Int get() = synchronized(lock) { pending.size }

    private fun wakeNext() {
        if (!occupied) pending.firstOrNull()?.wake?.complete(Unit)
    }
}

/** How long each command may wait in line (the iPhone's `PhoneCommand.queueLimit`, Android's longest runs). */
object CommandLimits {
    private val longestRunS = mapOf(
        "phone.tap" to 6.0, "phone.key" to 4.0, "phone.swipe" to 5.0, "phone.back" to 5.0, "phone.screen" to 8.0,
        "camera.capture" to 4.0, "phone.type" to 12.0, "phone.home" to 6.0, "phone.open" to 14.0, "phone.run" to 60.0,
    )

    /** What is left of Muse's timeout after the longest run and 2 s for the way back, 1–20 s. */
    fun queueLimitMs(timeoutS: Double?, command: String): Long {
        if (timeoutS == null) return 20_000
        val s = (timeoutS - (longestRunS[command] ?: 10.0) - 2).coerceIn(1.0, 20.0)
        return (s * 1000).toLong()
    }

    /** The plan budget a command can still use: 10 s of its timeout stay for the final settle and the way back. */
    fun planLimitMs(timeoutS: Double, elapsedMs: Long, capS: Double = 110.0): Long =
        ((timeoutS - elapsedMs / 1000.0 - 10).coerceIn(5.0, capS) * 1000).toLong()
}
