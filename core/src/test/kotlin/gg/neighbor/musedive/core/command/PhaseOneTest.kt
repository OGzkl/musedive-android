package gg.neighbor.musedive.core.command

import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*

class PhaseOneTest {
    private val clock = FakeClock()
    private val phone = FakePhone(clock)
    private val dispatcher = PhoneDispatcher(phone, clock)
    private val button = ScreenItem("Save", 10.0, 10.0, 90.0, 50.0, clickable = true)
    private fun args(vararg pairs: Pair<String, String>) = JsonObject(pairs.associate { it.first to JsonPrimitive(it.second) })
    private fun JsonObject.body() = getValue("payload").jsonObject
    private fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content
    private suspend fun screen() = dispatcher.handle("phone.screen", args("format" to "dsl")).body()
    private suspend fun tap(id: String) = dispatcher.handle("phone.tap", args("ref" to "@1", "observation_id" to id))

    @Test fun foldedRefIsBoundToOriginalButton() = runTest {
        phone.items.add(button.copy(listKey = "a", row = 1))
        phone.items.add(button.copy(text = "A\n@9", clickable = false, left = 100.0, right = 140.0, listKey = "a", row = 1))
        val page = screen()
        assertFalse("texts" in page)
        assertEquals(1, page.str("screen_dsl").lines().size)
        val id = page.str("observation_id")
        val result = tap(id).body()
        assertEquals(50.0 to 30.0, phone.taps.single())
        assertEquals(1, result.getValue("texts").jsonArray.size)
        assertFalse("truncated" in result)
        assertEquals("no_op", result.str("exec_status"))
        assertEquals("false", tap(id).str("ok"))
    }

    @Test fun staleAndMixedSelectorsFailClosed() = runTest {
        phone.items.add(button)
        val id = screen().str("observation_id")
        phone.items[0] = button.copy(text = "Delete")
        assertEquals("false", tap(id).str("ok"))
        val newer = screen().str("observation_id")
        assertEquals("false", dispatcher.handle("phone.tap", args("ref" to "@1", "label" to "Delete",
            "observation_id" to newer)).str("ok"))
        assertTrue(phone.taps.isEmpty())
    }

    @Test fun typingChecksActualFocus() = runTest {
        phone.items.add(button.copy(editable = true, ref = "field"))
        suspend fun type() = dispatcher.handle("phone.type", args("ref" to "@1", "text" to "abc",
            "observation_id" to screen().str("observation_id")))
        phone.onTap = { _, _ -> phone.field = TextField("", 0, 0, ref = "other") }
        assertEquals("false", type().str("ok"))
        assertEquals("", phone.field?.text)
        phone.onTap = { _, _ -> phone.field = TextField("", 0, 0, ref = "field") }
        assertEquals("true", type().str("ok"))
        assertEquals("abc", phone.field?.text)
    }

    @Test fun warningsRequireConsecutiveSameTarget() = runTest {
        phone.items.add(button)
        suspend fun click() = tap(screen().str("observation_id")).body()
        assertFalse("loop_warning" in click())
        assertEquals("repeated_no_op_switch_strategy", click().str("loop_warning"))
        phone.onTap = { _, _ -> phone.items[0] = button.copy(focused = true) }
        assertEquals("ok", click().str("exec_status"))
        assertFalse("loop_warning" in click())
    }

    @Test fun swipeBoundary() = runTest {
        val result = dispatcher.handle("phone.swipe", args("direction" to "down")).body()
        assertEquals("scroll_boundary", result.str("exec_status"))
    }

    @Test fun transientPrivacyAndExpiry() = runTest {
        val q = TransientMessages()
        repeat(6) { q.add("one", "saved $it", 1000) }
        q.add("one", "OTP 123456", 1000)
        assertTrue(q.read("two", 1800).isEmpty())
        assertEquals(5, q.read("one", 1800).size)
        assertEquals("saved 1 (-0.8s)", q.read("one", 1800).first())
        assertTrue(q.read("one", 6000).isEmpty())
    }

    @Test fun hintsAreScopedToSafeScreensAndActionResults() = runTest {
        val q = TransientMessages()
        val device = object : PhoneActions by phone {
            override fun transientMessages(pkg: String) = q.read(pkg, clock.nowMs())
        }
        val d = PhoneDispatcher(device, clock)
        phone.items.add(button)
        q.add(phone.pkg!!, "Saved", clock.nowMs())
        assertTrue("toasts" in d.handle("phone.screen", args("format" to "dsl")).body())
        assertTrue("toasts" in d.handle("phone.tap", args("label" to "Save")).body())
        phone.items[0] = button.copy(password = true)
        assertFalse("toasts" in d.handle("phone.screen", args()).body())
        phone.items[0] = button
        phone.pkg = "com.other"
        assertFalse("toasts" in d.handle("phone.screen", args()).body())
    }

    @Test fun sizeComparison() = runTest {
        repeat(40) { i ->
            phone.items.add(button.copy(text = "设置选项$i", top = i * 20.0, bottom = i * 20.0 + 18,
                resourceId = "com.example.app:id/option$i"))
        }
        val json = dispatcher.handle("phone.screen", args("format" to "json")).body()
        val dsl = screen()
        fun bytes(value: JsonObject) = value.toString().toByteArray().size
        println("payload bytes: json=${bytes(json)} dsl=${bytes(dsl)}")
        assertTrue(bytes(dsl) < bytes(json))
    }
}
