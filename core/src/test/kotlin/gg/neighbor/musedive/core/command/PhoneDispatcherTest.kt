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

class PhoneDispatcherTest {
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


    @Test fun verifiedActionsSkipTheFirstChangeTimeout() = runTest {
        val start = clock.now
        assertTrue(dispatcher.handle("phone.open", params("name" to "Chrome")).ok())
        assertEquals(250L, clock.now - start)
        phone.field = TextField("", -1, -1)
        val typing = clock.now
        assertTrue(dispatcher.handle("phone.type", params("text" to "Hello")).ok())
        assertTrue(clock.now - typing <= 250L)
    }

    @Test
    fun tapByLabelClicksTheNodeAndReturnsTheNewScreen() = runTest {
        phone.show("Next" to (200.0 to 500.0))
        phone.onTap = { _, _ -> phone.show("Done" to (200.0 to 100.0)) }
        val r = dispatcher.handle("phone.tap", params("label" to "next"))
        assertTrue(r.ok(), r.toString())
        val p = r.payload()
        assertEquals(200, p["tapped_x"]!!.jsonPrimitive.int)
        assertEquals("click_action", p["via"]!!.jsonPrimitive.content)
        assertEquals(true, p["confirmed_pointer"]!!.jsonPrimitive.boolean)
        assertEquals(true, p["settled"]!!.jsonPrimitive.boolean)
        assertEquals(true, p["screen_changed"]!!.jsonPrimitive.boolean)
        assertEquals("Done", p["texts"]!!.jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content)
    }

    @Test
    fun tapErrorsKeepTheIphoneWording() = runTest {
        phone.show("Next" to (200.0 to 500.0))
        assertEquals("label not found on screen", dispatcher.handle("phone.tap", params("label" to "Back")).error())
        assertEquals("phone.tap requires x and y, or label", dispatcher.handle("phone.tap", params("x" to 3)).error())
    }

    @Test
    fun guardsComeBeforeAnyAction() = runTest {
        phone.accessibility = false
        assertEquals(PhoneDispatcher.NOT_READY, dispatcher.handle("phone.back", JsonObject(emptyMap())).error())
        phone.accessibility = true
        policy = OwnerPolicy(paused = true)
        assertEquals("paused by the owner", dispatcher.handle("phone.screen", JsonObject(emptyMap())).error())
        policy = OwnerPolicy(blockedPackages = setOf("com.example.app"))
        assertEquals("blocked by the owner's settings", dispatcher.handle("phone.screen", JsonObject(emptyMap())).error())
        assertTrue(phone.globals.isEmpty())
    }

    @Test
    fun leavingABlockedAppNeverReadsIt() = runTest {
        policy = OwnerPolicy(blockedPackages = setOf("com.example.app"))
        phone.global(GlobalAction.BACK)
        phone.pkg = "com.example.app"
        val r = dispatcher.handle("phone.back", JsonObject(emptyMap()))
        assertTrue(r.ok())
        assertEquals(JsonArray(emptyList()), r.payload()["texts"])
    }

    @Test
    fun aBlockedAppAnywhereOnScreenIsNeitherReadNorShot() = runTest {
        policy = OwnerPolicy(blockedPackages = setOf("com.bank"))
        phone.pkg = "com.android.chrome"
        phone.visible = setOf("com.android.chrome", "com.bank")
        assertEquals("blocked by the owner's settings", dispatcher.handle("phone.screen", JsonObject(emptyMap())).error())
        assertEquals("blocked by the owner's settings", dispatcher.handle("phone.tap", params("x" to 10, "y" to 10)).error())
        val split = ScreenSnapshot(411.0, 914.0, listOf(
            ScreenItem("Balance", 0.0, 0.0, 100.0, 20.0, app = "com.bank"),
            ScreenItem("Search", 0.0, 500.0, 100.0, 520.0, app = "com.android.chrome"),
        ), "com.android.chrome")
        assertEquals(listOf("Search"), policy.readable(split).items.map { it.text })
        assertEquals(emptyList(), policy.readable(split.copy(packageName = "com.bank")).items)
    }

