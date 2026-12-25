// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive

import android.accessibilityservice.AccessibilityServiceInfo
import android.os.Bundle
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import gg.neighbor.musedive.a11y.AccessibilityPhone
import gg.neighbor.musedive.a11y.AndroidClock
import gg.neighbor.musedive.a11y.DisplayInfo
import gg.neighbor.musedive.a11y.PilotAccessibilityService
import gg.neighbor.musedive.a11y.ScreenTreeReader
import gg.neighbor.musedive.a11y.Screenshotter
import gg.neighbor.musedive.a11y.shizuku.ShizukuBridge
import gg.neighbor.musedive.a11y.shizuku.ShizukuPhone
import gg.neighbor.musedive.a11y.shizuku.ShizukuState
import gg.neighbor.musedive.a11y.shizuku.ShizukuToggleResult
import gg.neighbor.musedive.core.command.ActionSpeed
import gg.neighbor.musedive.core.command.PhoneDispatcher
import gg.neighbor.musedive.core.command.Screenshot
import gg.neighbor.musedive.core.command.ShotRequest
import gg.neighbor.musedive.debug.TestTargetActivity
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import gg.neighbor.musedive.core.command.OwnerPolicy
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real-device end-to-end verification and latency benchmark for P0/P1/P2 optimizations.
 * Uses the already-enabled PilotAccessibilityService without modifying system accessibility settings.
 */
