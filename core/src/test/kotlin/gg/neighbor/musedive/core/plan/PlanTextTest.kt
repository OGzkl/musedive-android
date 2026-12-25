// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.plan

import gg.neighbor.musedive.core.plan.PilotPlan.Direction.DOWN
import gg.neighbor.musedive.core.plan.PilotPlan.Direction.UP
import gg.neighbor.musedive.core.plan.PilotPlan.Step
import gg.neighbor.musedive.core.plan.PlanText.ParseError
import gg.neighbor.musedive.core.plan.PlanText.Reason
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Port of MuseDive for iPhone's Tests/PlanTextTests.swift: a plan must parse the same on both phones. */
class PlanTextTest {
    @Test fun targetedInputIsOneStep() {
        expectSteps(planText("FILL 搜索 -> \"关键词\""), Step.Fill(listOf("搜索"), "关键词"))
        expectSteps(planText("TYPE \"搜索\" \"关键词\""), Step.Type("搜索\" \"关键词"))
    }

    private fun planText(vararg steps: String) = (listOf("ADVPILOT 1") + steps + "END").joinToString("\n")
    private fun planText(steps: List<String>) = planText(*steps.toTypedArray())

    private fun expectPlan(text: String, plan: PilotPlan, message: String = "") = assertEquals(plan, PlanText.parse(text), message)
    private fun expectSteps(text: String, vararg steps: Step, message: String = "") = expectPlan(text, PilotPlan(steps.toList()), message)
    private fun expectFailure(text: String, line: Int, reason: Reason, message: String = "") =
        assertEquals(ParseError(line, reason), assertFailsWith<ParseError>(message) { PlanText.parse(text) }, message)

    private val exampleText = "ADVPILOT 1\nOPEN Settings | 設定\nTAP Battery | バッテリー\nSEE Battery Health | バッテリーの状態 | Low Power Mode\nEND"
    private val exampleOneLine = "ADVPILOT 1; OPEN Settings | 設定; TAP Battery | バッテリー; SEE Battery Health | バッテリーの状態 | Low Power Mode; END"
    private val examplePlan = PilotPlan(listOf(
        Step.Open(listOf("Settings", "設定")),
        Step.Tap(listOf("Battery", "バッテリー")),
        Step.See(listOf("Battery Health", "バッテリーの状態", "Low Power Mode")),
    ))
    private val longestLabel = "x".repeat(40)
    private val longestKanaLabel = "ｶﾞ".repeat(40)
    private val longestText = "a".repeat(200)

    @Test
    fun verbsAndCase() {
        expectPlan(exampleText, examplePlan, "the spec's example")
        expectPlan(exampleOneLine, examplePlan, "the same plan on one line")
        expectSteps(planText("HOME", "OPEN App Store", "TAP Developer", "SEE Battery Health", "BACK", "SCROLL DOWN", "SCROLL UP",
            "WAIT 2", "WAIT 0.5", "TYPE hello", "ENTER"),
            Step.Home, Step.Open(listOf("App Store")), Step.Tap(listOf("Developer")), Step.See(listOf("Battery Health")), Step.Back,
            Step.Scroll(DOWN), Step.Scroll(UP), Step.Wait(2.0), Step.Wait(0.5), Step.Type("hello"), Step.Enter)
        expectSteps("advpilot 1\nhome\nOpen Settings\ntAp Battery\nsee Battery\nBack\nscroll Down\nScRoLl up\nwait 1\nType hi\nenter\nend",
            Step.Home, Step.Open(listOf("Settings")), Step.Tap(listOf("Battery")), Step.See(listOf("Battery")), Step.Back,
            Step.Scroll(DOWN), Step.Scroll(UP), Step.Wait(1.0), Step.Type("hi"), Step.Enter)
        for (line in listOf("FOO", "CLICK Battery", "SWIPE UP", "TAP: Battery", "OPEN|Settings", "ＨＯＭＥ", "ſee Battery", "waıt 1", "BACK")) {
            expectFailure(planText("HOME", line), 3, Reason.UNKNOWN_VERB, "not a verb: $line")
        }
        expectSteps("ADVPILOT \t 1\nWAIT   2\nSCROLL \t　DOWN\nTYPE   hi\nEND", Step.Wait(2.0), Step.Scroll(DOWN), Step.Type("hi"))
    }

