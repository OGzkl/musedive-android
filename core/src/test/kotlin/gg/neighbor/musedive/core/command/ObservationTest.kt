// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

import kotlin.test.Test
import gg.neighbor.musedive.core.link.LinkResult
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class ObservationTest {
    private val clock = FakeClock()
    private val phone = FakePhone(clock)
    private var policy = OwnerPolicy()
    private val dispatcher = PhoneDispatcher(phone, clock, owner = { policy }, upload = { "gadget-data/android-screen.jpg" })

    private fun params(vararg pairs: Pair<String, Any>) = JsonObject(pairs.associate { (k, v) ->
        k to when (v) {
            is String -> JsonPrimitive(v)
            is Number -> JsonPrimitive(v)
            is Boolean -> JsonPrimitive(v)
            else -> error("unsupported")
        }
    })

    private fun JsonObject.ok() = this["ok"]!!.jsonPrimitive.boolean
    private fun JsonObject.error() = this["error"]?.jsonPrimitive?.content
    private fun JsonObject.payload() = this["payload"]!!.jsonObject

    @Test fun exactTargetsAndObservationExpiry() = runTest {
        phone.show("保存" to (100.0 to 200.0), "保存" to (100.0 to 300.0))
        suspend fun observe() = dispatcher.handle("phone.screen", params("detailed" to true))
            .payload()["observation_id"]!!.jsonPrimitive.content
        assertTrue(!dispatcher.handle("phone.tap", params("label" to "存")).ok())
        assertTrue(!dispatcher.handle("phone.tap", params("label" to "保存")).ok())
        val stale = observe()
        phone.items.reverse()
        assertTrue(!dispatcher.handle("phone.tap", params("label" to "保存", "index" to 0, "observation_id" to stale)).ok())
        assertTrue(!dispatcher.handle("phone.tap", params("x" to -1, "y" to 10, "observation_id" to observe())).ok())
        val expired = observe()
        clock.sleep(10001)
        assertTrue(!dispatcher.handle("phone.tap", params("x" to 1, "y" to 2, "observation_id" to expired)).ok())
        assertTrue(phone.taps.isEmpty())
        val tap = params("label" to "保存", "index" to 1, "observation_id" to observe())
        assertTrue(dispatcher.handle("phone.tap", tap).ok())
        assertTrue(!dispatcher.handle("phone.tap", tap).ok())
        assertEquals(listOf(100.0 to 200.0), phone.taps)
    }

    @Test fun sensitiveScreenWithholdsTextAndFrames() = runTest {
        phone.show("输入验证码" to (100.0 to 120.0), "782937" to (100.0 to 200.0))
        val result = dispatcher.handle("phone.screen", params("ocr" to true, "upload" to true, "include_image" to true))
        assertTrue(!result.toString().contains("782937"))
        assertNull(result.payload()["frame_id"])
        assertNull(result.payload()["data_base64"])
        assertNull(result.payload()["vm_image_path"])
    }

    @Test fun transformedRollbackCannotFallThroughToPaste() = runTest {
        phone.imeAccess = false
        phone.field = TextField("ab", 2, 2)
        phone.transform = { it.uppercase() }
        val r = dispatcher.handle("phone.type", params("text" to "c"))
        assertTrue(!r.ok())
        assertEquals("AB", phone.field?.text)
        assertEquals("verify", r.payload()["stage"]!!.jsonPrimitive.content)
    }

    @Test fun focusLossDoesNotRollbackOrRetryInNewField() = runTest {
        var writes = 0
        val moving = object : PhoneActions by phone {
            override suspend fun setText(field: TextField, value: String, caret: Int): Boolean {
                writes++
                phone.windowValue++
                return true
            }
            override suspend fun reread(field: TextField): TextField? = null
        }
        val outcome = TextTyper(moving, clock).type(TextField("", 0, 0), "你好",
            listOf(TypeMethod.SET_TEXT, TypeMethod.PASTE), false)
        assertEquals(1, writes)
        assertEquals("focus", outcome.stage)
    }

    @Test fun croppedLinesMapToOriginalJpeg() {
        val region = OcrRegion.parse("0.25,0.5,1,1", 400, 768)!!
        val line = region.line("设置", 10, 20, 50, 40)
        assertEquals(130.0, line.centerX)
        assertEquals(414.0, line.centerY)
        for (bad in listOf("NaN,0,1,1", "0,1,1,0", "-1,0,1,1", "0,0,0.01,1"))
            assertNull(OcrRegion.parse(bad, 400, 768))
    }

    @Test fun ocrDoesNotTransferImageByDefault() = runTest {
        val payload = dispatcher.handle("phone.screen", params("ocr" to true)).payload()
        assertNull(payload["data_base64"])
        assertNull(payload["vm_image_path"])
        assertTrue(payload["ocr_unavailable"] != null)
    }
    @Test fun structureIgnoresTextButRejectsChangedWindow() {
        val item = ScreenItem("Alice", 0.0, 0.0, 40.0, 40.0, role = "Button")
        fun shape(node: ScreenItem, window: Int = 1) = PageShape.from("app", window, listOf(node))
        assertTrue(shape(item).compatible(shape(item.copy(text = "Bob"))))
        assertTrue(!shape(item).compatible(shape(item, 2)))
        assertTrue(!shape(item).compatible(shape(item.copy(role = "EditText"))))
    }
}