    @Test
    fun aPlanCannotOpenOrReadABlockedApp() = runTest {
        policy = OwnerPolicy(blockedPackages = setOf("com.android.chrome"))
        val r = dispatcher.handle("phone.run", params("plan" to "ADVPILOT 1\nOPEN Chrome\nTAP Search\nEND"))
        assertEquals("policy", r.payload()["reason"]!!.jsonPrimitive.content)
        assertTrue(phone.launched.isEmpty())
        assertTrue(phone.taps.isEmpty())
    }

    @Test
    fun optimizedReadsOnlyCaptureWhenNeeded() = runTest {
        phone.speed = ActionSpeed.BALANCED
        phone.show("Hello" to (100.0 to 100.0))
        dispatcher.handle("phone.screen", params()).payload()
        assertTrue(phone.shotsAsked.isEmpty())
        phone.show()
        val fallback = dispatcher.handle("phone.screen", params()).payload()
        assertEquals("AQID", fallback["data_base64"]!!.jsonPrimitive.content)
        assertNull(fallback["vm_image_path"])
        phone.speed = ActionSpeed.FAST
        phone.shotsAsked.clear()
        dispatcher.handle("phone.screen", params()).payload()
        assertTrue(phone.shotsAsked.isEmpty())
        val requested = dispatcher.handle("phone.screen", params("upload" to true)).payload()
        assertNull(requested["data_base64"])
        assertEquals("gadget-data/android-screen.jpg", requested["vm_image_path"]!!.jsonPrimitive.content)
    }

    @Test
    fun screenReturnsTextsImageAndUploadPath() = runTest {
        phone.show("Hello" to (100.0 to 100.0))
        val p = dispatcher.handle("phone.screen", JsonObject(emptyMap())).payload()
        assertEquals(411, p["width"]!!.jsonPrimitive.int)
        assertEquals("jpeg-base64", p["format"]!!.jsonPrimitive.content)
        assertEquals("AQID", p["data_base64"]!!.jsonPrimitive.content)
        assertEquals("gadget-data/android-screen.jpg", p["vm_image_path"]!!.jsonPrimitive.content)
        phone.shot = Screenshot.Unavailable("api_level")
        val textOnly = dispatcher.handle("phone.screen", JsonObject(emptyMap())).payload()
        assertEquals("api_level", textOnly["image_unavailable"]!!.jsonPrimitive.content)
        assertEquals(1, textOnly["texts"]!!.jsonArray.size)
    }

    @Test
    fun screenUploadsWithoutTheInlineImageLikeTheIphone() = runTest {
        val p = dispatcher.handle("phone.screen", params("include_image" to false)).payload()
        assertEquals("gadget-data/android-screen.jpg", p["vm_image_path"]!!.jsonPrimitive.content)
        assertNull(p["data_base64"])
        assertNull(p["format"])
        phone.shotsAsked.clear()
        val bare = dispatcher.handle("phone.screen", params("include_image" to false, "upload" to false)).payload()
        assertNull(bare["vm_image_path"])
        assertTrue(phone.shotsAsked.isEmpty(), "no screenshot is taken when nothing needs it")
        val inline = dispatcher.handle("phone.screen", params("upload" to false)).payload()
        assertNull(inline["vm_image_path"])
        assertEquals("AQID", inline["data_base64"]!!.jsonPrimitive.content)
    }

    @Test
    fun aLargeCaptureShrinksUntilItFitsTheControlBudget() = runTest {
        // A busy photo screen: about 1.2 bytes per pixel at full quality.
        phone.shooter = { side, quality -> Screenshot.Jpeg(ByteArray((side * side / 2 * 1.2 * quality).toInt()), side / 2, side) }
        val r = dispatcher.handle("camera.capture", params("quality" to 0.85))
        val fitted = LinkResult.fitted("i1", r)
        val payload = fitted["payload"]!!.jsonObject
        assertTrue("data_base64" in payload, fitted.toString().take(200))
        assertEquals(ScreenCommands.CAPTURE_SIDE, phone.shotsAsked.first().first)
        assertTrue(phone.shotsAsked.size > 1)
        assertEquals(1, phone.captures)
        assertEquals(phone.shotsAsked.size, dispatcher.trace.entries.value.first().encodes)
    }