    @Test
    fun lineBreaksAndPieces() {
        expectPlan(exampleText.replace("\n", "\r\n"), examplePlan, "CRLF")
        expectPlan(exampleText.replace("\n", "\r"), examplePlan, "CR alone")
        expectPlan("\n\n \t" + exampleText.replace("\n", " \t\n\n;;\r\n　 ") + " \n;\n", examplePlan, "blank pieces dropped")
        expectPlan("ADVPILOT 1;OPEN Settings | 設定\nTAP Battery | バッテリー;;SEE Battery Health | バッテリーの状態 | Low Power Mode\r\nEND;", examplePlan)
        for (c in listOf('\u000B', '\u000C', '\u0085', ' ', ' ')) {
            expectFailure("ADVPILOT 1${c}HOME${c}END", 1, Reason.UNSUPPORTED_VERSION, "U+%04X is a space, not a line break".format(c.code))
        }
    }

    @Test
    fun stepNumbersAndCodeFences() {
        expectPlan("1. ADVPILOT 1\n2. OPEN Settings | 設定\n3. TAP Battery | バッテリー\n4. SEE Battery Health | バッテリーの状態 | Low Power Mode\n5. END", examplePlan)
        for (number in listOf("1.", "2)", "3:", "4", "12.", "07)", "9. \t")) expectSteps(planText("$number TAP Battery"), Step.Tap(listOf("Battery")))
        expectSteps(planText("3. WAIT 2", "4 wait 0.5", "TAP 1. Battery", "SEE 2 | 3) x"),
            Step.Wait(2.0), Step.Wait(0.5), Step.Tap(listOf("1. Battery")), Step.See(listOf("2", "3) x")))
        for (line in listOf("123. HOME", "1.HOME", "1.. HOME", "1 2 HOME", "1. 2. HOME", "3.", "2 0.5", "4) | x", "5- HOME", "１. HOME", "1. 設定", "6. ```")) {
            expectFailure(planText(line), 2, Reason.UNKNOWN_VERB, "not a step number: $line")
        }
        expectPlan("```\n$exampleText\n```", examplePlan)
        expectPlan("```text\n$exampleText\n```\n", examplePlan)
        expectPlan("  ```advpilot  \r\n$exampleText\r\n  ```  ", examplePlan)
        expectPlan("```; $exampleOneLine; ```", examplePlan)
        expectFailure("```\nADVPILOT 1\nHOME\nTAP\nEND\n```", 3, Reason.MISSING_ARGUMENT)
        expectFailure("```\nADVPILOT 1\nHOME\n```", 0, Reason.MISSING_END)
        expectFailure("```\nADVPILOT 1\nHOME\nEND\n```\nDone.", 4, Reason.TEXT_AFTER_END)
        expectFailure("```\n```", 0, Reason.EMPTY)
        expectFailure("Here is the plan:\n```\nADVPILOT 1\nHOME\nEND\n```", 1, Reason.MISSING_HEADER)
    }

    @Test
    fun headerEndAndLimits() {
        expectFailure("", 0, Reason.EMPTY)
        expectFailure(" \n\r\n ; \t", 0, Reason.EMPTY)
        expectFailure("HOME\nEND", 1, Reason.MISSING_HEADER)
        expectFailure("\n\nOPEN Settings\nADVPILOT 1\nEND", 1, Reason.MISSING_HEADER)
        expectFailure("ADVPILOT1\nHOME\nEND", 1, Reason.MISSING_HEADER)
        expectFailure("ＡＤＶＰＩＬＯＴ 1\nHOME\nEND", 1, Reason.MISSING_HEADER)
        for (v in listOf("2", "0", "1.0", "01", "1 2", "v1", "one", "１", "")) expectFailure("ADVPILOT $v\nHOME\nEND", 1, Reason.UNSUPPORTED_VERSION, "version '$v'")
        expectFailure("1. ADVPILOT 2\nHOME\nEND", 1, Reason.UNSUPPORTED_VERSION)
        expectFailure(planText("HOME", "ADVPILOT 1"), 3, Reason.UNKNOWN_VERB)
        expectFailure("ADVPILOT 1\nHOME", 0, Reason.MISSING_END)
        expectFailure("ADVPILOT 1", 0, Reason.MISSING_END)
        expectFailure("ADVPILOT 1\nHOME\nEND\nBACK", 4, Reason.TEXT_AFTER_END)
        expectFailure("ADVPILOT 1\nHOME\nEND\n\nEND", 4, Reason.TEXT_AFTER_END)
        expectFailure("ADVPILOT 1\nHOME\nEND\n???\nBACK", 4, Reason.TEXT_AFTER_END)
        expectFailure("ADVPILOT 1\nHOME\nEND now", 3, Reason.UNEXPECTED_ARGUMENT)
        expectFailure("ADVPILOT 1\nHOME\nENDED", 3, Reason.UNKNOWN_VERB)
        assertEquals(16, PilotPlan.MAX_STEPS)
        expectFailure("ADVPILOT 1\nEND", 0, Reason.EMPTY)
        assertEquals(16, PlanText.parse(planText(List(16) { "HOME" })).steps.size)
        expectFailure(planText(List(17) { "HOME" }), 0, Reason.TOO_MANY_STEPS)
        expectFailure("ADVPILOT 1\n" + List(17) { "HOME" }.joinToString("\n"), 0, Reason.MISSING_END)
        expectFailure(planText("HOME", "FOO", "TAP"), 3, Reason.UNKNOWN_VERB)
        expectFailure("ADVPILOT 1\n\n  \nHOME\n\n\nFOO\nEND", 3, Reason.UNKNOWN_VERB)
        expectFailure("ADVPILOT 1; HOME; BACK; TAP; END", 4, Reason.MISSING_ARGUMENT)
        expectFailure("ADVPILOT 1\r\nHOME\r\nFOO\r\nEND\r\n", 3, Reason.UNKNOWN_VERB)
        expectFailure("ADVPILOT 1\nFOO", 2, Reason.UNKNOWN_VERB)
        for (verb in listOf("HOME", "BACK", "ENTER")) expectFailure(planText("HOME", "$verb now"), 3, Reason.UNEXPECTED_ARGUMENT)
        for (verb in listOf("OPEN", "TAP", "SEE", "SCROLL", "WAIT", "TYPE")) expectFailure(planText("HOME", "BACK", verb), 4, Reason.MISSING_ARGUMENT)
    }

