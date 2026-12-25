package gg.neighbor.musedive.core.command

import kotlin.test.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*

class ControlLightTest {
    private val clock = FakeClock()
    private val device = FakePhone(clock)
    private val signals = mutableListOf<String>()
    private val phone = object : PhoneActions by device {
        override fun controlLight(active: Boolean, immediate: Boolean) {
            signals += if (active) "on" else if (immediate) "clear" else "fade"
        }
    }
    private val dispatcher = PhoneDispatcher(phone, clock)
    private val empty = JsonObject(emptyMap())

    @Test fun noGlowOnReadRejectionOrRetransmission() = runTest {
        dispatcher.handle("phone.screen", empty)
        dispatcher.handle("phone.tap", empty)
        assertTrue(signals.isEmpty())
        val args = buildJsonObject { put("operation_id", "one") }
        repeat(2) { dispatcher.handle("phone.back", args) }
        assertEquals(listOf("on", "fade"), signals)
        dispatcher.stopAll()
        assertEquals("clear", signals.last())
    }

    @Test fun localCancellationClearsLight() = runTest {
        val flow = QuickFlow(phone, clock, CommandGate(), CommandTrace()) { OwnerPolicy() }
        assertFailsWith<CancellationException> {
            flow.run(QuickTask.WIFI) { throw CancellationException() }
        }
        assertEquals(listOf("on", "clear"), signals)
    }

    @Test fun handoverRemovesLightBeforePrompt() = runTest {
        val flow = QuickFlow(phone, clock, CommandGate(), CommandTrace()) { OwnerPolicy() }
        device.pkg = QuickTask.SEARCH.pkg
        device.items += ScreenItem("登录", 0.0, 0.0, 80.0, 30.0, app = device.pkg)
        var prompted = false
        flow.run(QuickTask.SEARCH, takeover = {
            prompted = true
            assertEquals("clear", signals.last())
            false
        }) { true }
        assertTrue(prompted)
        assertEquals("clear", signals.last())
    }
}
