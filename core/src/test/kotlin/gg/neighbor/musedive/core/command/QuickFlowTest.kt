package gg.neighbor.musedive.core.command

import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*

class QuickFlowTest {
    @Test fun explicitCancelAndTimeoutAreDifferent() = runTest {
        wechat()
        phone.items += node("验证码")
        for (reason in listOf(QuickFlow.Result.CANCELLED, QuickFlow.Result.TIMEOUT)) {
            val result = engine.run(QuickTask.SEARCH, takeover = { false }, dismissal = { reason }) { true }
            assertEquals(reason, result)
            assertEquals(reason.name, trace.entries.value.first().code)
            assertEquals(1, trace.entries.value.first().handoffs)
        }
        assertTrue(phone.taps.isEmpty())
    }
    @Test fun voiceRequiresExplicitPositiveNavigation() {
        assertEquals(QuickTask.LOCATION, LocalRoute.voice("请 帮 我 打开 定位 设置")?.task)
        assertEquals(QuickTask.SOUND, LocalRoute.voice("打开声音与振动")?.task)
        assertEquals(QuickTask.APPS, LocalRoute.voice("进入应用管理")?.task)
        assertEquals(QuickTask.DATE, LocalRoute.voice("打开日期和时间")?.task)
        assertEquals(QuickTask.SEARCH, LocalRoute.voice("打开微信然后进入搜索页面")?.task)
        for (line in listOf("不要打开微信", "打开微信发消息", "打开蓝牙", "关闭定位", "微信搜索", "取消", "打开微信再付款")) {
            assertNull(LocalRoute.voice(line))
        }
    }

    @Test fun rememberedSelectorCannotResolveAnotherContainer() = runTest {
        wechat()
        val id = "com.tencent.mm:id/nav_contacts"
        phone.items[1] = phone.items[1].copy(resourceId = id, role = "Button", within = "com.tencent.mm:id/tabs")
        val home = phone.items.toMutableList()
        var learned: String? = null
        phone.onTap = { _, _ -> phone.items = mutableListOf(node("新的朋友", 90.0)) }
        assertEquals(QuickFlow.Result.OK, engine.run(QuickTask.CONTACTS, rememberSelector = { learned = it }) { true })
        assertTrue(learned!!.contains("id/tabs"))
        phone.items = home
        phone.items[1] = phone.items[1].copy(within = "com.tencent.mm:id/other")
        phone.items += node("通讯录", 780.0)
        assertEquals(QuickFlow.Result.AMBIGUOUS, engine.run(QuickTask.CONTACTS, knownSelector = learned) { true })
        assertEquals(1, phone.taps.size)
    }

    @Test fun verifiedResourceCanResolveAmbiguityWithoutStoringText() = runTest {
        wechat()
        val id = "com.tencent.mm:id/nav_contacts"
        phone.items[1] = phone.items[1].copy(resourceId = id)
        val home = phone.items.toMutableList()
        var learned: String? = null
        phone.onTap = { _, _ -> phone.items = mutableListOf(node("新的朋友", 90.0)) }
        assertEquals(QuickFlow.Result.OK, engine.run(QuickTask.CONTACTS, rememberSelector = { learned = it }) { true })
        assertEquals(id, learned)
        phone.items = home
        phone.items += node("通讯录", 780.0)
        assertEquals(QuickFlow.Result.OK, engine.run(QuickTask.CONTACTS, knownSelector = learned) { true })
        assertTrue(trace.entries.value.first().reused)
        assertTrue(trace.entries.value.first().observations >= 4)
    }

    @Test fun noArrivalHasSeparateOutcome() = runTest {
        assertEquals(QuickFlow.Result.NOT_REACHED, engine.run(QuickTask.DATE) { true })
        assertTrue(phone.taps.isEmpty())
    }
    @Test fun handoffFlushesOldAndRejectsNewWork() = runTest {
        wechat()
        phone.items += node("登录")
        lateinit var old: CommandGate.Ticket
        assertEquals(QuickFlow.Result.UNVERIFIED, engine.run(QuickTask.SEARCH, takeover = {
            assertFalse(gate.enter(old))
            assertFalse(gate.enter(gate.reserve(500)))
            gate.expireAll()
            true
        }) { old = gate.reserve(500); true })
        assertTrue(gate.enter(gate.reserve(100)))
        gate.leave()
        assertTrue(phone.taps.isEmpty())
    }

    @Test fun chineseRoutesAreAnchored() {
        assertEquals(QuickTask.SEARCH, LocalRoute.parse("请帮我打开微信，进入搜索页面")?.task)
        assertEquals(QuickTask.CONTACTS, LocalRoute.parse("打开WX然后进入通讯录")?.task)
        assertEquals(QuickTask.WIFI, LocalRoute.parse("打开 Wi-Fi 设置")?.task)
        assertEquals(QuickTask.HOME, LocalRoute.parse("回到桌面")?.task)
        assertNull(LocalRoute.parse("不要打开微信"))
        assertNull(LocalRoute.parse("打开微信给小明发消息"))
        assertNull(LocalRoute.parse("打开蓝牙"))
        assertEquals("tv.danmaku.bili", LocalRoute.alias("Ｂ站"))
    }

