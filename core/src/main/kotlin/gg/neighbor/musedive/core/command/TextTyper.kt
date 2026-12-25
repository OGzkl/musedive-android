// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

/**
 * Puts text into the focused field and checks that the field reads it back (DESIGN.md 6.3). Shared by
 * phone.type and the plan's TYPE step.
 */
class TextTyper(private val phone: PhoneActions, private val clock: Clock) {
    /**
     * [stage] is set when not committed: insert (no method took the text) or erify (it did not read back).
     * [maskedPassword]: set_text was skipped because the field is a filled password field.
     */
    data class Outcome(val method: TypeMethod?, val committed: Boolean, val stage: String? = null, val maskedPassword: Boolean = false)

    private val preferredFallback = object : LinkedHashMap<String, TypeMethod>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TypeMethod>?): Boolean = size > MAX_CACHED_APPS
    }

    /** The field with input focus, waiting briefly (event-driven) for focus to arrive after a tap. */
    suspend fun focused(waitMs: Long = FOCUS_WAIT_MS): TextField? {
        val until = clock.nowMs() + waitMs
        while (true) {
            val seen = phone.lastEventMs()
            phone.focusedField()?.let { return it }
            val left = until - clock.nowMs()
            if (left <= 0) return null
            phone.awaitChange(clock, seen, minOf(POLL_MS, left))
        }
    }

    suspend fun type(start: TextField, text: String, methods: List<TypeMethod>, clear: Boolean): Outcome {
        var field = start
        val window = phone.windowId()
        val pkg = phone.activePackage()
        fun sameWindow() = phone.windowId() == window && phone.activePackage() == pkg
        val key = pkg?.let { "$it/${start.className}/$clear/${TypeMethod.IME in methods}" }
        val preferIme = !clear || listOf("Compose", "WebView", "Flutter").any {
            start.className?.contains(it, ignoreCase = true) == true
        }
        val ordered = orderMethods(key, methods, preferIme)
        var applied: TypeMethod? = null
        var masked = false
        for (method in ordered) {
            if (!sameWindow()) return Outcome(applied, false, "focus")
            if (method == TypeMethod.SET_TEXT && !clear && !TextInsert.canRewrite(field)) {
                masked = true
                continue
            }
            val edit = TextInsert.apply(field, text, clear)
            val ok = when (method) {
                TypeMethod.SET_TEXT -> phone.setText(field, edit.value, edit.caret)
                TypeMethod.PASTE -> phone.paste(field, text, clear)
                TypeMethod.IME -> phone.imeCommit(field, text, clear)
            }
            if (!ok) {
                continue
            }
            applied = method
            val after = readBack(field, method, edit, text)
            if (after == null || !sameWindow() || after.ref != field.ref) return Outcome(method, false, "focus")
            if (TextInsert.committed(method, edit, text, after)) {
                if (key != null && methods.size > 1) synchronized(preferredFallback) { preferredFallback[key] = method }
                return Outcome(method, true)
            }
            // Only set_text can be undone exactly; after a paste or input-method commit another try could type twice.
            if (method != TypeMethod.SET_TEXT || field.password) return Outcome(method, false, "verify")
            if (!phone.setText(field, field.text, field.selectionEnd.coerceAtLeast(0).coerceAtMost(field.text.length)))
                return Outcome(method, false, "verify")
            field = phone.reread(field) ?: return Outcome(method, false, "verify")
            if (field.ref != start.ref || field.text != start.text) return Outcome(method, false, "verify")
        }
        return Outcome(applied, false, if (applied == null) "insert" else "verify", maskedPassword = masked && applied == null)
    }

    private fun orderMethods(pkg: String?, methods: List<TypeMethod>, preferIme: Boolean): List<TypeMethod> {
        if (methods.size <= 1) return methods
        val learned = pkg?.let { synchronized(preferredFallback) { preferredFallback[it] } }
            ?: if (preferIme) TypeMethod.IME else return methods
        if (learned !in methods || methods.first() == learned) return methods
        return listOf(learned) + methods.filter { it != learned }
    }

    /** Fields update a moment after the action; wake early on accessibility events before sleeping the full gap. */
    private suspend fun readBack(field: TextField, method: TypeMethod, edit: TextInsert.Edit, text: String): TextField? {
        var last: TextField? = null
        repeat(VERIFY_READS + 1) { attempt ->
            val seen = phone.lastEventMs()
            last = phone.reread(field) ?: return last
            if (TextInsert.committed(method, edit, text, last)) return last
            if (attempt < VERIFY_READS) phone.awaitChange(clock, seen, VERIFY_GAP_MS)
        }
        return last
    }

    companion object {
        const val FOCUS_WAIT_MS = 1_000L
        const val POLL_MS = 100L
        /** An immediate read and 3 retries up to 120 ms apart: wakes immediately on text-change events. */
        const val VERIFY_READS = 3
        const val VERIFY_GAP_MS = 120L
        private const val MAX_CACHED_APPS = 32
    }
}