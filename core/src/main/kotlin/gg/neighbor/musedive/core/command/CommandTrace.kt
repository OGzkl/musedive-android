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
    data class Entry(val command: String, val ok: Boolean, val code: String, val durationMs: Long, val atMs: Long,
        val queueMs: Long = 0, val readMs: Long = 0, val imageMs: Long = 0, val uploadMs: Long = 0,
        val steps: List<Long> = emptyList(), val captures: Int = 0, val encodes: Int = 0, val imageBytes: Int = 0,
        val source: String = "", val observations: Int = 0, val handoffs: Int = 0,
        val reused: Boolean = false, val recognitionMs: Long = 0)

    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()

    fun note(entry: Entry) = _entries.update { (listOf(entry) + it).take(keep) }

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
