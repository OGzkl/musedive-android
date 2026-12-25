// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

import java.util.Locale

/** How `phone.type` puts text into a field. */
enum class TypeMethod(val wire: String) {
    SET_TEXT("set_text"),
    PASTE("paste"),
    IME("ime");

    companion object {
        /**
         * The methods to try, in order, for the `method` Muse asked for. iPhone names still work:
         * `keyboard_ext` → set_text, `clipboard_hop` → paste, `hid`/`romaji` → ime (set_text without the input
         * method). Null for an unknown name.
         */
        fun chain(requested: String?, imeAccess: Boolean): List<TypeMethod>? {
            val auto = if (imeAccess) listOf(SET_TEXT, IME, PASTE) else listOf(SET_TEXT, PASTE)
            return when (requested?.trim()?.lowercase(Locale.ROOT)?.ifEmpty { null } ?: "auto") {
                "auto" -> auto
                "set_text", "keyboard_ext" -> listOf(SET_TEXT)
                "paste", "clipboard_hop" -> listOf(PASTE)
                "ime", "hid", "romaji" -> if (imeAccess) listOf(IME) else listOf(SET_TEXT)
                else -> null
            }
        }
    }
}

/** The field's new value as typing would leave it: the selection replaced, or the text inserted at the caret. */
object TextInsert {
    data class Edit(val value: String, val caret: Int)

    fun apply(field: TextField, text: String, clear: Boolean): Edit {
        if (clear) return Edit(text, text.length)
        val current = field.text
        val end = if (field.selectionEnd in 0..current.length) field.selectionEnd else current.length
        val start = if (field.selectionStart in 0..end) field.selectionStart else end
        return Edit(current.substring(0, start) + text + current.substring(end), start + text.length)
    }

    /** The value after one Backspace: the selection removed, or the character (a whole emoji) before the caret. */
    fun backspace(field: TextField): Edit? {
        val current = field.text
        val end = if (field.selectionEnd in 0..current.length) field.selectionEnd else current.length
        val start = if (field.selectionStart in 0..end) field.selectionStart else end
        if (start != end) return Edit(current.substring(0, start) + current.substring(end), start)
        if (end == 0) return null
        val before = Character.offsetByCodePoints(current, end, -1)
        return Edit(current.substring(0, before) + current.substring(end), before)
    }

    /**
     * Whether the field's whole value may be set from what it reads. A filled password field reads as its mask
     * ("••••"), so setting it from that would replace the password with dots.
     */
    fun canRewrite(field: TextField): Boolean = !field.password || field.text.isEmpty()

    /** Whether the field reads back what was typed. Password fields only show their length. */
    fun committed(method: TypeMethod, expected: Edit, typed: String, after: TextField): Boolean = when {
        after.password -> after.text.isEmpty() || after.text.length >= expected.value.length
        method == TypeMethod.SET_TEXT -> after.text == expected.value
        else -> after.text.contains(typed)
    }
}
