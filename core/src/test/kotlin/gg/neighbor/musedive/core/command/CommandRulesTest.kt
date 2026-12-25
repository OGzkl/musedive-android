// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest

class CommandRulesTest {
    @Test
    fun keysMapAsTheDesignSays() {
        assertEquals(KeyAction.Enter, KeyMap.resolve("Return"))
        assertEquals(KeyAction.Edit(EditOp.PASTE), KeyMap.resolve("Ctrl + V"))
        assertEquals(KeyAction.Edit(EditOp.SELECT_ALL), KeyMap.resolve("command+a"))
        assertEquals(KeyAction.Global(GlobalAction.BACK), KeyMap.resolve("esc"))
        assertEquals(KeyAction.Global(GlobalAction.HOME), KeyMap.resolve("cmd+h"))
        assertEquals(KeyAction.Global(GlobalAction.RECENTS), KeyMap.resolve("app_switcher"))
        assertNull(KeyMap.resolve("cmd+space"))
        assertTrue(KeyMap.unsupportedMessage("cmd+space").startsWith("unsupported key on Android: cmd+space"))
    }

    @Test
    fun swipesKeepTheIphoneGeometry() {
        val (from, to) = SwipeGeometry.direction("down", 400.0, 1000.0)!!
        assertEquals(Point(200.0, 680.0), from)
        assertEquals(Point(200.0, 320.0), to)
        assertNull(SwipeGeometry.direction("sideways", 400.0, 1000.0))
        assertEquals(300, SwipeGeometry.durationMs(null))
        assertEquals(1500, SwipeGeometry.durationMs(1))
        assertEquals(90, SwipeGeometry.durationMs(40))
        assertEquals(Point(2.0, 998.0), SwipeGeometry.clamp(Point(-5.0, 2000.0), 400.0, 1000.0))
    }

    @Test
    fun appsMatchByLabelThenPackageThenUniquePart() {
        val apps = listOf(LauncherApp("設定", "com.android.settings"), LauncherApp("Google Maps", "com.google.maps"),
            LauncherApp("Google Photos", "com.google.photos"), LauncherApp("Clock", "com.android.deskclock"))
        assertEquals("com.android.settings", (AppMatcher.match(apps, "設定") as AppMatcher.Result.Found).app.packageName)
        assertEquals("com.android.settings", (AppMatcher.match(apps, "com.android.settings") as AppMatcher.Result.Found).app.packageName)
        assertEquals("com.google.maps", (AppMatcher.match(apps, "maps") as AppMatcher.Result.Found).app.packageName)
        assertEquals(listOf("Google Maps", "Google Photos"), (AppMatcher.match(apps, "google") as AppMatcher.Result.NotFound).closest)
        assertEquals(listOf("Clock"), (AppMatcher.match(apps, "Clok") as AppMatcher.Result.NotFound).closest)
    }

    @Test
    fun typingMethodsAndIphoneNames() {
        assertEquals(listOf(TypeMethod.SET_TEXT, TypeMethod.IME, TypeMethod.PASTE), TypeMethod.chain(null, imeAccess = true))
        assertEquals(listOf(TypeMethod.SET_TEXT, TypeMethod.PASTE), TypeMethod.chain("auto", imeAccess = false))
        assertEquals(listOf(TypeMethod.PASTE), TypeMethod.chain("clipboard_hop", true))
        assertEquals(listOf(TypeMethod.SET_TEXT), TypeMethod.chain("keyboard_ext", true))
        assertEquals(listOf(TypeMethod.SET_TEXT), TypeMethod.chain("hid", imeAccess = false))
        assertNull(TypeMethod.chain("morse", true))
    }

    @Test
    fun insertReplacesTheSelectionOrGoesAtTheCaret() {
        val field = TextField("hello world", 6, 11)
        assertEquals(TextInsert.Edit("hello こんにちは", 11), TextInsert.apply(field, "こんにちは", clear = false))
        assertEquals(TextInsert.Edit("hello world!", 12), TextInsert.apply(TextField("hello world", -1, -1), "!", false))
        assertEquals(TextInsert.Edit("new", 3), TextInsert.apply(field, "new", clear = true))
        assertEquals(TextInsert.Edit("a", 1), TextInsert.backspace(TextField("a😀", 3, 3)))
        assertNull(TextInsert.backspace(TextField("", 0, 0)))
    }

    @Test
    fun gateKeepsArrivalOrderAndDropsWaitersWhenMuseLeaves() = runTest {
        val gate = CommandGate()
        val order = mutableListOf<Int>()
        val first = gate.reserve(10_000)
        assertTrue(gate.enter(first))
        val second = gate.reserve(10_000)
        val third = gate.reserve(10_000)
        val a = async { gate.enter(third).also { if (it) { order += 3; gate.leave() } } }
        val b = async { gate.enter(second).also { if (it) { order += 2; gate.leave() } } }
        delay(100)
        gate.leave()
        assertTrue(b.await())
        assertTrue(a.await())
        assertEquals(listOf(2, 3), order)

        val busy = gate.reserve(10_000)
        assertTrue(gate.enter(busy))
        val waiting = gate.reserve(10_000)
        val dropped = async { gate.enter(waiting) }
        launch { delay(50); gate.expireAll() }
        assertFalse(dropped.await())
        gate.leave()
    }

    @Test
    fun gateGivesUpAfterTheLimit() = runTest {
        val gate = CommandGate()
        assertTrue(gate.enter(gate.reserve(1_000)))
        assertFalse(gate.enter(gate.reserve(500)))
        gate.leave()
        assertTrue(gate.enter(gate.reserve(500)))
    }

    @Test
    fun queueLimitsLeaveTimeForTheRun() {
        assertEquals(20_000, CommandLimits.queueLimitMs(null, "phone.tap"))
        assertEquals(20_000, CommandLimits.queueLimitMs(45.0, "phone.tap"))
        assertEquals(9_000, CommandLimits.queueLimitMs(15.0, "phone.key"))
        assertEquals(1_000, CommandLimits.queueLimitMs(5.0, "phone.key"))
    }

    @Test
    fun settleWaitsForQuietButNotForever() {
        assertIs<Settle.Decision>(Settle.decision(0, 0, 100))
        assertEquals(Settle.Decision.WAITING, Settle.decision(0, 0, 500))
        assertEquals(Settle.Decision.SETTLED, Settle.decision(0, 0, 600))
        assertEquals(Settle.Decision.WAITING, Settle.decision(0, 400, 600))
        assertEquals(Settle.Decision.SETTLED, Settle.decision(0, 400, 650))
        assertEquals(Settle.Decision.CAPPED, Settle.decision(0, 2_400, 2_500))
    }
}
