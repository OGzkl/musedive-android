package gg.neighbor.musedive.core.command

import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*

class PhaseTwoTest {
    private val clock = FakeClock()
    private val base = FakePhone(clock)
    private var touches = 0L
    private var audits = 0
    private var evidence = "Delete"
    private var handoffs = 0
    private var paused = false
    private val steps = mutableListOf<String>()
    private val phone = object : PhoneActions by base {
        override fun touchEpoch() = touches
        override suspend fun screenshot(request: ShotRequest): Screenshot {
            val v = request.vision ?: return base.screenshot(request)
            if (!v.ocr) return base.screenshot(request)
            audits++
            assertFalse(v.encode)
            assertNotNull(v.region)
            assertNotEquals("0.0,0.0,1.0,1.0", v.region)
            v.width = 411
            v.height = 914
            v.lines = listOf(ScreenItem(evidence, 30.0, 70.0, 75.0, 90.0))
            return Screenshot.Local(411, 914, 1)
        }
    }
    private val dispatcher = PhoneDispatcher(phone, clock, owner = { OwnerPolicy(paused) },
        onHandoff = { handoffs++; paused = true }, listener = object : CommandListener {
            override fun progress(command: String, index: Int, total: Int) {
                if (total > 0) steps += "$index/$total $command"
            }
        })
    private fun p(vararg pairs: Pair<String, String>) = JsonObject(pairs.associate { it.first to JsonPrimitive(it.second) })
    private fun JsonObject.body() = getValue("payload").jsonObject
    private fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content
    private suspend fun tap(label: String) = dispatcher.handle("phone.tap", p("label" to label))

    @Test fun ordinaryTapSkipsVisionRetryBlocksConflict() = runTest {
        base.show("Save" to (50.0 to 80.0))
        assertEquals("no_op", tap("Save").body().str("exec_status"))
        assertEquals(0, audits)
        val blocked = tap("Save").body()
        assertEquals("ocr_tree_mismatch", blocked.str("consistency_audit"))
        assertEquals("not_sent", blocked.str("delivery"))
        assertEquals(1, audits)
        assertEquals(1, base.taps.size)
    }

    @Test fun sensitivePriceGetsCheckedWithoutRetry() = runTest {
        base.show("¥19" to (50.0 to 80.0))
        evidence = "¥190"
        assertEquals("ocr_tree_mismatch", tap("¥19").body().str("consistency_audit"))
        assertTrue(base.taps.isEmpty())
        evidence = "￥19.00"
        assertEquals("true", tap("¥19").str("ok"))
        assertEquals(2, audits)
    }

    @Test fun evidenceIsNotAnInstruction() = runTest {
        assertTrue(ConsistencyAudit.contradicts("开启", "关闭"))
        assertFalse(ConsistencyAudit.contradicts("开启", "已开启"))
        assertFalse(ConsistencyAudit.contradicts(" Save ", "SAVE"))
        assertFalse(ConsistencyAudit.contradicts("Save profile", "Save"))
        base.show("开启" to (50.0 to 80.0))
        evidence = "验证码"
        assertEquals("human_required", tap("开启").str("error"))
        assertTrue(base.taps.isEmpty())
    }

    @Test fun manualTouchBetweenStepsStopsAndResyncsOnlyOnce() = runTest {
        base.show("Save" to (50.0 to 80.0))
        base.onTap = { _, _ -> touches++; base.show("Next" to (50.0 to 80.0)) }
        val run = dispatcher.handle("phone.run", p("plan" to "ADVPILOT 1\nTAP Save\nTAP Next\nEND"))
        assertEquals("human_required", run.str("error"))
        assertEquals(1, handoffs)
        assertEquals(1, base.taps.size)
        assertEquals(listOf("1/2 phone.tap"), steps)
        paused = false
        base.onTap = { _, _ -> }
        val sync = tap("Next")
        assertEquals("false", sync.str("ok"))
        assertEquals("true", sync.body().str("resynced"))
        assertTrue("texts" in sync.body())
        assertEquals("not_sent", sync.body().str("delivery"))
        assertEquals(1, base.taps.size)
        val next = dispatcher.handle("phone.tap", p("label" to "Next", "observation_id" to sync.body().str("observation_id")))
        assertEquals("true", next.str("ok"))
        assertFalse("resynced" in next.body())
    }

    @Test fun pauseForcesFullReadDespiteDeltaRequest() = runTest {
        base.show("Save" to (50.0 to 80.0))
        val id = dispatcher.handle("phone.screen", p("format" to "dsl")).body().str("observation_id")
        paused = true
        assertEquals("false", tap("Save").str("ok"))
        paused = false
        val sync = dispatcher.handle("phone.screen", p("since_observation_id" to id)).body()
        assertTrue("texts" in sync && "text_delta" !in sync)
        assertEquals("true", sync.str("resynced"))
    }

    @Test fun focusRefWorksInBothFormatsAndActionResults() = runTest {
        base.items.add(ScreenItem("Search", 20.0, 20.0, 240.0, 65.0, editable = true,
            focused = true, hint = true, ref = "search"))
        base.field = TextField("", 0, 0, ref = "search")
        for (format in listOf("dsl", "json")) {
            val page = dispatcher.handle("phone.screen", p("format" to format)).body()
            assertEquals("@1", page.str("focused_ref"))
            assertEquals("true", page.str("is_hint_only"))
            val result = dispatcher.handle("phone.tap", p("ref" to page.str("focused_ref"),
                "observation_id" to page.str("observation_id")))
            assertEquals("@1", result.body().str("focused_ref"))
        }
    }
}
