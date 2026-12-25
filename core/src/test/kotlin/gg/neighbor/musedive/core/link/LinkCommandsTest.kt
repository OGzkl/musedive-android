// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.link

import gg.neighbor.musedive.core.command.FakeClock
import gg.neighbor.musedive.core.command.FakePhone
import gg.neighbor.musedive.core.command.OwnerPolicy
import gg.neighbor.musedive.core.command.PhoneActions
import gg.neighbor.musedive.core.command.PhoneDispatcher
import gg.neighbor.musedive.core.command.ScreenItem
import gg.neighbor.musedive.core.command.TapKind
import gg.neighbor.musedive.core.fake.FakeMuse
import gg.neighbor.musedive.core.muse.boolean
import gg.neighbor.musedive.core.muse.obj
import gg.neighbor.musedive.core.muse.string
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Muse's commands through the whole link into the real dispatcher, with a phone in memory: queueing, expiry,
 * concurrent calls and the error texts Muse reads. Virtual time; fake tokens.
 */
class LinkCommandsTest {
    /** A phone whose taps wait for [release], so a command can be kept running. */
    private class SlowPhone(val inner: FakePhone) : PhoneActions by inner {
        val tapping = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        override suspend fun tap(x: Double, y: Double, kind: TapKind, target: ScreenItem?): String? {
            tapping.complete(Unit)
            release.await()
            return inner.tap(x, y, kind, target)
        }
    }

    private class Setup(val muse: FakeMuse, val phone: FakePhone, val dispatcher: PhoneDispatcher, val connection: GadgetConnection)

    private fun TestScope.link(
        policy: () -> OwnerPolicy = { OwnerPolicy() },
        phoneOf: (FakePhone) -> PhoneActions = { it },
    ): Setup {
        val muse = FakeMuse(backgroundScope)
        val phone = FakePhone(FakeClock()).apply { show("設定" to (100.0 to 200.0), "Wi-Fi" to (100.0 to 300.0)) }
        lateinit var connection: GadgetConnection
        val dispatcher = PhoneDispatcher(phoneOf(phone), phone.clock, policy,
            museConnected = { connection.session?.isRegistered == true },
            upload = { jpeg -> connection.session?.let { if (it.uploadFile(GadgetTools.SCREEN_UPLOAD_PATH, jpeg, "android-screen.jpg", "image/jpeg")) GadgetTools.SCREEN_UPLOAD_PATH else null } })
        connection = GadgetConnection(muse.record(), muse.http, muse.sockets, "0.1.0", onInvoke = dispatcher::handle,
            onState = { if (it != LinkState.Connected) dispatcher.museGone() })
        backgroundScope.launch { connection.run() }
        return Setup(muse, phone, dispatcher, connection)
    }

    private fun params(vararg pairs: Pair<String, Any>) = JsonObject(pairs.associate { (k, v) ->
        k to when (v) {
            is String -> JsonPrimitive(v)
            is Number -> JsonPrimitive(v)
            is Boolean -> JsonPrimitive(v)
            else -> error("unsupported $v")
        }
    })

    private fun JsonObject.texts() = obj("payload")?.get("texts").toString()

    @Test
    fun theIphoneToolsAreRegisteredExactlyAsDefined() = runTest {
        val s = link()
        val params = s.muse.awaitRegistered(1).registered.await()
        assertEquals(GadgetTools.commands, params.obj("commands_v2"))
        assertEquals(MuseApi.registerParams(s.muse.nodeId, "0.1.0"), params)
        for ((name, tool) in GadgetTools.commands) {
            val t = tool as JsonObject
            assertTrue(t.string("description")!!.length in 20..1_200, name)
            assertTrue((t["timeout_ms"] as JsonPrimitive).content.toInt() in 15_000..120_000, name)
        }
    }

    @Test
    fun commandsRoundTripWithTheIphoneResultShapes() = runTest {
        val s = link()
        val vm = s.muse.awaitRegistered(1)
        val screen = vm.invoke("phone.screen", params("include_image" to false, "upload" to false))!!
        assertEquals(true, screen.boolean("ok"), screen.toString())
        assertTrue("設定" in screen.texts())
        val tap = vm.invoke("phone.tap", params("label" to "Wi-Fi"))!!
        assertEquals("click_action", tap.obj("payload")!!.string("via"))
        val health = vm.invoke("device.health")!!.obj("payload")!!
        assertEquals(true, health.boolean("muse_connected"))
        assertEquals("android", health.string("platform"))
        val guide = vm.invoke("device.guide")!!.obj("payload")!!
        assertEquals("markdown", guide.string("format"))
    }

