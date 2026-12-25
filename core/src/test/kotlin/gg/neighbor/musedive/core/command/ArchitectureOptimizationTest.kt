// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.command

import gg.neighbor.musedive.core.plan.PilotPlan
import gg.neighbor.musedive.core.plan.PlanExecutor
import gg.neighbor.musedive.core.plan.PlanText
import gg.neighbor.musedive.core.plan.RunReport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class ArchitectureOptimizationTest {
    private fun params(vararg pairs: Pair<String, Any>) = JsonObject(pairs.associate { (k, v) ->
        k to when (v) {
            is String -> JsonPrimitive(v)
            is Number -> JsonPrimitive(v)
            is Boolean -> JsonPrimitive(v)
            else -> error("unsupported")
        }
    })

    @Test
    fun semanticFreshnessToleratesTickingClockWhileStrictModeRejectsIt() = runTest {
        val clock = FakeClock()
        val phone = FakePhone(clock)
        var strict = false
        val wrapped = object : PhoneActions by phone {
            override val strictFreshness: Boolean get() = strict
        }
        val dispatcher = PhoneDispatcher(wrapped, clock)

        // Dynamic video / countdown screen: timer ticks from 00:15 -> 00:16, bumping lastEventMs
        phone.show("点赞" to (100.0 to 300.0), "00:15" to (200.0 to 100.0))
        val obs = dispatcher.handle("phone.screen", params("detailed" to true))["payload"]!!
            .jsonObject["observation_id"]!!.jsonPrimitive.content
        clock.sleep(200)
        phone.show("点赞" to (100.0 to 300.0), "00:16" to (200.0 to 100.0))

        // Semantic mode (default) succeeds without false-positive stale observation!
        val ok = dispatcher.handle("phone.tap", params("label" to "点赞", "observation_id" to obs))
        assertTrue(ok["ok"]!!.jsonPrimitive.boolean, "semantic freshness should tolerate ticking clock: $ok")

        // Rollback switch: strictFreshness=true rejects when event timestamp advanced
        strict = true
        val obs2 = dispatcher.handle("phone.screen", params("detailed" to true))["payload"]!!
            .jsonObject["observation_id"]!!.jsonPrimitive.content
        clock.sleep(200)
        phone.show("点赞" to (100.0 to 300.0), "00:17" to (200.0 to 100.0))
        val rejected = dispatcher.handle("phone.tap", params("label" to "点赞", "observation_id" to obs2))
        assertFalse(rejected["ok"]!!.jsonPrimitive.boolean, "strict freshness rollback should reject changed event")
    }

    @Test
    fun inlineExpectMatchesInSingleRoundTripAndRecordsMetrics() = runTest {
        val clock = FakeClock()
        val phone = FakePhone(clock)
        phone.speed = ActionSpeed.BALANCED
        phone.show("下一步" to (200.0 to 400.0))
        phone.onTap = { _, _ ->
            phone.show("设置完成" to (200.0 to 200.0))
        }
        val trace = CommandTrace()
        val dispatcher = PhoneDispatcher(phone, clock, trace = trace)
        val res = dispatcher.handle("phone.tap", params(
            "label" to "下一步",
            "expect_text" to "设置完成",
            "expect_gone" to "下一步",
            "expect_timeout_s" to 2.0,
        ))
        assertTrue(res["ok"]!!.jsonPrimitive.boolean)
        val payload = res["payload"]!!.jsonObject
        assertTrue(payload["expect_matched"]!!.jsonPrimitive.boolean)

        // Verify P0-1 metrics in CommandTrace and device.health
        val health = dispatcher.handle("device.health", JsonObject(emptyMap()))["payload"]!!.jsonObject
        val metrics = health["metrics"]!!.jsonObject
        assertEquals(1, metrics["samples"]!!.jsonPrimitive.int)
        assertEquals(1, metrics["ok"]!!.jsonPrimitive.int)
        assertTrue(trace.summary().count == 1)
    }

    @Test
    fun planSupportsScrollUntilAndWaitUntil() = runTest {
        val plan = PlanText.parse("""
            ADVPILOT 1
            SCROLL_UNTIL 开发者选项 | Developer options
            TAP 开发者选项 | Developer options
            WAIT_UNTIL USB 调试
            END
        """.trimIndent())
        assertEquals(3, plan.steps.size)
        assertTrue(plan.steps[0] is PilotPlan.Step.ScrollUntil)
        assertTrue(plan.steps[2] is PilotPlan.Step.WaitUntil)
        assertEquals(plan, PlanText.parse(PlanText.render(plan)))

        val clock = FakeClock()
        var scrolls = 0
        val phone = object : PhoneActions by FakePhone(clock) {
            private val backing = FakePhone(clock)
            override val speed = ActionSpeed.BALANCED
            override fun lastEventMs() = backing.lastEventMs()
            override fun activePackage() = backing.activePackage()
            override fun visiblePackages() = backing.visiblePackages()
            override fun windowId() = backing.windowId()
            override fun readiness() = backing.readiness()
            override suspend fun snapshot() = backing.snapshot()
            override suspend fun scroll(forward: Boolean): Boolean {
                scrolls++
                if (scrolls < 2) backing.show("项目 $scrolls" to (100.0 to 300.0))
                else backing.show("开发者选项" to (100.0 to 300.0))
                return true
            }
            override suspend fun tap(x: Double, y: Double, kind: TapKind, target: ScreenItem?): String {
                backing.show("USB 调试" to (100.0 to 300.0))
                return "click_action"
            }
            init {
                backing.show("顶部设置" to (100.0 to 200.0))
            }
        }
        val report = PlanExecutor(phone, clock).run(plan, clock.now + 30_000)
        assertEquals(RunReport.Outcome.VERIFIED, report.outcome)
        assertEquals(2, scrolls)
    }

    @Test
    fun pageLevelSafetyAllowsWeChatChatButStopsPaymentPrompt() {
        assertFalse(ScreenSafety.privateWindow(setOf("com.tencent.mm"), "com.tencent.mm"))
        assertFalse(ScreenSafety.privateWindow(setOf("com.eg.android.AlipayGphone"), "com.eg.android.AlipayGphone"))
        assertTrue(ScreenSafety.privateWindow(setOf("com.onepassword.android"), "com.onepassword.android"))
        assertTrue(ScreenSafety.privateWindow(setOf("jp.ne.paypay.android.app"), "jp.ne.paypay.android.app"))
        assertTrue(ScreenSafety.risky(listOf(ScreenItem("立即付款", 0.0, 0.0, 100.0, 50.0))))
        assertFalse(ScreenSafety.risky(listOf(ScreenItem("今天吃什么", 0.0, 0.0, 100.0, 50.0))))
    }
}