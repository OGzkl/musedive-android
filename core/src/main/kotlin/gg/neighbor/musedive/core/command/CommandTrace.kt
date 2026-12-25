// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * The last commands for the details screen: name, outcome and time only. Never screen text, typed text, app
 * names or coordinates (DESIGN.md 7.3).
 */
class CommandTrace(private val keep: Int = 30) {
    val tasks = TaskMetrics()
    data class Entry(val command: String, val ok: Boolean, val code: String, val durationMs: Long, val atMs: Long,
        val queueMs: Long = 0, val readMs: Long = 0, val settleMs: Long = 0, val imageMs: Long = 0, val uploadMs: Long = 0,
        val steps: List<Long> = emptyList(), val captures: Int = 0, val encodes: Int = 0, val imageBytes: Int = 0,
        val source: String = "", val observations: Int = 0, val handoffs: Int = 0,
        val reused: Boolean = false, val recognitionMs: Long = 0, val recovered: Boolean = false,
        val visionMs: Long = 0, val screenReads: Int = 0, val unverified: Boolean = false)

    data class Summary(
        val count: Int,
        val okCount: Int,
        val p50Ms: Long,
        val p95Ms: Long,
        val readP50Ms: Long,
        val settleP50Ms: Long,
    )

    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()

    fun note(entry: Entry) {
        tasks.note(entry)
        _entries.update { (listOf(entry) + it).take(keep) }
    }

    fun summary(): Summary {
        val list = _entries.value
        if (list.isEmpty()) return Summary(0, 0, 0, 0, 0, 0)
        val durations = list.map { it.durationMs }.sorted()
        val reads = list.filter { it.readMs > 0 }.map { it.readMs }.sorted()
        val settles = list.filter { it.settleMs > 0 }.map { it.settleMs }.sorted()
        return Summary(
            count = list.size,
            okCount = list.count { it.ok },
            p50Ms = percentile(durations, 50),
            p95Ms = percentile(durations, 95),
            readP50Ms = percentile(reads, 50),
            settleP50Ms = percentile(settles, 50),
        )
    }

    private fun percentile(sorted: List<Long>, p: Int): Long {
        if (sorted.isEmpty()) return 0L
        val idx = ((sorted.size * p + 99) / 100 - 1).coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }

    companion object {
        private val clauseEnd = Regex("[:(]|\\. ")

        /**
         * A short outcome code for an error message: its first three words before any value it quotes, so that
         * "could not open <app>: …" keeps no app name.
         */
        fun code(error: String?): String {
            if (error == null) return "ok"
            val head = error.split(clauseEnd).first().trim()
            return head.split(' ').filter { it.isNotEmpty() }.take(3).joinToString(" ")
        }
    }
}
