// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.command

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class InputRoutingTest {
    @Test fun successfulFallbackStaysWithinItsFieldClassAndEditMode() = runTest {
        val clock = FakeClock()
        val phone = FakePhone(clock)
        val typer = TextTyper(phone, clock)
        suspend fun write(name: String, clear: Boolean, mode: String? = null): TypeMethod? {
            val field = TextField("", 0, 0, className = name)
            phone.field = field
            val outcome = typer.type(field, "输入", TypeMethod.chain(mode, true)!!, clear)
            assertTrue(outcome.committed)
            return outcome.method
        }
        phone.setTextWorks = false
        assertEquals(TypeMethod.IME, write("Custom", true))
        phone.setTextWorks = true
        assertEquals(TypeMethod.IME, write("Custom", true))
        assertEquals(TypeMethod.SET_TEXT, write("EditText", true))
        assertEquals(TypeMethod.IME, write("Custom", false))
        assertEquals(TypeMethod.IME, write("android.webkit.WebView", true))
        assertEquals(TypeMethod.SET_TEXT, write("Custom", false, "set_text"))
    }
}