    private suspend fun visual(): JsonObject {
        val p = dispatcher.handle("camera.capture", params()).payload()
        return params("frame_id" to p.getValue("frame_id").jsonPrimitive.content, "image_x" to 160, "image_y" to 320)
    }

    @Test fun jpegCoordinatesMapOnceAtAllRotations() = runTest {
        for (rotation in 0..3) {
            phone.rotationValue = rotation
            val tap = visual()
            assertTrue(dispatcher.handle("phone.tap", tap).ok())
            assertEquals(205.5 to 457.0, phone.taps.last())
            assertTrue(!dispatcher.handle("phone.tap", tap).ok())
        }
        assertEquals(4, phone.taps.size)
    }

    @Test fun rejectStaleWindowRotationTreeSessionAndTime() = runTest {
        suspend fun reject(change: () -> Unit) {
            val request = visual()
            change()
            assertTrue(!dispatcher.handle("phone.tap", request).ok())
        }
        reject { phone.rotationValue = 2 }
        reject { phone.windowValue++ }
        reject { phone.show("New page" to (10.0 to 20.0)) }
        reject { phone.pkg = "other" }
        reject { dispatcher.museGone() }
        reject { clock.now += 10001 }
        val old = visual()
        val new = visual()
        assertTrue(!dispatcher.handle("phone.tap", old).ok())
        assertTrue(!dispatcher.handle("phone.tap", JsonObject(new + ("image_y" to JsonPrimitive(640)))).ok())
        assertTrue(!dispatcher.handle("phone.tap", params("image_x" to 10, "image_y" to 20)).ok())
        assertTrue(phone.taps.isEmpty())
    }

    @Test fun captureDiscardsChangedPageBeforeUpload() = runTest {
        var uploads = 0
        val local = PhoneDispatcher(phone, clock, upload = { uploads++; "invalid" })
        phone.shooter = { _, _ -> phone.windowValue++; phone.shot }
        assertTrue(!local.handle("phone.screen", params()).ok())
        assertEquals(0, uploads)
        assertEquals(1, phone.captures)
    }

    @Test fun passwordFieldSuppressesImage() = runTest {
        phone.show("field" to (20.0 to 30.0))
        phone.items[0] = phone.items.first().copy(password = true)
        assertTrue(!dispatcher.handle("camera.capture", params()).ok())
        assertEquals(0, phone.captures)
    }

    @Test
    fun typeTapsTheFieldInsertsVerifiesAndPressesEnter() = runTest {
        phone.show("Message" to (200.0 to 800.0))
        phone.onTap = { _, _ -> phone.field = TextField("", -1, -1) }
        val r = dispatcher.handle("phone.type", params("text" to "こんにちは 😀", "label" to "Message", "enter" to true))
        assertTrue(r.ok(), r.toString())
        val p = r.payload()
        assertEquals("ime", p["method"]!!.jsonPrimitive.content)
        assertEquals("auto", p["requested_method"]!!.jsonPrimitive.content)
        assertEquals(7, p["length"]!!.jsonPrimitive.int)
        assertEquals(true, p["committed"]!!.jsonPrimitive.boolean)
        assertEquals(true, p["enter_sent"]!!.jsonPrimitive.boolean)
        assertEquals("こんにちは 😀", phone.field!!.text)
        assertEquals(1, phone.enterSent)
    }

    @Test
    fun typeFallsBackToPasteAfterAnUndoneSetText() = runTest {
        phone.imeAccess = false
        // Uppercasing the original value must restore it exactly before paste.
        phone.field = TextField("AB", 2, 2)
        phone.transform = { it.uppercase() }
        val r = dispatcher.handle("phone.type", params("text" to "c"))
        assertTrue(r.ok(), r.toString())
        assertEquals("paste", r.payload()["method"]!!.jsonPrimitive.content)
        assertEquals("ABc", phone.field?.text)
    }

