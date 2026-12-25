// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class ReadOptimizationTest {
    private val clock = FakeClock()
    private val phone = FakePhone(clock)

    @Test fun settleBreaksContinuousNoisyEventsViaStructuralStability() = runTest {
        phone.speed = ActionSpeed.BALANCED
        phone.show("Settings" to (100.0 to 200.0))
        val actionMs = clock.now
        // Simulate a blinking cursor / spinner emitting continuous events every awaitChange while UI structure stays fixed.
        val noisy = object : PhoneActions by phone {
            override suspend fun awaitChange(clock: Clock, after: Long, timeoutMs: Long) {
                clock.sleep(minOf(40L, timeoutMs))
                phone.changed()
            }
        }
        val settled = Settle.waitForQuiet(noisy, clock, actionMs)
        val elapsed = clock.now - actionMs
        assertTrue(settled, "should settle via structural hash instead of hitting 2500 ms cap")
        assertTrue(elapsed < 1200L, "expected early structural settle (<1200ms), got ${elapsed}ms")
    }

    @Test fun settleDoesNotFalselySettleWhileStructureKeepsChanging() = runTest {
        phone.speed = ActionSpeed.FAST
        phone.show("Step 0" to (100.0 to 200.0))
        val actionMs = clock.now
        var tick = 0
        val changing = object : PhoneActions by phone {
            override suspend fun awaitChange(clock: Clock, after: Long, timeoutMs: Long) {
                clock.sleep(minOf(40L, timeoutMs))
                tick++
                phone.show("Step $tick" to (100.0 to 200.0))
            }
        }
        val settled = Settle.waitForQuiet(changing, clock, actionMs)
        assertFalse(settled)
        assertTrue(clock.now - actionMs >= Settle.CAP_MS)
    }

    @Test fun screenCaptureAndUploadAvoidRedundantTreeReadsWhenUnchanged() = runTest {
        phone.speed = ActionSpeed.STABLE
        phone.show("Hello" to (100.0 to 100.0))
        var snapshots = 0
        val counted = object : PhoneActions by phone {
            override suspend fun snapshot(): ScreenSnapshot {
                snapshots++
                return phone.snapshot()
            }
        }
        val dispatcher = PhoneDispatcher(counted, clock, upload = { "gadget-data/android-screen.jpg" })
        val result = dispatcher.handle("phone.screen", JsonObject(emptyMap()))
        assertEquals(JsonPrimitive(true), result["ok"])
        assertEquals(1, snapshots, "expected a single tree read when no events occur during capture and upload")
        val payload = result["payload"]!!.jsonObject
        assertEquals("AQID", payload["data_base64"]!!.jsonPrimitive.content)
        assertEquals("gadget-data/android-screen.jpg", payload["vm_image_path"]!!.jsonPrimitive.content)
    }

    @Test fun uploadStillRejectsScreenChangedDuringUpload() = runTest {
        phone.speed = ActionSpeed.STABLE
        phone.show("Hello" to (100.0 to 100.0))
        val dispatcher = PhoneDispatcher(phone, clock, upload = {
            phone.windowValue++
            "gadget-data/android-screen.jpg"
        })
        val result = dispatcher.handle("phone.screen", JsonObject(emptyMap()))
        assertEquals(JsonPrimitive(false), result["ok"])
        assertEquals("screen changed during upload", result["error"]!!.jsonPrimitive.content)
    }

    @Test fun balancedModeTriggersVisualFallbackForSparseSurfacePages() = runTest {
        phone.speed = ActionSpeed.BALANCED
        phone.show("Back" to (40.0 to 60.0))
        var suggestVisual = false
        val surfacePhone = object : PhoneActions by phone {
            override suspend fun snapshot() = phone.snapshot().copy(visualFallbackSuggested = suggestVisual)
        }
        val dispatcher = PhoneDispatcher(surfacePhone, clock)
        val normal = dispatcher.handle("phone.screen", JsonObject(emptyMap()))["payload"]!!.jsonObject
        assertNull(normal["data_base64"])

        suggestVisual = true
        val canvasPage = dispatcher.handle("phone.screen", JsonObject(emptyMap()))["payload"]!!.jsonObject
        assertNotNull(canvasPage["data_base64"])
    }

    @Test fun actionResultObservationIdCanAuthorizeNextTapAndSeedDelta() = runTest {
        phone.speed = ActionSpeed.BALANCED
        phone.show("Next" to (100.0 to 200.0))
        phone.onTap = { _, _ -> phone.show("Confirm" to (200.0 to 400.0), "Cancel" to (200.0 to 500.0)) }
        val dispatcher = PhoneDispatcher(phone, clock)

        val tap1 = dispatcher.handle("phone.tap", JsonObject(mapOf("label" to JsonPrimitive("Next"))))
        assertTrue(tap1["ok"]!!.jsonPrimitive.boolean)
        val obsId = tap1["payload"]!!.jsonObject["observation_id"]!!.jsonPrimitive.content

        // Reuse the action's observation_id directly for a delta screen read without full texts.
        val delta = dispatcher.handle("phone.screen", JsonObject(mapOf("since_observation_id" to JsonPrimitive(obsId))))
        val deltaPayload = delta["payload"]!!.jsonObject
        assertNull(deltaPayload["texts"])
        assertNotNull(deltaPayload["text_delta"])

        // Perform another action and immediately use its returned observation_id for a dp tap (skipping phone.screen).
        val tap2 = dispatcher.handle("phone.tap", JsonObject(mapOf("label" to JsonPrimitive("Confirm"))))
        val obs2 = tap2["payload"]!!.jsonObject["observation_id"]!!.jsonPrimitive.content
        val dpTap = dispatcher.handle(
            "phone.tap",
            JsonObject(mapOf("x" to JsonPrimitive(200), "y" to JsonPrimitive(500), "observation_id" to JsonPrimitive(obs2))),
        )
        assertTrue(dpTap["ok"]!!.jsonPrimitive.boolean, dpTap.toString())
        assertEquals(200.0 to 500.0, phone.taps.last())
    }

    @Test fun deltaHistoryCompressesShiftedListsViaCopyAndReplace() = runTest {
        phone.speed = ActionSpeed.BALANCED
        val baseRows = (0..7).map { i ->
            ScreenItem("Item $i", 10.0, 80.0 + i * 70, 300.0, 130.0 + i * 70, app = phone.pkg, windowId = 1)
        }
        phone.items = baseRows.toMutableList()
        phone.changed()
        val dispatcher = PhoneDispatcher(phone, clock)
        val first = dispatcher.handle("phone.screen", JsonObject(emptyMap()))["payload"]!!.jsonObject
        val obs1 = first["observation_id"]!!.jsonPrimitive.content

        // Insert a new top row so every existing row shifts down by +1 index (breaks naive positional diff).
        val inserted = ScreenItem("Breaking News", 10.0, 10.0, 300.0, 60.0, app = phone.pkg, windowId = 1)
        phone.items = (listOf(inserted) + baseRows).toMutableList()
        phone.changed()

        val next = dispatcher.handle("phone.screen", JsonObject(mapOf("since_observation_id" to JsonPrimitive(obs1))))["payload"]!!.jsonObject
        assertNull(next["texts"], "shifted list should still emit text_delta instead of full texts")
        val td = next["text_delta"]!!.jsonObject
        val copies = td["copy"]!!.jsonArray
        assertEquals(1, copies.size)
        val block = copies[0].jsonArray.map { it.jsonPrimitive.int }
        assertEquals(listOf(0, 1, 8), block)
        assertEquals(setOf("0"), td["replace"]!!.jsonObject.keys)
    }

    @Test fun compactModeCollapsesRowsAndShortensResourceIds() = runTest {
        phone.speed = ActionSpeed.BALANCED
        phone.items = mutableListOf(
            ScreenItem("Wi-Fi", 20.0, 100.0, 180.0, 130.0, clickable = true, app = phone.pkg, windowId = 1,
                row = 0, listKey = "root/0", resourceId = "${phone.pkg}:id/row_title"),
            ScreenItem("Office-5G", 20.0, 132.0, 180.0, 156.0, clickable = false, app = phone.pkg, windowId = 1,
                row = 0, listKey = "root/0", resourceId = "${phone.pkg}:id/row_summary"),
            ScreenItem("", 340.0, 20.0, 390.0, 60.0, clickable = true, app = phone.pkg, windowId = 1,
                resourceId = "${phone.pkg}:id/search_icon"),
        )
        phone.changed()
        val dispatcher = PhoneDispatcher(phone, clock)
        val payload = dispatcher.handle("phone.screen", JsonObject(mapOf("compact" to JsonPrimitive(true))))["payload"]!!.jsonObject
        assertEquals(true, payload["compact"]!!.jsonPrimitive.boolean)
        assertEquals(phone.pkg, payload["package"]!!.jsonPrimitive.content)
        val texts = payload["texts"]!!.jsonArray.map { it.jsonObject }
        assertEquals(2, texts.size)
        val collapsedRow = texts.first { it["text"]!!.jsonPrimitive.content.contains("Wi-Fi") }
        assertEquals("Wi-Fi · Office-5G", collapsedRow["text"]!!.jsonPrimitive.content)
        assertNull(collapsedRow["resource_id"], "labeled items drop redundant resource_id in compact mode")
        val icon = texts.first { it["text"]!!.jsonPrimitive.content.isEmpty() }
        assertEquals("id/search_icon", icon["resource_id"]!!.jsonPrimitive.content)
    }

    @Test fun phoneOpenSupportsAllowListedSystemPagesAndRespectsBlocked() = runTest {
        val opened = mutableListOf<SystemPage>()
        var policy = OwnerPolicy()
        val pagePhone = object : PhoneActions by phone {
            override suspend fun openPage(page: SystemPage): Boolean {
                opened += page
                phone.pkg = page.pkg
                phone.show("WLAN" to (100.0 to 100.0))
                return true
            }
        }
        val dispatcher = PhoneDispatcher(pagePhone, clock, owner = { policy })

        val ok = dispatcher.handle(
            "phone.open",
            JsonObject(mapOf("name" to JsonPrimitive("Settings"), "page" to JsonPrimitive("wifi"))),
        )
        assertTrue(ok["ok"]!!.jsonPrimitive.boolean, ok.toString())
        assertEquals(listOf(SystemPage.WIFI), opened)
        assertEquals("system_intent", ok["payload"]!!.jsonObject["via"]!!.jsonPrimitive.content)
        assertEquals("wifi", ok["payload"]!!.jsonObject["page"]!!.jsonPrimitive.content)

        // Unknown / arbitrary page rejected
        val invalid = dispatcher.handle(
            "phone.open",
            JsonObject(mapOf("name" to JsonPrimitive("Settings"), "page" to JsonPrimitive("intent://evil"))),
        )
        assertFalse(invalid["ok"]!!.jsonPrimitive.boolean)

        // Blocked Settings package still blocks Tier-0 page jump
        policy = OwnerPolicy(blockedPackages = setOf("com.android.settings"))
        val blocked = dispatcher.handle(
            "phone.open",
            JsonObject(mapOf("name" to JsonPrimitive("settings:bluetooth"))),
        )
        assertFalse(blocked["ok"]!!.jsonPrimitive.boolean)
        assertEquals(1, opened.size)
    }
}