    @Test
    fun concurrentCallsKeepTheirOrderAndEachGetsOneResult() = runTest {
        lateinit var slow: SlowPhone
        val s = link(phoneOf = { SlowPhone(it).also { p -> slow = p } })
        val vm = s.muse.awaitRegistered(1)
        val calls = listOf("phone.tap" to params("label" to "設定")) +
            List(10) { "phone.back" to params() } + List(10) { "device.health" to params() }
        val all = async { vm.invokeAll(calls) }
        slow.tapping.await()
        testScheduler.advanceTimeBy(1_000)
        assertEquals(0, s.phone.globals.size, "the backs wait in line behind the tap")
        slow.release.complete(Unit)
        val results = all.await()
        assertEquals(21, results.size)
        assertTrue(results.all { it?.boolean("ok") == true }, results.toString())
        assertEquals(21, results.map { it!!.string("id") }.toSet().size, "one result per call")
        assertEquals(10, s.phone.globals.size)
    }

    @Test
    fun healthIsAnsweredWhileAnActionRuns() = runTest {
        lateinit var slow: SlowPhone
        val s = link(phoneOf = { SlowPhone(it).also { p -> slow = p } })
        val vm = s.muse.awaitRegistered(1)
        val tap = async { vm.invoke("phone.tap", params("label" to "設定")) }
        slow.tapping.await()
        assertEquals(true, vm.invoke("device.health")!!.boolean("ok"))
        assertTrue(tap.isActive)
        slow.release.complete(Unit)
        assertEquals(true, tap.await()!!.boolean("ok"))
    }

    @Test
    fun aCallThatWaitsTooLongInLineIsAnsweredWithTheQueueTimeout() = runTest {
        lateinit var slow: SlowPhone
        val s = link(phoneOf = { SlowPhone(it).also { p -> slow = p } })
        val vm = s.muse.awaitRegistered(1)
        val first = async { vm.invoke("phone.tap", params("label" to "設定")) }
        slow.tapping.await()
        val start = testScheduler.currentTime
        val waiting = vm.invoke("phone.back")!!
        assertEquals("another phone action is still running (queue timeout)", waiting.string("error"))
        assertEquals(13_000L, testScheduler.currentTime - start, "phone.back: 20 s - 5 s longest run - 2 s way back")
        slow.release.complete(Unit)
        assertEquals(true, first.await()!!.boolean("ok"))
    }

    @Test
    fun callsCaughtByADroppedLinkDoNotBlockTheNextLink() = runTest {
        lateinit var slow: SlowPhone
        val s = link(phoneOf = { SlowPhone(it).also { p -> slow = p } })
        val first = s.muse.awaitRegistered(1)
        val stuck = async { first.invoke("phone.tap", params("label" to "設定")) }
        slow.tapping.await()
        val queued = async { first.invoke("phone.back") }
        testScheduler.advanceTimeBy(100)
        first.hangUp()
        assertEquals(null, stuck.await(), "Muse never hears back from a link that is gone")
        assertEquals(null, queued.await())
        val second = s.muse.awaitRegistered(2)
        val back = second.invoke("phone.back")!!
        assertEquals(true, back.boolean("ok"), back.toString())
        assertEquals(1, s.phone.globals.size, "the dropped call never ran")
    }

    @Test
    fun errorTextsReachMuseAsTheDispatcherWroteThem() = runTest {
        var policy = OwnerPolicy()
        val s = link(policy = { policy })
        val vm = s.muse.awaitRegistered(1)
        suspend fun error(command: String, p: JsonObject = params()) = vm.invoke(command, p)!!.also {
            assertEquals(false, it.boolean("ok"), it.toString())
        }.string("error")

        assertEquals("unknown command: phone.fly", error("phone.fly"))
        assertEquals("phone.tap requires x and y, or label", error("phone.tap"))
        assertEquals("label not found on screen", error("phone.tap", params("label" to "Bluetooth")))
        assertEquals("unknown direction: sideways (use down, up, left, right)", error("phone.swipe", params("direction" to "sideways")))
        assertTrue(error("phone.run", params("plan" to "TAP x"))!!.startsWith("invalid plan: "))
        policy = OwnerPolicy(paused = true)
        assertEquals("paused by the owner", error("phone.back"))
        policy = OwnerPolicy(blockedPackages = setOf("com.example.app"))
        assertEquals("blocked by the owner's settings", error("phone.screen"))
        policy = OwnerPolicy()
        s.phone.accessibility = false
        assertEquals(PhoneDispatcher.NOT_READY, error("phone.screen"))
        val pending = vm.expectResult("n")
        vm.sendControl(buildJsonObject {
            put("method", JsonPrimitive("link.invoke")); put("id", JsonPrimitive("n")); put("command", JsonPrimitive(7))
        })
        val reply = pending.await()
        assertEquals("command must be a string", reply.string("error"))
    }

    @Test
    fun theOwnerStoppingACommandTellsMuse() = runTest {
        lateinit var slow: SlowPhone
        val s = link(phoneOf = { SlowPhone(it).also { p -> slow = p } })
        val vm = s.muse.awaitRegistered(1)
        val tap = async { vm.invoke("phone.tap", params("label" to "設定")) }
        slow.tapping.await()
        s.dispatcher.stopAll()
        assertEquals("stopped by the owner", tap.await()!!.string("error"))
    }
}
