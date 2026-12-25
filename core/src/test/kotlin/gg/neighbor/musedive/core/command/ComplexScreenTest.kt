// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.command

import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*

class ComplexScreenTest {
    private val clock = FakeClock()
    private val phone = FakePhone(clock)
    private var paused = false
    private val dispatcher = PhoneDispatcher(phone, clock, onHandoff = { paused = true })

    @Test fun handleCannotFollowRecycledRow() = runTest {
        phone.show("打开" to (80.0 to 90.0), "打开" to (80.0 to 190.0))
        suspend fun selector(): JsonObject {
            val screen = dispatcher.handle("phone.screen", buildJsonObject { put("detailed", true) })["payload"]!!.jsonObject
            return buildJsonObject {
                put("observation_id", screen.getValue("observation_id"))
                put("handle", screen.getValue("texts").jsonArray.last().jsonObject.getValue("handle"))
            }
        }
        val old = selector()
        phone.items[1] = phone.items[1].copy(row = 5)
        dispatcher.handle("phone.tap", old)
        assertTrue(phone.taps.isEmpty())
        val current = selector()
        dispatcher.handle("phone.tap", current)
        dispatcher.handle("phone.tap", current)
        assertEquals(listOf(80.0 to 190.0), phone.taps)
    }

    @Test fun sensitiveScreensNeverLeaveTheDevice() = runTest {
        phone.show("确认转账" to (100.0 to 140.0))
        val result = dispatcher.handle("phone.screen", buildJsonObject { put("upload", true) })
        assertTrue(paused)
        assertTrue("human_required" in result.toString())
        assertFalse("确认转账" in result.toString())
        // Regular WeChat chat screen is allowed (page-level policy), while password managers still hand off whole-app.
        paused = false
        phone.pkg = "com.tencent.mm"
        phone.show("通讯录" to (100.0 to 140.0))
        val wxOk = dispatcher.handle("phone.screen", JsonObject(emptyMap()))
        assertFalse(paused)
        assertTrue(wxOk["ok"]!!.jsonPrimitive.boolean)

        paused = false
        phone.shotsAsked.clear()
        phone.pkg = "com.onepassword.android"
        dispatcher.handle("camera.capture", JsonObject(emptyMap()))
        assertTrue(paused)
        assertTrue(phone.shotsAsked.isEmpty())
    }

    @Test fun cropMapsFrameCoordinatesBackToDisplay() {
        phone.show("图表" to (100.0 to 140.0))
        val frames = VisualFrame(phone, clock, CommandGate()) { OwnerPolicy() }
        val snap = ScreenSnapshot(411.0, 914.0, phone.items, phone.pkg)
        val meta = mutableMapOf<String, JsonElement>()
        frames.publish(frames.state(snap)!!, clock.now, Screenshot.Jpeg(byteArrayOf(), 400, 200), meta,
            ScreenItem("", 30.0, 45.0, 230.0, 145.0))
        val params = Params(buildJsonObject {
            put("frame_id", meta.getValue("frame_id"))
            put("image_x", 200)
            put("image_y", 100)
        })
        assertEquals(Point(130.0, 95.0), frames.consume(params, snap))
        assertNull(frames.consume(params, snap))
    }

    @Test fun movingRegionsAndStickyHeaders() {
        val first = IntArray(100)
        val second = first.copyOf().apply { fill(1, 0, 8) }
        assertFalse(PageQueries.visuallyQuiet(null, first, second))
        assertTrue(PageQueries.visuallyQuiet(first, second, first))
        assertFalse(PageQueries.visuallyQuiet(first, second, IntArray(100) { 2 }))
        assertEquals(4, PageQueries.overlap(listOf("top", "tabs", "A", "B", "C"),
            listOf("top", "tabs", "B", "C", "D")))
    }

    @Test fun visualBindingUsesDensityAndRejectsTies() {
        val node = ScreenItem("", 10.0, 20.0, 50.0, 60.0, clickable = true, app = phone.pkg)
        val page = ScreenSnapshot(100.0, 200.0, listOf(node), phone.pkg)
        val v = VisionRequest(true, null, true, false, emptyList(), Point(100.0, 200.0), "test")
        v.width = 200
        v.height = 400
        v.lines = listOf(ScreenItem("保存", 30.0, 50.0, 90.0, 100.0), ScreenItem("标题", 0.0, 0.0, 90.0, 20.0))
        val evidence = VisualEvidence.match(page, v)
        assertEquals(ScreenItems.handle(node), evidence.first().jsonObject["handle"]?.jsonPrimitive?.content)
        assertEquals("vis_only", evidence.last().jsonObject["source"]?.jsonPrimitive?.content)
        assertEquals(1, VisualEvidence.match(page.copy(items = listOf(node, node)), v).size)
    }
}
