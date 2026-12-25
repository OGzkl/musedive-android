// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.plan

import gg.neighbor.musedive.core.command.SystemPage
import gg.neighbor.musedive.core.plan.PilotPlan.Step
import gg.neighbor.musedive.core.plan.PlanChars.isAsciiDigit
import gg.neighbor.musedive.core.plan.PlanChars.isAsciiLetter
import gg.neighbor.musedive.core.plan.PlanChars.isWhitespace
import gg.neighbor.musedive.core.plan.PlanChars.trimmed

/**
 * The text form of a plan (`ADVPILOT 1` … `END`), ported unchanged from MuseDive for iPhone so a plan written for
 * the iPhone parses the same here. Labels are kept as written; they are folded only when compared with the screen.
 */
object PlanText {
    /**
     * [line] counts the lines that carry plan text, the header being 1 (blank pieces and code-fence lines are
     * skipped). It is 0 when the plan as a whole is at fault: nothing in it, no END, too many steps.
     */
    data class ParseError(val line: Int, val reason: Reason) : Exception("plan line $line: ${reason.code}")

    enum class Reason(val code: String) {
        EMPTY("empty"), MISSING_HEADER("missingHeader"), UNSUPPORTED_VERSION("unsupportedVersion"),
        MISSING_END("missingEnd"), TEXT_AFTER_END("textAfterEnd"), UNKNOWN_VERB("unknownVerb"),
        MISSING_ARGUMENT("missingArgument"), UNEXPECTED_ARGUMENT("unexpectedArgument"), TOO_MANY_STEPS("tooManySteps"),
        LABEL_LENGTH("labelLength"), TOO_MANY_ALTERNATIVES("tooManyAlternatives"), BAD_NUMBER("badNumber"),
        NOT_TYPEABLE("notTypeable"),
    }

    private const val HEADER_WORD = "advpilot"
    private const val END_WORD = "end"
    private const val VERSION = "1"
    private const val CODE_FENCE = "```"
    private const val ALTERNATIVE_BAR = '|'
    private const val MAX_ALTERNATIVES = 4
    private const val MAX_LABEL_LENGTH = 40
    private const val MAX_TYPED_LENGTH = 200
    private val WAIT_SECONDS = 0.2..5.0
    private val LINE_BREAKS = setOf('\n', '\r', ';')
    private val STEP_NUMBER_MARKS = setOf('.', ')', ':')

    private enum class Verb { HOME, OPEN, OPEN_PAGE, TAP, SEE, ENSURE, BACK, SCROLL, SCROLL_UNTIL, WAIT, WAIT_UNTIL, TYPE, FILL, ENTER }

    private class Line(val number: Int, text: String) {
        val word: String
        val argument: String

        init {
            val gap = text.indexOfFirst(::isWhitespace).let { if (it < 0) text.length else it }
            word = keyword(text.substring(0, gap))
            argument = trimmed(text.substring(gap))
        }

        fun error(reason: Reason) = ParseError(number, reason)
    }

    fun parse(text: String): PilotPlan {
        val lines = planLines(text)
        val header = lines.firstOrNull() ?: throw ParseError(0, Reason.EMPTY)
        if (header.word != HEADER_WORD) throw header.error(Reason.MISSING_HEADER)
        if (header.argument != VERSION) throw header.error(Reason.UNSUPPORTED_VERSION)
        val steps = mutableListOf<Step>()
        var ended = false
        for (line in lines.drop(1)) {
            if (ended) throw line.error(Reason.TEXT_AFTER_END)
            if (line.word == END_WORD) {
                if (line.argument.isNotEmpty()) throw line.error(Reason.UNEXPECTED_ARGUMENT)
                ended = true
            } else {
                steps += step(line)
            }
        }
        if (!ended) throw ParseError(0, Reason.MISSING_END)
        if (steps.isEmpty()) throw ParseError(0, Reason.EMPTY)
        if (steps.size > PilotPlan.MAX_STEPS) throw ParseError(0, Reason.TOO_MANY_STEPS)
        return PilotPlan(steps)
    }

    fun render(plan: PilotPlan): String = canonicalLines(plan).joinToString("\n")

    fun oneLine(plan: PilotPlan): String = canonicalLines(plan).joinToString("; ")