    @Test
    fun labelsAndAlternatives() {
        expectSteps(planText("SEE a|b |  c  |d"), Step.See(listOf("a", "b", "c", "d")))
        expectSteps(planText("TAP ab | 設定", "OPEN X"), Step.Tap(listOf("ab", "設定")), Step.Open(listOf("X")))
        for (argument in listOf("+", "Battery | x", "設 | Battery", "\"x\"")) PlanText.parse(planText("TAP $argument"))
        expectSteps(planText("SEE $longestLabel | $longestKanaLabel"), Step.See(listOf(longestLabel, longestKanaLabel)),
            message = "40 characters; a kana with its voicing mark is one character")
        for (verb in listOf("OPEN", "TAP", "SEE")) {
            expectFailure(planText("$verb a | b | c | d | e"), 2, Reason.TOO_MANY_ALTERNATIVES)
            expectFailure(planText("$verb a | b | c | d | ${longestLabel}x"), 2, Reason.TOO_MANY_ALTERNATIVES)
            expectFailure(planText("$verb a | ${longestLabel}x"), 2, Reason.LABEL_LENGTH)
            expectFailure(planText("$verb a | ${longestKanaLabel}ｶﾞ"), 2, Reason.LABEL_LENGTH)
            expectFailure(planText("$verb a | | b"), 2, Reason.LABEL_LENGTH)
            expectFailure(planText("$verb a |"), 2, Reason.LABEL_LENGTH)
            expectFailure(planText("$verb |"), 2, Reason.LABEL_LENGTH)
        }
        expectSteps(planText("TAP Ｂａｔｔｅｒｙ　１００％ | ﾊﾞｯﾃﾘｰ | BaTTery  Health"), Step.Tap(listOf("Ｂａｔｔｅｒｙ　１００％", "ﾊﾞｯﾃﾘｰ", "BaTTery  Health")))
        expectSteps(planText("TAP \"Battery\"", "SEE \"a\" | \"b\"", "OPEN \"App Store\""),
            Step.Tap(listOf("Battery")), Step.See(listOf("a", "b")), Step.Open(listOf("App Store")))
        expectSteps(planText("TAP \"Battery", "SEE 5\" | \""), Step.Tap(listOf("\"Battery")), Step.See(listOf("5\"", "\"")))
        expectSteps(planText("SEE 設定｜一般；情報"), Step.See(listOf("設定｜一般；情報")))
        expectSteps(planText("TAP　設定　|　一般　", "TAP\tBattery"), Step.Tap(listOf("設定", "一般")), Step.Tap(listOf("Battery")))
        expectSteps(planText("SEE か |゙き"), Step.See(listOf("か", "゙き")))
        expectSteps(planText("OPEN 設定 | Settings", "OPEN 設定", "TAP 設定", "SEE 設定"),
            Step.Open(listOf("設定", "Settings")), Step.Open(listOf("設定")), Step.Tap(listOf("設定")), Step.See(listOf("設定")))
    }

