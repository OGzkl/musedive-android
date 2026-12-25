package gg.neighbor.musedive.core.command

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Process-local counters, no arguments, package names, screen contents or conversation. */
class TaskMetrics {
    data class Sample(val elapsedMs: Long, val localMs: Long, val steps: Int, val success: Boolean,
                      val firstCommandMs: Long?, val recovered: Int)
    private val recent = MutableStateFlow<List<Sample>>(emptyList())
    val samples = recent.asStateFlow()
    private var submitted: Long? = null
    private var started: Long? = null
    private var first: Long? = null
    private var last: Long? = null
    private var local = 0L
    private var steps = 0
    private var recovered = 0
    private var unresolved = false

    @Synchronized fun submit(now: Long) {
        if (started == null) {
            reset()
            submitted = now
        }
    }

    @Synchronized fun begin(now: Long) {
        if (started != null) return
        val turn = submitted?.takeIf { now - it in 0L..120_000L }
        if (turn == null) reset()
        started = turn ?: now
        if (turn != null && first == null) first = now - turn
    }

    @Synchronized fun note(entry: CommandTrace.Entry) {
        val start = started ?: submitted ?: return
        if (entry.atMs < start || !entry.command.startsWith("phone.") && entry.command != "camera.capture") return
        if (first == null) first = entry.atMs - start
        last = maxOf(last ?: start, entry.atMs + entry.durationMs)
        local += (entry.durationMs - entry.queueMs).coerceAtLeast(0)
        if (entry.command !in setOf("phone.screen", "camera.capture", "phone.operation"))
            steps += entry.steps.size.coerceAtLeast(1)
        if (entry.command !in setOf("phone.screen", "camera.capture", "phone.operation")) unresolved = entry.unverified
        if (entry.recovered) recovered++
    }

    @Synchronized fun finish(now: Long, success: Boolean, interrupted: Boolean = false) {
        val start = started ?: return
        // Exclude the notification's quiet-period timeout after the last completed command.
        val elapsed = ((if (interrupted) now else last ?: now) - start).coerceAtLeast(0)
        recent.value = (listOf(Sample(elapsed, local, steps, success && !unresolved, first, recovered)) + recent.value).take(30)
        reset()
    }

    private fun reset() {
        submitted = null
        started = null
        first = null
        last = null
        local = 0
        steps = 0
        recovered = 0
        unresolved = false
    }
}