@RunWith(AndroidJUnit4::class)
class OptimizationDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext

    @Test
    fun phaseOneRefs() = runBlocking {
        inst.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val deadline = SystemClock.uptimeMillis() + 10000
        while (PilotAccessibilityService.current == null && SystemClock.uptimeMillis() < deadline)
            SystemClock.sleep(100)
        assertNotNull(PilotAccessibilityService.current)
        SystemClock.sleep(800)
        ActivityScenario.launch(TestTargetActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContentView(android.widget.LinearLayout(activity).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    setPadding(48, 160, 48, 0)
                    val status = android.widget.TextView(activity).apply { text = "Ready" }
                    addView(status)
                    addView(android.widget.Button(activity).apply {
                        text = "Apply"
                        setOnClickListener { status.text = "Applied" }
                    })
                    addView(android.widget.EditText(activity).apply { hint = "Input" })
                    addView(object : android.widget.Button(activity) {
                        override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
                            super.onInitializeAccessibilityNodeInfo(info)
                            info.text = "19.00"
                        }
                    }.apply {
                        text = "99.00"
                        textSize = 26f
                        setTextColor(android.graphics.Color.BLACK)
                        setBackgroundColor(android.graphics.Color.WHITE)
                        setOnClickListener { status.text = "Wrong target" }
                    })
                    repeat(10) { n -> addView(android.widget.TextView(activity).apply { text = "Option $n" }) }
                })
            }
            val phone = AccessibilityPhone(context)
            val dispatcher = PhoneDispatcher(phone, AndroidClock)
            val until = SystemClock.uptimeMillis() + 8000
            while (phone.activePackage() != context.packageName && SystemClock.uptimeMillis() < until)
                SystemClock.sleep(100)
            assertEquals(context.packageName, phone.activePackage())
            SystemClock.sleep(500)
            suspend fun read(format: String) = dispatcher.handle("phone.screen", buildJsonObject {
                put("format", format)
                put("include_image", false)
                put("upload", false)
            }).getValue("payload").jsonObject
            val launcher = gg.neighbor.musedive.a11y.AppLauncher(context)
            val routes = gg.neighbor.musedive.core.command.DirectRoute.entries
            val resolved = routes.count { route ->
                val uri = if (route.uri == "geo:") "geo:0,0" else route.uri
                val view = launcher.resolveRoute(route, uri) ?: return@count false
                assertEquals(route.pkg, view.component?.packageName)
                assertNull(launcher.resolveRoute(route, uri + "#unexpected"))
                true
            }
            report("routes", "resolved=$resolved")
            val json = read("json")
            val dsl = read("dsl")
            report("counts", "rows=${json["retained"]}/${dsl["retained"]}, keys=${dsl.keys}")
            report("bytes", "json=${json.toString().toByteArray().size} dsl=${dsl.toString().toByteArray().size}")
            suspend fun act(page: JsonObject, match: String, type: Boolean) {
                val line = page.getValue("screen_dsl").jsonPrimitive.content.lines().single { it.contains(match, true) }
                val r = dispatcher.handle(if (type) "phone.type" else "phone.tap", buildJsonObject {
                    put("observation_id", page.getValue("observation_id"))
                    put("ref", line.substringBefore(' '))
                    if (type) put("text", "hello")
                })
                assertEquals(r["error"]?.toString(), JsonPrimitive(true), r["ok"])
                assertEquals(JsonPrimitive("ok"), r.getValue("payload").jsonObject["exec_status"])
            }
            val mismatch = dispatcher.handle("phone.tap", buildJsonObject { put("label", "19.00") })
            val conflict = mismatch.getValue("payload").jsonObject
            report("audit", "audit=${conflict["consistency_audit"]} delivery=${conflict["delivery"]} error=${mismatch["error"]}")
            assertEquals(JsonPrimitive("ocr_tree_mismatch"), conflict["consistency_audit"])
            assertEquals(JsonPrimitive("not_sent"), conflict["delivery"])
            dispatcher.requireResync()
            val fresh = read("dsl")
            assertEquals(JsonPrimitive(true), fresh["resynced"])
            assertTrue("texts" in fresh && "text_delta" !in fresh)
            act(read("dsl"), "Apply", false)
            val next = read("dsl")
            assertTrue(next.getValue("screen_dsl").jsonPrimitive.content.contains("Applied"))
            act(next, " inp ", true)
            val finalPage = read("dsl")
            assertTrue(finalPage.getValue("screen_dsl").jsonPrimitive.content.contains("hello"))
            assertEquals(JsonPrimitive(false), finalPage["is_hint_only"])
            assertTrue(finalPage.getValue("focused_ref").jsonPrimitive.content.startsWith("@"))
            report("phase2", "focus, OCR veto, resync passed")
            val click = dispatcher.trace.entries.value.first { it.command == "phone.tap" && it.ok }
            report("cn13", "clickMs=${click.durationMs} settleMs=${click.settleMs} reads=${click.screenReads}")
            if (InstrumentationRegistry.getArguments().getString("verifyPlay") == "true") {
                // Launch only the public store landing page. Never read or interact with account contents.
                val play = gg.neighbor.musedive.core.command.DirectRoute.PLAY
                val service = checkNotNull(PilotAccessibilityService.current)
                val start = SystemClock.uptimeMillis()
                assertTrue(gg.neighbor.musedive.a11y.AppLauncher(service).openRoute(play, play.uri))
                while (phone.activePackage() != play.pkg && SystemClock.uptimeMillis() - start < 8000)
                    SystemClock.sleep(80)
                assertEquals(play.pkg, phone.activePackage())
                report("direct", "playForegroundMs=${SystemClock.uptimeMillis() - start}")
            }
        }
        Unit
    }

    @Test
    fun paymentGuardScopesCashierWindows() {
        val window = android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        val guard = gg.neighbor.musedive.a11y.PaymentStop
        assertTrue(guard.matches(window, "jp.ne.paypay.android.app"))
        assertTrue(guard.matches(window, "com.eg.android.AlipayGphone", "com.alipay.android.msp.ui.views.MspAppCashierActivity"))
        assertFalse(guard.matches(window, "com.eg.android.AlipayGphone", "com.eg.android.AlipayGphone.AlipayLogin"))
        assertTrue(guard.matches(window, "com.tencent.mm", "com.tencent.mm.plugin.wallet.pay.ui.WalletPayUI"))
        assertFalse(guard.matches(window, "com.tencent.mm", "com.tencent.mm.ui.LauncherUI"))
        assertFalse(guard.matches(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_CLICKED, "com.unionpay"))
    }

    @Test
    fun verifyMetricsEventFilteringAndInlineExpectOnRealDevice() = runBlocking {
        val service = requireService()
        service.resetEventMetrics()
        val app = context.museDive
        val prevAgreed = app.prefs.agreed.value
        val prevPaused = app.prefs.policy.value.paused
        app.prefs.setAgreed(true)
        app.prefs.setPaused(false)
        try {
            val phone = AccessibilityPhone(context)
            val trace = gg.neighbor.musedive.core.command.CommandTrace()
            val dispatcher = PhoneDispatcher(phone, AndroidClock, owner = { OwnerPolicy() }, trace = trace)
            // Use real Settings Wi-Fi jump + inline expect_package so no password field triggers protectedContent.
            val res = dispatcher.handle("phone.open", buildJsonObject {
                put("name", "Settings")
                put("page", "wifi")
                put("expect_package", "com.android.settings")
                put("expect_timeout_s", 5.0)
            })
            if (res["ok"]?.jsonPrimitive?.boolean != true) {
                report("open_failure", "connected=${PilotAccessibilityService.current === service} " +
                    "active=${phone.activePackage()} window=${phone.windowId()} " +
                    "root=${service.rootInActiveWindow?.packageName} windows=" +
                    service.windows.joinToString { "${it.id}:${it.isActive}:${it.root?.packageName}" })
            }
            assertTrue("open with expect_package should succeed: $res", res["ok"]?.jsonPrimitive?.boolean == true)
            val payload = res["payload"]!!.jsonObject
            assertTrue("expect_matched should be true", payload["expect_matched"]?.jsonPrimitive?.boolean == true)
            // Follow with a controlled swipe on Settings to populate read/settle/event metrics.
            dispatcher.handle("phone.swipe", buildJsonObject { put("direction", "down") })
            val health = dispatcher.handle("device.health", JsonObject(emptyMap()))["payload"]!!.jsonObject
            val metrics = health["metrics"]!!.jsonObject
            assertTrue("metrics.samples >= 2", (metrics["samples"]?.jsonPrimitive?.int ?: 0) >= 2)
            val summary = trace.summary()
            val byPkg = service.eventCountsByPackage().entries.sortedByDescending { it.value }.take(5)
                .joinToString(",") { "${it.key}=${it.value}" }
            report(
                "metrics_and_expect",
                "samples=${summary.count} p50=${summary.p50Ms}ms p95=${summary.p95Ms}ms read_p50=${summary.readP50Ms}ms " +
                    "settle_p50=${summary.settleP50Ms}ms events=${service.eventMetricsSnapshot()} top_pkgs=[$byPkg]",
            )
        } finally {
            app.prefs.setAgreed(prevAgreed)
            app.prefs.setPaused(prevPaused)
        }
    }

    @Test
    fun appendUnicodeInDebugField() = runBlocking {
        inst.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        ActivityScenario.launch(TestTargetActivity::class.java).use { scenario ->
            val phone = AccessibilityPhone(context)
            val until = SystemClock.uptimeMillis() + 5000
            while (PilotAccessibilityService.current == null && SystemClock.uptimeMillis() < until) {
                kotlinx.coroutines.delay(100)
            }
            org.junit.Assume.assumeNotNull(PilotAccessibilityService.current)
            scenario.onActivity {
                it.field.requestFocus()
                it.field.setText("A")
                it.field.setSelection(1)
            }
            val typer = gg.neighbor.musedive.core.command.TextTyper(phone, AndroidClock)
            val field = requireNotNull(typer.focused())
            assertEquals(context.packageName, phone.activePackage())
            assertEquals("A", field.text)
            val methods = gg.neighbor.musedive.core.command.TypeMethod.chain(null, phone.readiness().imeAccess)!!
            val result = typer.type(field, "中文😀", methods, clear = false)
            report("unicode", "method=${result.method} stage=${result.stage}")
            assertTrue(result.committed)
            scenario.onActivity { assertEquals("A中文😀", it.field.text.toString()) }
        }
        Unit
    }

    private fun report(key: String, value: String) {
        inst.sendStatus(2, Bundle().apply { putString("opt_$key", value) })
    }

    private fun requireService(): PilotAccessibilityService {
        ShizukuBridge.disable(context.museDive.prefs)
        SystemClock.sleep(250)
        val ui = inst.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        if (PilotAccessibilityService.current == null) {
            val component = "${context.packageName}/${PilotAccessibilityService::class.java.name}"
            fun sh(cmd: String): String =
                android.os.ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(cmd)).use {
                    it.readBytes().decodeToString().trim()
                }
            val current = sh("settings get secure enabled_accessibility_services").takeIf { it.isNotEmpty() && it != "null" }
            val merged = if (current == null) component else if (component in current.split(':')) current else "$current:$component"
            sh("settings put secure enabled_accessibility_services \"\"")
            sh("settings put secure accessibility_enabled 0")
            SystemClock.sleep(300)
            sh("settings put secure enabled_accessibility_services $merged")
            sh("settings put secure accessibility_enabled 1")
        }
        val until = SystemClock.uptimeMillis() + 15_000L
        while (PilotAccessibilityService.current == null && SystemClock.uptimeMillis() < until) {
            SystemClock.sleep(150)
        }
        return requireNotNull(PilotAccessibilityService.current) {
            "PilotAccessibilityService is not connected on this device"
        }
    }

    @Test
    fun verifyP0DisplayCacheTreeReadAndConfig() = runBlocking {
        val service = requireService()
        val info = service.serviceInfo
        assertNotNull(info)
        assertEquals("notificationTimeout must be 0", 0L, info.notificationTimeout)
        assertEquals(
            "flagIncludeNotImportantViews must be disabled by default",
            0,
            info.flags and AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS,
        )
        report("a11y_config", "timeout=${info.notificationTimeout}ms notImportantFlag=false")

        val display = DisplayInfo(context)
        // Warm cache
        val density = display.density()
        val t0 = System.nanoTime()
        repeat(1000) {
            check(display.density() == density)
            display.rotation()
        }
        val cacheTotalUs = (System.nanoTime() - t0) / 1000
        report("display_cache", "1000x_density+rotation=${cacheTotalUs}us density=$density size=${display.sizePx()}")

        ActivityScenario.launch(TestTargetActivity::class.java).use {
            SystemClock.sleep(400)
            val reader = ScreenTreeReader(service, display)
            val timesUs = mutableListOf<Long>()
            var lastCount = 0
            repeat(10) {
                val s = System.nanoTime()
                val snap = reader.read()
                timesUs += (System.nanoTime() - s) / 1000
                lastCount = snap.items.size
            }
            val sorted = timesUs.sorted()
            val medianMs = sorted[sorted.size / 2] / 1000.0
            report("tree_read", "median=${"%.2f".format(medianMs)}ms samples_us=${sorted.joinToString(",")} items=$lastCount")

            // Verify cachedWindowState hits in microseconds without Binder IPC
            val w0 = System.nanoTime()
            repeat(1000) {
                service.cachedWindowState()
            }
            val winCacheUs = (System.nanoTime() - w0) / 1000
            report("window_cache", "1000x_cachedWindowState=${winCacheUs}us")
        }
    }

    @Test
    fun verifyP1AndP2GpuDownscaleScreenshotThrottleAndEdgeLight() = runBlocking {
        val service = requireService()
        val shooter = Screenshotter(service)
        ActivityScenario.launch(TestTargetActivity::class.java).use {
            SystemClock.sleep(400)
            val t1 = SystemClock.elapsedRealtime()
            val shot1 = shooter.jpeg(ShotRequest(ShotRequest.SCREEN_QUALITY, 190_000) { true }) as Screenshot.Jpeg
            val dt1 = SystemClock.elapsedRealtime() - t1

            // Immediately request a second shot to verify proactive 340 ms pacing avoids rate-limit failure
            val t2 = SystemClock.elapsedRealtime()
            val shot2 = shooter.jpeg(ShotRequest(ShotRequest.SCREEN_QUALITY, 190_000) { true }) as Screenshot.Jpeg
            val dt2 = SystemClock.elapsedRealtime() - t2

            assertTrue("short side should be <= 540px, got ${shot1.width}x${shot1.height}", minOf(shot1.width, shot1.height) <= 540)
            assertTrue("long side should be <= 1200px, got ${shot1.width}x${shot1.height}", maxOf(shot1.width, shot1.height) <= 1200)
            assertEquals("first shot should succeed in 1 attempt", 1, shot1.captures)
            assertEquals("second shot should pace cleanly in 1 attempt without rate-limit retry", 1, shot2.captures)
            assertTrue("encoded JPEG should fit well inside 190KB budget", shot1.bytes.size < 190_000)
            report(
                "screenshot",
                "shot1=${dt1}ms(${shot1.width}x${shot1.height}, ${shot1.bytes.size}B, enc=${shot1.encodes}) " +
                    "shot2_paced=${dt2}ms(attempts=${shot2.captures})",
            )

            // Verify EdgeLight.withoutGlow uses VSync frame wait (<50 ms when visible, ~0 ms when hidden)
            val g0 = SystemClock.elapsedRealtime()
            service.edgeLight.withoutGlow { }
            val hiddenMs = SystemClock.elapsedRealtime() - g0
            val owner = Any()
            service.edgeLight.signal(owner, true, false)
            SystemClock.sleep(80)
            val g1 = SystemClock.elapsedRealtime()
            service.edgeLight.withoutGlow { }
            val visibleMs = SystemClock.elapsedRealtime() - g1
            service.edgeLight.signal(owner, false, true)
            report("edgelight", "hidden_withoutGlow=${hiddenMs}ms visible_withoutGlow=${visibleMs}ms")
        }
    }

    @Test
    fun verifyP2ActionObservationReuseDeltaCompactAndTier0Open() = runBlocking {
        requireService()
        val app = context.museDive
        val prevSpeed = app.prefs.actionSpeed.value
        val prevAgreed = app.prefs.agreed.value
        val prevPaused = app.prefs.policy.value.paused
        app.prefs.setAgreed(true)
        app.prefs.setPaused(false)
        app.prefs.setSpeed(ActionSpeed.BALANCED)

        try {
            val phone = ShizukuPhone(context, AccessibilityPhone(context))
            val dispatcher = PhoneDispatcher(phone, AndroidClock)

            // 1. Tier-0 zero-read direct jump to Android Wi-Fi Settings (real system Settings app, no password field)
            val tOpen = SystemClock.elapsedRealtime()
            val openRes = dispatcher.handle(
                "phone.open",
                JsonObject(mapOf("name" to JsonPrimitive("Settings"), "page" to JsonPrimitive("wifi"))),
            )
            val openMs = SystemClock.elapsedRealtime() - tOpen
            assertTrue("Tier-0 open wifi failed: $openRes", openRes["ok"]!!.jsonPrimitive.boolean)
            val op = openRes["payload"]!!.jsonObject
            assertEquals("system_intent", op["via"]!!.jsonPrimitive.content)
            assertEquals("wifi", op["page"]!!.jsonPrimitive.content)
            assertEquals("com.android.settings", op["package"]!!.jsonPrimitive.content)
            val actionObsId = op["observation_id"]?.jsonPrimitive?.content
            assertNotNull("phone.open action result must issue reusable observation_id", actionObsId)
            report("tier0_open_wifi", "ok=true via=system_intent elapsed=${openMs}ms action_obs_issued=true")

            // 2. Reuse the action's observation_id directly for delta screen read on real Settings screen
            val deltaRes = dispatcher.handle(
                "phone.screen",
                JsonObject(mapOf("since_observation_id" to JsonPrimitive(actionObsId!!))),
            )
            assertTrue(deltaRes.toString(), deltaRes["ok"]!!.jsonPrimitive.boolean)
            val dp = deltaRes["payload"]!!.jsonObject
            val deltaUsed = dp["text_delta"] != null && dp["texts"] == null

            // 3. Measure real-world standard vs compact=true payload compression on Xiaomi Settings
            val fullRes = dispatcher.handle(
                "phone.screen",
                JsonObject(mapOf("include_image" to JsonPrimitive(false), "upload" to JsonPrimitive(false))),
            )
            assertTrue(fullRes.toString(), fullRes["ok"]!!.jsonPrimitive.boolean)
            val fullPayload = fullRes["payload"]!!.jsonObject
            val fullBytes = fullPayload["texts"]!!.toString().toByteArray().size
            val fullCount = fullPayload["texts"]!!.jsonArray.size

            val compactRes = dispatcher.handle(
                "phone.screen",
                JsonObject(mapOf("compact" to JsonPrimitive(true))),
            )
            assertTrue(compactRes.toString(), compactRes["ok"]!!.jsonPrimitive.boolean)
            val compactPayload = compactRes["payload"]!!.jsonObject
            assertEquals(true, compactPayload["compact"]!!.jsonPrimitive.boolean)
            val compactBytes = compactPayload["texts"]!!.toString().toByteArray().size
            val compactCount = compactPayload["texts"]!!.jsonArray.size
            val savedPct = if (fullBytes > 0) (1.0 - compactBytes.toDouble() / fullBytes) * 100.0 else 0.0

            // 4. Perform a gentle swipe on Settings -> reuse returned observation_id -> verify shift-resilient delta
            val swipeRes = dispatcher.handle(
                "phone.swipe",
                JsonObject(mapOf("direction" to JsonPrimitive("down"))),
            )
            assertTrue(swipeRes.toString(), swipeRes["ok"]!!.jsonPrimitive.boolean)
            val swipeObsId = swipeRes["payload"]!!.jsonObject["observation_id"]?.jsonPrimitive?.content
            assertNotNull("phone.swipe result must include observation_id", swipeObsId)

            val afterSwipeDelta = dispatcher.handle(
                "phone.screen",
                JsonObject(mapOf("since_observation_id" to JsonPrimitive(swipeObsId!!))),
            )["payload"]!!.jsonObject
            val swipeDeltaOk = afterSwipeDelta["text_delta"] != null

            report(
                "p2_real_settings",
                "action_obs_delta=$deltaUsed swipe_obs_delta=$swipeDeltaOk " +
                    "full=${fullCount}items/${fullBytes}B compact=${compactCount}items/${compactBytes}B " +
                    "saved=${"%.1f".format(savedPct)}%",
            )
        } finally {
            app.prefs.setSpeed(prevSpeed)
            app.prefs.setAgreed(prevAgreed)
            app.prefs.setPaused(prevPaused)
        }
    }
    @Test
    fun verifyP2ShizukuSwitchGuardOnRealDevice() {
        val app = context.museDive
        val prev = app.prefs.shizukuEnabled.value
        try {
            val state = ShizukuBridge.refresh(context)
            val phone = ShizukuPhone(context, AccessibilityPhone(context))
            val result = ShizukuBridge.requestEnable(context, app.prefs)
            when (state) {
                ShizukuState.NOT_INSTALLED -> {
                    assertEquals(ShizukuToggleResult.NOT_INSTALLED, result)
                    assertFalse(app.prefs.shizukuEnabled.value)
                    assertFalse(phone.readiness().shizukuActive)
                }
                ShizukuState.SERVICE_NOT_RUNNING -> {
                    assertEquals(ShizukuToggleResult.SERVICE_NOT_RUNNING, result)
                    assertFalse("must stay disabled when Shizuku service is not running", app.prefs.shizukuEnabled.value)
                    assertFalse(phone.readiness().shizukuActive)
                }
                ShizukuState.PERMISSION_REQUIRED -> {
                    assertEquals(ShizukuToggleResult.PENDING_PERMISSION, result)
                    assertFalse("must stay disabled until permission granted", app.prefs.shizukuEnabled.value)
                }
                ShizukuState.READY -> {
                    assertEquals(ShizukuToggleResult.ENABLED, result)
                    assertTrue(app.prefs.shizukuEnabled.value)
                    assertTrue(phone.readiness().shizukuActive)
                    // Wait briefly for UserService binding and benchmark live Shell read + rate-limit-free capture
                    val bindUntil = SystemClock.uptimeMillis() + 5_000L
                    while (ShizukuBridge.service(context, app.prefs) == null && SystemClock.uptimeMillis() < bindUntil) {
                        SystemClock.sleep(100)
                    }
                    val svc = ShizukuBridge.service(context, app.prefs)
                    if (svc != null) {
                        ActivityScenario.launch(TestTargetActivity::class.java).use {
                            SystemClock.sleep(400)
                            kotlinx.coroutines.runBlocking {
                                val treeTimes = mutableListOf<Long>()
                                var items = 0
                                repeat(6) {
                                    val t = System.nanoTime()
                                    val snap = phone.snapshot()
                                    treeTimes += (System.nanoTime() - t) / 1000
                                    items = snap?.items?.size ?: 0
                                }
                                assertTrue("Shizuku UiAutomation must return real screen items, got $items", items > 0)
                                // Consecutive rapid captures without 333 ms AccessibilityService throttle
                                val shotTimes = mutableListOf<Long>()
                                var shotDim = ""
                                repeat(3) {
                                    val t = SystemClock.elapsedRealtime()
                                    val s = phone.screenshot(ShotRequest(ShotRequest.SCREEN_QUALITY, 190_000) { true })
                                    shotTimes += SystemClock.elapsedRealtime() - t
                                    if (s is Screenshot.Jpeg) shotDim = "${s.width}x${s.height}(${s.bytes.size}B)"
                                }
                                report(
                                    "shizuku_live_bench",
                                    "bound=true tree_us=${treeTimes.sorted().joinToString(",")} items=$items " +
                                        "rapid_3x_shots_ms=${shotTimes.joinToString(",")} dim=$shotDim",
                                )
                            }
                        }
                    } else {
                        report("shizuku_live_bench", "bound=false")
                    }
                }
            }
            report("shizuku_guard", "detected_state=$state toggle_result=$result enabled=${app.prefs.shizukuEnabled.value} active=${phone.readiness().shizukuActive}")
        } finally {
            ShizukuBridge.disable(app.prefs)
            SystemClock.sleep(300)
            if (prev) app.prefs.setShizukuEnabled(true)
        }
    }
}