    @Test
    fun scrollWaitAndType() {
        for (argument in listOf("LEFT", "DOWN UP", "DOWN 3", "DOWN|UP", "ｄｏｗｎ", "下")) expectFailure(planText("SCROLL $argument"), 2, Reason.MISSING_ARGUMENT)
        expectFailure(planText("SCROLLDOWN"), 2, Reason.UNKNOWN_VERB)
        for ((text, seconds) in listOf("0.2" to 0.2, "5" to 5.0, "5.0" to 5.0, "2" to 2.0, "0.50" to 0.5, "1.25" to 1.25)) {
            expectSteps(planText("WAIT $text"), Step.Wait(seconds))
        }
        for (text in listOf("0", "0.1", "0.19", "5.01", "6", "60", "-1", "+1", "1e0", "0x1", "nan", "inf", "2s", "2 s", "1,5", ".5", "5.", "1.2.3", "２", "two")) {
            expectFailure(planText("WAIT $text"), 2, Reason.BAD_NUMBER, "WAIT $text")
        }
        val printable = (0x21..0x7E).map { it.toChar() }.filter { it != ';' }.joinToString("")
        expectSteps(planText("TYPE hello world", "TYPE \"hello world\"", "TYPE \"  padded \"", "TYPE \"say \"hi\"\"", "TYPE \"a\" + \"b", "TYPE \"", "TYPE \"x"),
            Step.Type("hello world"), Step.Type("hello world"), Step.Type("  padded "), Step.Type("say \"hi\""),
            Step.Type("\"a\" + \"b"), Step.Type("\""), Step.Type("\"x"))
        expectSteps(planText("TYPE " + printable.take(48), "TYPE " + printable.drop(48)), Step.Type(printable.take(48)), Step.Type(printable.drop(48)))
        expectSteps(planText("TYPE $longestText", "TYPE \"$longestText\""), Step.Type(longestText), Step.Type(longestText))
        expectFailure(planText("TYPE ${longestText}a"), 2, Reason.NOT_TYPEABLE)
        expectFailure(planText("TYPE \"\""), 2, Reason.NOT_TYPEABLE)
        expectSteps(planText("TYPE こんにちは😊", "TYPE café", "TYPE \"おはよう LINE\""), Step.Type("こんにちは😊"), Step.Type("café"), Step.Type("おはよう LINE"))
        for (text in listOf("a\tb", "a\u007Fb")) expectFailure(planText("TYPE $text"), 2, Reason.NOT_TYPEABLE)
        expectFailure(planText("TYPE a;b"), 3, Reason.UNKNOWN_VERB)
    }

    @Test
    fun renderRoundTrips() {
        val everyStep = PilotPlan(listOf(
            Step.Home, Step.Open(listOf("設定", "App Store")), Step.Tap(listOf("Ｂａｔｔｅｒｙ　１００％", "a  b", "1. Battery", "END")),
            Step.See(listOf(longestLabel, longestKanaLabel, "゙き")), Step.Back, Step.Scroll(DOWN), Step.Scroll(UP),
            Step.Wait(0.2), Step.Wait(5.0), Step.Wait(0.1 + 0.2),
            Step.Type("  \"quoted\" | #1  "), Step.Type("\""), Step.Type("\"\""), Step.Type(" "), Step.Type(longestText), Step.Enter,
        ))
        assertEquals(PilotPlan.MAX_STEPS, everyStep.steps.size)
        for (plan in listOf(examplePlan, everyStep)) {
            expectPlan(PlanText.render(plan), plan, "render round trip")
            expectPlan(PlanText.oneLine(plan), plan, "oneLine round trip")
            assertEquals(PlanText.render(plan).replace("\n", "; "), PlanText.oneLine(plan))
        }
        for (tenths in 2..50) {
            val plan = PilotPlan(listOf(Step.Wait(tenths / 10.0)))
            assertEquals(plan, PlanText.parse(PlanText.render(plan)), "WAIT ${tenths / 10.0}")
        }
        assertEquals(exampleText, PlanText.render(examplePlan))
        assertEquals(exampleOneLine, PlanText.oneLine(examplePlan))
        assertEquals("ADVPILOT 1\nHOME\nBACK\nSCROLL DOWN\nSCROLL UP\nWAIT 2\nWAIT 0.5\nTYPE \"hello world\"\nENTER\nEND",
            PlanText.render(PilotPlan(listOf(Step.Home, Step.Back, Step.Scroll(DOWN), Step.Scroll(UP), Step.Wait(2.0), Step.Wait(0.5),
                Step.Type("hello world"), Step.Enter))))
        assertEquals("ADVPILOT 1\nOPEN Settings | 設定\nWAIT 2.5\nTYPE \"hi\"\nEND",
            PlanText.render(PlanText.parse("```\n1. advpilot 1\n2. open  Settings|設定 \n3. wait 2.50\n4. type hi\n5. end\n```")))
    }
}