    private fun planLines(text: String): List<Line> =
        text.split(*LINE_BREAKS.toCharArray())
            .map { withoutStepNumber(trimmed(it)) }
            .filter { it.isNotEmpty() && !it.startsWith(CODE_FENCE) }
            .mapIndexed { i, piece -> Line(i + 1, piece) }

    private fun withoutStepNumber(line: String): String {
        val digits = line.takeWhile(::isAsciiDigit).length
        if (digits !in 1..2) return line
        var rest = digits
        if (rest < line.length && line[rest] in STEP_NUMBER_MARKS) rest++
        var body = rest
        while (body < line.length && isWhitespace(line[body])) body++
        if (body == rest || body >= line.length || !isAsciiLetter(line[body])) return line
        return line.substring(body)
    }

    /** Keywords are plain ASCII: Unicode case mapping would let look-alikes through (KELVIN SIGN lower-cases to "k"). */
    private fun keyword(word: String): String = if (word.all { it.code < 0x80 }) word.lowercase() else word

    private fun step(line: Line): Step {
        val verb = Verb.entries.firstOrNull { it.name.lowercase() == line.word } ?: throw line.error(Reason.UNKNOWN_VERB)
        return when (verb) {
            Verb.HOME -> withoutArgument(Step.Home, line)
            Verb.BACK -> withoutArgument(Step.Back, line)
            Verb.ENTER -> withoutArgument(Step.Enter, line)
            Verb.OPEN -> Step.Open(alternatives(line))
            Verb.OPEN_PAGE -> Step.OpenPage(systemPage(line))
            Verb.TAP -> Step.Tap(alternatives(line))
            Verb.SEE -> Step.See(alternatives(line))
            Verb.ENSURE -> {
                val pair = line.argument.split("->").map { trimmed(it) }
                if (pair.size != 2 || pair.any { '|' in it || PlanChars.length(it) !in 1..MAX_LABEL_LENGTH } ||
                    pair[0].equals(pair[1], ignoreCase = true)) throw line.error(Reason.UNEXPECTED_ARGUMENT)
                Step.Ensure(pair[0], pair[1])
            }
            Verb.SCROLL -> Step.Scroll(direction(line))
            Verb.SCROLL_UNTIL -> Step.ScrollUntil(alternatives(line))
            Verb.WAIT -> Step.Wait(seconds(line))
            Verb.WAIT_UNTIL -> Step.WaitUntil(alternatives(line))
            Verb.TYPE -> Step.Type(typedText(line))
            Verb.FILL -> fillStep(line)
        }
    }

    private fun withoutArgument(step: Step, line: Line): Step {
        if (line.argument.isNotEmpty()) throw line.error(Reason.UNEXPECTED_ARGUMENT)
        return step
    }

    private fun alternatives(line: Line): List<String> {
        if (line.argument.isEmpty()) throw line.error(Reason.MISSING_ARGUMENT)
        val labels = line.argument.split(ALTERNATIVE_BAR).map { unquoted(trimmed(it)) }
        if (labels.size > MAX_ALTERNATIVES) throw line.error(Reason.TOO_MANY_ALTERNATIVES)
        if (!labels.all { PlanChars.length(it) in 1..MAX_LABEL_LENGTH }) throw line.error(Reason.LABEL_LENGTH)
        return labels
    }

    /** Language models like to write `TAP "Battery"`; the quotes are not on the screen. */
    private fun unquoted(label: String): String {
        val chars = PlanChars.graphemes(label)
        if (chars.size < 2 || chars.first() != "\"" || chars.last() != "\"") return label
        return chars.subList(1, chars.size - 1).joinToString("")
    }

    private fun direction(line: Line): PilotPlan.Direction = when (keyword(line.argument)) {
        "down" -> PilotPlan.Direction.DOWN
        "up" -> PilotPlan.Direction.UP
        else -> throw line.error(Reason.MISSING_ARGUMENT)
    }

    private fun seconds(line: Line): Double {
        if (line.argument.isEmpty()) throw line.error(Reason.MISSING_ARGUMENT)
        val seconds = line.argument.takeIf(::isPlainDecimal)?.toDoubleOrNull()
        if (seconds == null || seconds !in WAIT_SECONDS) throw line.error(Reason.BAD_NUMBER)
        return seconds
    }

