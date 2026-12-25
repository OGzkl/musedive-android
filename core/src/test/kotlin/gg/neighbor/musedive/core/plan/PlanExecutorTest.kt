// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.plan

import gg.neighbor.musedive.core.command.FakeClock
import gg.neighbor.musedive.core.command.FakePhone
import gg.neighbor.musedive.core.command.OwnerPolicy
import gg.neighbor.musedive.core.command.TextField
import gg.neighbor.musedive.core.plan.RunReport.Outcome
import gg.neighbor.musedive.core.plan.RunReport.Reason
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest

class PlanExecutorTest {
    @Test fun conditionalNavigationSkipsCompletedAndVerifiesNewPages() = runTest {
        val text = "ADVPILOT 1;ENSURE 通讯录 -> 新的朋友;END"
        assertEquals(PlanText.parse(text), PlanText.parse(PlanText.render(PlanText.parse(text))))
        phone.show("通讯录" to (60.0 to 600.0))
        phone.onTap = { _, _ -> phone.show("新的朋友" to (80.0 to 80.0)) }
        assertEquals(Outcome.VERIFIED, run(text).outcome)
        assertEquals(Outcome.VERIFIED, run(text).outcome)
        assertEquals(1, phone.taps.size)
    }

    @Test fun conditionalNavigationDoesNotReplayOrGuess() = runTest {
        val text = "ADVPILOT 1;ENSURE Open -> Results;END"
        phone.show("Open" to (10.0 to 80.0), "Open" to (40.0 to 160.0))
        assertEquals(Reason.LABEL_AMBIGUOUS, run(text).reason)
        assertEquals(0, phone.taps.size)
        phone.show("Open" to (10.0 to 80.0))
        assertEquals(Reason.NOT_SEEN, run(text).reason)
        assertEquals(1, phone.taps.size)
        phone.onTap = { _, _ -> phone.pkg = "other"; phone.show("Results" to (1.0 to 1.0)) }
        assertEquals(Reason.POLICY, run(text).reason)
    }
    @Test fun sameScreenAndTargetCannotLoop() = runTest {
        phone.show("Open" to (80.0 to 80.0))
        assertEquals(Reason.NO_EFFECT, run("ADVPILOT 1;TAP Open;TAP Open;END").reason)
        assertEquals(1, phone.taps.size)
    }

    private val clock = FakeClock()
    private val phone = FakePhone(clock)
    private var policy = OwnerPolicy()
    private val executor = PlanExecutor(phone, clock, owner = { policy })

    private suspend fun run(text: String) = executor.run(PlanText.parse(text), clock.now + 60_000)

    @Test
    fun fastTapRequiresChangedScreenAndExpectedTarget() = runTest {
        phone.speed = gg.neighbor.musedive.core.command.ActionSpeed.FAST
        phone.show("Open" to (80.0 to 80.0))
        phone.onTap = { _, _ -> phone.show("Next" to (80.0 to 80.0)) }
        val start = clock.now
        assertEquals(Outcome.VERIFIED, run("ADVPILOT 1;TAP Open;SEE Next;END").outcome)
        assertEquals(125L, clock.now - start)
        assertEquals(Reason.NOT_SEEN, run("ADVPILOT 1;TAP Next;SEE Next;END").reason)
    }

    @Test
    fun homeAndOpenCheckThemselves() = runTest {
        val start = clock.now
        val report = run("ADVPILOT 1\nHOME\nOPEN Nope | Chrome\nEND")
        assertEquals(Outcome.VERIFIED, report.outcome)
        assertEquals(listOf("com.android.chrome"), phone.launched)
        assertEquals(500L, clock.now - start)
        assertEquals(Reason.APP_NOT_FOUND, run("ADVPILOT 1\nOPEN Nope\nEND").reason)
    }

    @Test
    fun seeMustFindTheLabelOnAChangedScreen() = runTest {
        phone.show("Save" to (100.0 to 100.0))
        val nothing = run("ADVPILOT 1\nTAP Save\nSEE Save\nEND")
        assertEquals(Reason.NOT_SEEN, nothing.reason)
        assertEquals(1, nothing.failedStep)
        phone.onTap = { _, _ -> phone.show("Saved" to (100.0 to 100.0)) }
        phone.show("Save" to (100.0 to 100.0))
        assertEquals(Outcome.VERIFIED, run("ADVPILOT 1\nTAP Save\nSEE Saved\nEND").outcome)
    }

    @Test
    fun tapsNeedOneClearTarget() = runTest {
        phone.show("OK" to (100.0 to 100.0), "OK" to (100.0 to 400.0))
        assertEquals(Reason.LABEL_AMBIGUOUS, run("ADVPILOT 1\nTAP OK\nEND").reason)
        assertEquals(Reason.LABEL_NOT_FOUND, run("ADVPILOT 1\nTAP Cancel\nEND").reason)
    }

    @Test
    fun typingAndEnterAreLeftUncheckedWithoutSee() = runTest {
        phone.field = TextField("", -1, -1)
        val report = run("ADVPILOT 1\nTYPE hello\nENTER\nEND")
        assertEquals(Reason.NOTHING_CHECKED, report.reason)
        assertEquals("hello", phone.field!!.text)
        assertEquals(
            "plan not verified (nothingChecked): every step ran (2 in all), but the last action was not checked with SEE. " +
                "Look with phone.screen before running any of them again.",
            report.failureText(2),
        )
    }

    @Test
    fun theOwnersBlocksAndPauseStopAPlan() = runTest {
        policy = OwnerPolicy(blockedPackages = setOf("com.android.chrome"))
        val open = run("ADVPILOT 1\nOPEN Chrome\nEND")
        assertEquals(Reason.POLICY, open.reason)
        assertEquals(0, open.failedStep)
        assertEquals(emptyList(), phone.launched)

        // A tap that lands in a blocked app: the next step does not read it.
        phone.show("Link" to (100.0 to 100.0))
        phone.onTap = { _, _ ->
            phone.pkg = "com.android.chrome"
            phone.show("Search" to (100.0 to 100.0))
        }
        val landed = run("ADVPILOT 1\nTAP Link\nTAP Search\nEND")
        assertEquals(Reason.POLICY, landed.reason)
        assertEquals(1, landed.failedStep)
        assertEquals(1, phone.taps.size)

        policy = OwnerPolicy(paused = true)
        phone.pkg = "com.example.app"
        assertEquals(Reason.POLICY, run("ADVPILOT 1\nHOME\nEND").reason)
        assertEquals(emptyList(), phone.globals)
    }

    @Test
    fun deadlineAndCancelStopTheRun() = runTest {
        phone.show("A" to (100.0 to 100.0))
        assertEquals(Reason.DEADLINE, executor.run(PlanText.parse("ADVPILOT 1\nWAIT 1\nSEE B\nEND"), clock.now + 500).reason)
        val stopped = PlanExecutor(phone, clock).also { it.cancel() }
        assertEquals(Reason.CANCELLED, stopped.run(PlanText.parse("ADVPILOT 1\nHOME\nEND"), clock.now + 60_000).reason)
    }
}
