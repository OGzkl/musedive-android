package gg.neighbor.musedive.core.command

import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*

class Cn13Test {
    private val clock = FakeClock()
    private val base = FakePhone(clock)
    private val route = DirectRoute.ZHIHU
    private var scans = 0
    private var attempts = 0
    private var available = true
    private var blocked = false
    private val device = object : PhoneActions by base {
        override suspend fun launcherApps(): List<LauncherApp> {
            scans++
            return listOf(LauncherApp("Zhihu", route.pkg))
        }
        override suspend fun openRoute(route: DirectRoute, uri: String): Boolean {
            attempts++
            if (available) {
                base.pkg = route.pkg
                base.show("Hot" to (80.0 to 70.0))
            }
            return available
        }
    }
    private val d = PhoneDispatcher(device, clock, owner = {
        OwnerPolicy(blockedPackages = if (blocked) setOf(route.pkg) else emptySet())
    })
    private fun args(vararg pairs: Pair<String,String>) = JsonObject(pairs.associate { it.first to JsonPrimitive(it.second) })
    private fun JsonObject.body() = getValue("payload").jsonObject
    private suspend fun open(uri: String = route.uri) =
        d.handle("phone.open", args("uri" to uri, "package" to route.pkg))

    @Test fun allowlistIsExact() = runTest {
        for (uri in listOf("intent://evil", "file:///etc", "content://test", "tel:123", route.uri + "?next=evil",
            route.uri + "#token", "https://www.zhihu.com@evil.test/hot", DirectRoute.YOUTUBE.uri))
            assertEquals(JsonPrimitive(false), open(uri)["ok"])
        assertTrue(DirectRoute.BAIDU.accepts("geo:31.23,121.47"))
        assertFalse(DirectRoute.MAPS.accepts("geo:91,122"))
        assertFalse(DirectRoute.MAPS.accepts("geo:1,2?q=test"))
        assertFalse(DirectRoute.GMAIL.accepts("mailto:person@example.com"))
        blocked = true
        assertEquals(JsonPrimitive(false), open()["ok"])
        assertEquals(0, attempts)
        assertEquals(0, scans)
    }

    @Test fun remembersOnlyNavigationAndRechecksBlock() = runTest {
        val first = open().body()
        assertEquals(JsonPrimitive("foreground_only"), first["outcome"])
        assertEquals(JsonPrimitive("deep_link"), first["via"])
        assertEquals(JsonPrimitive(true), open().body()["route_reused"])
        assertEquals(1, scans)
        assertEquals(2, attempts)
        blocked = true
        assertEquals(JsonPrimitive(false), open()["ok"])
        assertEquals(2, attempts)
    }

    @Test fun unsupportedRouteFallsBackAndReprobes() = runTest {
        available = false
        assertEquals(JsonPrimitive("launcher_fallback"), open().body()["via"])
        open()
        assertEquals(1, attempts)
        assertEquals(2, base.launched.size)
        clock.sleep(61_000)
        available = true
        assertEquals(JsonPrimitive("deep_link"), open().body()["via"])
        assertEquals(2, attempts)
    }

    @Test fun silentChangedPageConvergesAndReusesLastProbe() = runTest {
        for (speed in listOf(ActionSpeed.BALANCED, ActionSpeed.FAST)) {
            base.speed = speed
            base.show("Go" to (70.0 to 80.0))
            base.onTap = { _, _ -> base.show("Done" to (70.0 to 80.0)) }
            val start = clock.now
            val out = d.handle("phone.tap", args("label" to "Go")).body()
            assertEquals(JsonPrimitive(true), out["stable_read_reused"])
            assertTrue(clock.now - start < speed.firstMs)
            assertEquals(3, d.trace.entries.value.first().screenReads)
            println("$speed silent: ${clock.now-start} ms vs ${speed.firstMs} ms")
        }
    }

    @Test fun unchangedPageDoesNotClaimEarlyProgress() = runTest {
        base.speed = ActionSpeed.FAST
        base.show("Go" to (70.0 to 80.0))
        val start = clock.now
        val out = d.handle("phone.tap", args("label" to "Go")).body()
        assertEquals(JsonPrimitive("no_op"), out["exec_status"])
        assertEquals(ActionSpeed.FAST.firstMs, clock.now - start)
    }

    @Test fun transientReadRetriesOnceWithoutWriting() = runTest {
        var reads = 0
        val flaky = object : PhoneActions by base {
            override suspend fun snapshot() = if (++reads == 1) null else base.snapshot()
        }
        val dispatcher = PhoneDispatcher(flaky, clock)
        val out = dispatcher.handle("phone.screen", args("format" to "dsl")).body()
        assertEquals(JsonPrimitive(true), out["recovered"])
        assertEquals(2, reads)
        assertTrue(base.taps.isEmpty())
    }

    @Test fun taskTimingsExcludeQueueAndNotificationGrace() {
        val trace = CommandTrace()
        trace.tasks.submit(100)
        trace.tasks.begin(400)
        trace.note(CommandTrace.Entry("phone.run", true, "ok", 320, 400, queueMs = 20, steps = listOf(100,200)))
        trace.tasks.finish(4000, true)
        val sample = trace.tasks.samples.value.single()
        assertEquals(620L, sample.elapsedMs)
        assertEquals(300L, sample.localMs)
        assertEquals(300L, sample.firstCommandMs)
        assertEquals(2, sample.steps)
        trace.tasks.begin(5000)
        trace.note(CommandTrace.Entry("phone.open", true, "ok", 100, 5000, unverified = true))
        trace.tasks.finish(7000, true)
        assertFalse(trace.tasks.samples.value.first().success)
    }
}