    @Test
    fun aFilledPasswordFieldIsNeverRewrittenFromItsMask() = runTest {
        phone.imeAccess = false
        phone.field = TextField("••••", 4, 4, password = true)
        val pasted = dispatcher.handle("phone.type", params("text" to "x"))
        assertTrue(pasted.ok(), pasted.toString())
        assertEquals("paste", pasted.payload()["method"]!!.jsonPrimitive.content)

        phone.field = TextField("••••", 4, 4, password = true)
        phone.pasteWorks = false
        val refused = dispatcher.handle("phone.type", params("text" to "x", "method" to "set_text"))
        assertTrue(refused.error()!!.contains("clear=true"), refused.toString())
        assertEquals("••••", phone.field!!.text)

        val cleared = dispatcher.handle("phone.type", params("text" to "secret", "clear" to true))
        assertTrue(cleared.ok(), cleared.toString())
        assertEquals("set_text", cleared.payload()["method"]!!.jsonPrimitive.content)
        assertEquals(false, TextInsert.canRewrite(TextField("••", 2, 2, password = true)))
        assertEquals(true, TextInsert.canRewrite(TextField("", -1, -1, password = true)))
    }

    @Test
    fun typeWithoutAFieldFailsAtFocus() = runTest {
        val r = dispatcher.handle("phone.type", params("text" to "hi"))
        assertEquals("focus", r.payload()["stage"]!!.jsonPrimitive.content)
        assertEquals("phone.type requires non-empty text", dispatcher.handle("phone.type", params("text" to "")).error())
    }

    @Test
    fun keysSwipesBackAndHome() = runTest {
        assertTrue(dispatcher.handle("phone.key", params("key" to "recents")).ok())
        assertEquals(GlobalAction.RECENTS, phone.globals.last())
        assertTrue(dispatcher.handle("phone.key", params("key" to "volume_up")).error()!!.startsWith("unsupported key on Android"))
        assertTrue(dispatcher.handle("phone.swipe", params("direction" to "down")).ok())
        assertEquals("unknown direction: diagonal (use down, up, left, right)",
            dispatcher.handle("phone.swipe", params("direction" to "diagonal")).error())
        val home = dispatcher.handle("phone.home", JsonObject(emptyMap()))
        assertTrue(home.ok())
        assertEquals("verified", home.payload()["outcome"]!!.jsonPrimitive.content)
    }

    @Test
    fun openFindsAppsAndExplainsMisses() = runTest {
        val r = dispatcher.handle("phone.open", params("name" to "chrome"))
        assertTrue(r.ok(), r.toString())
        assertEquals("com.android.chrome", r.payload()["package"]!!.jsonPrimitive.content)
        val miss = dispatcher.handle("phone.open", params("name" to "Setings")).error()!!
        assertTrue(miss.startsWith("could not open Setings: appNotFound. Similar app names on this phone: Settings"), miss)
    }

    @Test
    fun runParsesAndReportsPlans() = runTest {
        phone.show("Wi-Fi" to (100.0 to 200.0))
        phone.onTap = { _, _ -> phone.show("Wi-Fi" to (100.0 to 200.0), "Saved networks" to (100.0 to 300.0)) }
        val ok = dispatcher.handle("phone.run", params("plan" to "ADVPILOT 1\nTAP Wi-Fi\nSEE Saved networks\nEND"))
        assertTrue(ok.ok(), ok.toString())
        assertEquals("verified", ok.payload()["outcome"]!!.jsonPrimitive.content)
        assertTrue(dispatcher.handle("phone.run", params("plan" to "TAP x")).error()!!.startsWith("invalid plan"))
        val unchecked = dispatcher.handle("phone.run", params("plan" to "ADVPILOT 1\nTAP Wi-Fi\nEND"))
        assertTrue(unchecked.error()!!.startsWith("plan not verified (nothingChecked)"))
    }

    @Test
    fun healthAndTraceSayWhatHappenedWithoutContent() = runTest {
        val h = dispatcher.handle("device.health", JsonObject(emptyMap())).payload()
        assertEquals("android", h["platform"]!!.jsonPrimitive.content)
        assertEquals(true, h["ready"]!!.jsonPrimitive.boolean)
        dispatcher.handle("phone.tap", params("label" to "secret"))
        val entry = dispatcher.trace.entries.value.first()
        assertEquals("phone.tap", entry.command)
        assertEquals("label not found", entry.code)
    }
}
