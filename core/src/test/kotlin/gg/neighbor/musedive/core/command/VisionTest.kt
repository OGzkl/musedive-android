package gg.neighbor.musedive.core.command

import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*

class VisionTest {
    private val clock = FakeClock()
    private val phone = FakePhone(clock)
    private var calls = 0
    private var changed = false
    private val fake = object : PhoneActions by phone {
        override suspend fun screenshot(request: ShotRequest): Screenshot {
            calls++
            val v = checkNotNull(request.vision)
            v.width = 720
            v.height = 1520
            v.grid = IntArray(384).also { if (changed) it[37] = 0x00ff00 }
            v.lines = listOf(ScreenItem("导航", 100.0, 200.0, 200.0, 300.0))
            return if (v.encode) Screenshot.Jpeg(byteArrayOf(1), 360, 760) else Screenshot.Local(720, 1520, 1)
        }
    }
    private val d = PhoneDispatcher(fake, clock)
    private suspend fun screen(vararg pairs: Pair<String, JsonElement>) =
        d.handle("phone.screen", JsonObject(pairs.toMap()))["payload"]!!.jsonObject

    @Test fun coordinatesFollowPublishedFrame() = runTest {
        val ocr = "ocr" to JsonPrimitive(true)
        val raw = screen(ocr)
        assertNull(raw["data_base64"])
        assertNull(raw["vm_image_path"])
        assertEquals(720, raw["image_width"]!!.jsonPrimitive.int)
        assertEquals(150, raw["ocr_pixels"]!!.jsonArray.single().jsonObject["x"]!!.jsonPrimitive.int)
        val encoded = screen(ocr, "include_image" to JsonPrimitive(true))
        assertEquals(75, encoded["ocr_pixels"]!!.jsonArray.single().jsonObject["x"]!!.jsonPrimitive.int)
        assertEquals(2, calls)
    }

    @Test fun deltaRequiresSameWindowAndValidToken() = runTest {
        phone.show("a" to (100.0 to 100.0), "b" to (100.0 to 200.0))
        val first = screen("vision" to JsonPrimitive(true))
        changed = true
        phone.items[1] = phone.items[1].copy(text = "new")
        val next = screen("compare_frame_id" to first.getValue("frame_id"),
            "since_observation_id" to first.getValue("observation_id"))
        assertEquals(37, next["changed_tiles"]!!.jsonArray.single().jsonPrimitive.int)
        assertNull(next["texts"])
        assertEquals(setOf("1"), next["text_delta"]!!.jsonObject["replace"]!!.jsonObject.keys)
        phone.windowValue++
        val fresh = screen("compare_frame_id" to next.getValue("frame_id"),
            "since_observation_id" to next.getValue("observation_id"))
        assertNotNull(fresh["texts"])
        assertNull(fresh["visual_changed"])
        assertNotNull(fresh["comparison_unavailable"])
    }

    @Test fun protectedPageNeverReachesDetector() = runTest {
        phone.show("支付密码" to (100.0 to 100.0))
        val r = screen("vision" to JsonPrimitive(true), "ocr" to JsonPrimitive(true))
        assertNull(r["frame_id"])
        assertEquals(0, calls)
    }

    @Test fun visualWaitChecksOnlyAfterSemanticMatch() = runTest {
        phone.show("ready" to (100.0 to 100.0))
        val r = d.handle("phone.wait", buildJsonObject { put("label","ready"); put("visual_stable",true) })
        assertTrue(r["ok"]!!.jsonPrimitive.boolean)
        assertEquals(2, calls)
    }

    @Test fun repeatedTextOnlyObservationDoesNotCapture() = runTest {
        val first = screen("detailed" to JsonPrimitive(true))
        val next = screen("since_observation_id" to first.getValue("observation_id"))
        assertNotNull(next["text_delta"])
        assertEquals(0, calls)
    }
}
