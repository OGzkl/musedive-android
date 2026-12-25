// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.plan

import gg.neighbor.musedive.core.command.SystemPage
import java.text.BreakIterator

/** A short script for the phone: each step is carried out and checked on the screen before the next one starts. */
data class PilotPlan(val steps: List<Step>) {
    enum class Direction { DOWN, UP }

    sealed class Step {
        data object Home : Step()
        /** Every name is an acceptable label of the result. */
        data class Open(val names: List<String>) : Step()
        /** Tier-0 direct Settings sub-page jump (zero intermediate navigation steps). */
        data class OpenPage(val page: SystemPage) : Step()
        data class Tap(val labels: List<String>) : Step()
        data class Ensure(val control: String, val goal: String) : Step()
        data class See(val labels: List<String>) : Step()
        data object Back : Step()
        data class Scroll(val direction: Direction) : Step()
        /** Scroll down until one of [labels] appears on screen (up to 8 scrolls, stops at end of list). */
        data class ScrollUntil(val labels: List<String>) : Step()
        /** Event-driven wait until one of [labels] appears on screen (replaces blind WAIT N). */
        data class WaitUntil(val labels: List<String>) : Step()
        data class Wait(val seconds: Double) : Step()
        data class Type(val text: String) : Step()
        /** Tap [labels] to focus a field and immediately type [text] without an intermediate full settle. */
        data class Fill(val labels: List<String>, val text: String) : Step()
        data object Enter : Step()
    }

    companion object {
        const val MAX_STEPS = 16
    }
}

/**
 * Text as the Swift original measures it: user-perceived characters (extended grapheme clusters, so a kana with
 * its voicing mark is one), and the Unicode White_Space property for spaces. Kotlin's `isWhitespace` differs
 * (it takes U+001C..U+001F and misses U+0085), so the set is spelled out.
 */
internal object PlanChars {
    fun isWhitespace(c: Char): Boolean = when (c.code) {
        in 0x09..0x0D, 0x20, 0x85, 0xA0, 0x1680, in 0x2000..0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000 -> true
        else -> false
    }

    fun graphemes(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val it = BreakIterator.getCharacterInstance()
        it.setText(text)
        val out = mutableListOf<String>()
        var start = it.first()
        var end = it.next()
        while (end != BreakIterator.DONE) {
            out += text.substring(start, end)
            start = end
            end = it.next()
        }
        return out
    }

    fun length(text: String): Int = graphemes(text).size

    fun trimmed(text: String): String {
        val first = text.indexOfFirst { !isWhitespace(it) }
        if (first < 0) return ""
        val last = text.indexOfLast { !isWhitespace(it) }
        return text.substring(first, last + 1)
    }

    fun isAsciiDigit(c: Char) = c in '0'..'9'

    fun isAsciiLetter(c: Char) = c in 'a'..'z' || c in 'A'..'Z'
}