    /** Stricter than `toDouble`, which also takes "1e0", "+1", ".5", "NaN" and "Infinity". */
    private fun isPlainDecimal(text: String): Boolean {
        val parts = text.split('.')
        return parts.size <= 2 && parts.all { p -> p.isNotEmpty() && p.all(::isAsciiDigit) }
    }

    private fun systemPage(line: Line): SystemPage {
        if (line.argument.isEmpty()) throw line.error(Reason.MISSING_ARGUMENT)
        return SystemPage.parse(unquoted(line.argument)) ?: throw line.error(Reason.UNEXPECTED_ARGUMENT)
    }

    private fun fillStep(line: Line): Step.Fill {
        if (line.argument.isEmpty()) throw line.error(Reason.MISSING_ARGUMENT)
        val sep = line.argument.indexOf("->")
        if (sep < 0) throw line.error(Reason.UNEXPECTED_ARGUMENT)
        val rawLabels = trimmed(line.argument.substring(0, sep))
        val rawText = trimmed(line.argument.substring(sep + 2))
        if (rawLabels.isEmpty() || rawText.isEmpty()) throw line.error(Reason.MISSING_ARGUMENT)
        val labels = rawLabels.split(ALTERNATIVE_BAR).map { unquoted(trimmed(it)) }
        if (labels.size > MAX_ALTERNATIVES) throw line.error(Reason.TOO_MANY_ALTERNATIVES)
        if (!labels.all { PlanChars.length(it) in 1..MAX_LABEL_LENGTH }) throw line.error(Reason.LABEL_LENGTH)
        var text = rawText
        if (text.length >= 2 && text.first() == '"' && text.last() == '"') text = text.substring(1, text.length - 1)
        if (text.isEmpty() || PlanChars.length(text) > MAX_TYPED_LENGTH || text.any { it.code < 0x20 || it.code == 0x7F }) {
            throw line.error(Reason.NOT_TYPEABLE)
        }
        return Step.Fill(labels, text)
    }

    private fun typedText(line: Line): String {
        if (line.argument.isEmpty()) throw line.error(Reason.MISSING_ARGUMENT)
        var text = line.argument
        if (text.length >= 2 && text.first() == '"' && text.last() == '"') text = text.substring(1, text.length - 1)
        if (text.isEmpty() || PlanChars.length(text) > MAX_TYPED_LENGTH || text.any { it.code < 0x20 || it.code == 0x7F }) {
            throw line.error(Reason.NOT_TYPEABLE)
        }
        return text
    }

    private fun canonicalLines(plan: PilotPlan): List<String> =
        listOf("${HEADER_WORD.uppercase()} $VERSION") + plan.steps.map(::canonicalLine) + END_WORD.uppercase()

    private fun canonicalLine(step: Step): String = when (step) {
        Step.Home -> written(Verb.HOME)
        is Step.Open -> written(Verb.OPEN, listed(step.names))
        is Step.OpenPage -> written(Verb.OPEN_PAGE, step.page.wire)
        is Step.Tap -> written(Verb.TAP, listed(step.labels))
        is Step.See -> written(Verb.SEE, listed(step.labels))
        is Step.Ensure -> written(Verb.ENSURE, "${step.control} -> ${step.goal}")
        Step.Back -> written(Verb.BACK)
        is Step.Scroll -> written(Verb.SCROLL, step.direction.name)
        is Step.ScrollUntil -> written(Verb.SCROLL_UNTIL, listed(step.labels))
        is Step.Wait -> written(Verb.WAIT, decimal(step.seconds))
        is Step.WaitUntil -> written(Verb.WAIT_UNTIL, listed(step.labels))
        // Always quoted: outer spaces, or a text that itself starts and ends with a quote, would not survive parse otherwise.
        is Step.Type -> written(Verb.TYPE, "\"${step.text}\"")
        is Step.Fill -> written(Verb.FILL, "${listed(step.labels)} -> \"${step.text}\"")
        Step.Enter -> written(Verb.ENTER)
    }

    private fun written(verb: Verb, argument: String? = null) = listOfNotNull(verb.name, argument).joinToString(" ")

    private fun listed(alternatives: List<String>) = alternatives.joinToString(" $ALTERNATIVE_BAR ")

    private fun decimal(seconds: Double): String = seconds.toString().removeSuffix(".0")
}