    @Test fun launchesOnlyUniqueAllowedApps() = runTest {
        assertEquals(QuickFlow.Result.OK, engine.run(QuickTask.APP, "谷歌浏览器") { error("intent") })
        assertEquals(QuickFlow.Result.OK, engine.run(QuickTask.HOME) { error("intent") })
        phone.apps = listOf(LauncherApp("地图", "one"), LauncherApp("地图", "two"))
        assertEquals(QuickFlow.Result.AMBIGUOUS, engine.run(QuickTask.APP, "地图") { false })
        policy = OwnerPolicy(blockedPackages = setOf("one"))
        phone.apps = phone.apps.take(1)
        assertEquals(QuickFlow.Result.BLOCKED, engine.run(QuickTask.APP, "地图") { false })
        assertEquals(listOf("com.android.chrome"), phone.launched)
    }

    @Test fun resumeReadsFreshPageWithoutReplayingTap() = runTest {
        wechat()
        var prompts = 0
        assertEquals(QuickFlow.Result.OK, engine.run(QuickTask.CONTACTS, takeover = {
            prompts++
            phone.items = mutableListOf(node("新的朋友", 80.0))
            true
        }) { true })
        assertEquals(1, prompts)
        assertEquals(1, phone.taps.size)
    }

    @Test fun sensitiveScreenStopsAndCancelReleasesGate() = runTest {
        wechat()
        phone.items += node("验证码")
        assertEquals(QuickFlow.Result.UNVERIFIED, engine.run(QuickTask.SEARCH, takeover = { false }) { true })
        assertEquals(QuickFlow.Result.CHANGED, engine.run(QuickTask.SEARCH, takeover = {
            phone.pkg = "other"
            true
        }) { true })
        assertTrue(phone.taps.isEmpty())
    }

    private val clock = FakeClock()
    private val phone = FakePhone(clock)
    private val trace = CommandTrace()
    private val gate = CommandGate()
    private var policy = OwnerPolicy()
    private val engine = QuickFlow(phone, clock, gate, trace) { policy }
    private fun node(text: String, y: Double = 800.0) =
        ScreenItem(text, 0.0, y, 80.0, y + 40, app = phone.pkg)
    private fun wechat() {
        phone.pkg = QuickTask.SEARCH.pkg
        phone.items = mutableListOf(node("微信"), node("通讯录"), node("发现"), node("搜索", 50.0))
    }

    @Test fun localNavigationVerifiesAndRecordsSteps() = runTest {
        wechat()
        phone.onTap = { _, _ -> phone.items = mutableListOf(node("新的朋友", 80.0)) }
        assertEquals(QuickFlow.Result.OK, engine.run(QuickTask.CONTACTS) { true })
        assertEquals(1, phone.taps.size)
        assertEquals(3, trace.entries.value.single().steps.size)
        assertTrue(phone.shotsAsked.isEmpty())
    }

    @Test fun neverRepeatAnUnverifiedTap() = runTest {
        wechat()
        assertEquals(QuickFlow.Result.UNVERIFIED, engine.run(QuickTask.SEARCH) { true })
        assertEquals(1, phone.taps.size)
    }

    @Test fun ambiguityAndPolicyStopBeforeTap() = runTest {
        wechat()
        phone.items += node("搜索", 95.0)
        assertEquals(QuickFlow.Result.AMBIGUOUS, engine.run(QuickTask.SEARCH) { true })
        policy = OwnerPolicy(paused = true)
        assertEquals(QuickFlow.Result.BLOCKED, engine.run(QuickTask.SEARCH) { error("opened") })
        policy = OwnerPolicy(blockedPackages = setOf(QuickTask.WIFI.pkg))
        assertEquals(QuickFlow.Result.BLOCKED, engine.run(QuickTask.WIFI) { error("opened") })
        assertTrue(phone.taps.isEmpty())
    }

    @Test fun switchedAppStopsPlan() = runTest {
        wechat()
        phone.onTap = { _, _ -> phone.pkg = "other" }
        assertEquals(QuickFlow.Result.CHANGED, engine.run(QuickTask.SEARCH) { true })
        assertEquals(1, phone.taps.size)
    }

    @Test fun settingsRequiresExpectedPage() = runTest {
        phone.pkg = QuickTask.BLUETOOTH.pkg
        phone.items += node("蓝牙", 55.0)
        assertEquals(QuickFlow.Result.OK, engine.run(QuickTask.BLUETOOTH) { true })
        assertEquals(QuickFlow.Result.UNVERIFIED, engine.run(QuickTask.STORAGE) { true })
    }

    @Test fun resourceSelectorNeverFallsBackToCoordinates() = runTest {
        val dispatcher = PhoneDispatcher(phone, clock)
        val id = "com.example.app:id/title"
        val params = buildJsonObject { put("resource_id", id); put("x", 10); put("y", 20) }
        phone.items += node("A").copy(resourceId = id)
        phone.items += node("B").copy(resourceId = id)
        dispatcher.handle("phone.tap", params)
        assertTrue(phone.taps.isEmpty())
        dispatcher.handle("phone.tap", JsonObject(params + ("label" to JsonPrimitive("B"))))
        assertEquals(1, phone.taps.size)
        assertFalse("resource_id" in ScreenItems.entry(phone.items.first().copy(password = true)))
    }

    @Test fun timingSeparatesUploadFromOtherWork() = runTest {
        val dispatcher = PhoneDispatcher(phone, clock, upload = { clock.sleep(120); "file" }, trace = trace)
        dispatcher.handle("phone.screen", JsonObject(emptyMap()))
        assertEquals(120L, trace.entries.value.single().uploadMs)
    }
}
