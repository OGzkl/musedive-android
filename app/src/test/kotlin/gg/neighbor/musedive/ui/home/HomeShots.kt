package gg.neighbor.musedive.ui.home

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import gg.neighbor.musedive.AppStatus.Link
import gg.neighbor.musedive.core.cue.TalkPhase
import gg.neighbor.musedive.ui.HomePanel
import gg.neighbor.musedive.ui.Shots
import gg.neighbor.musedive.ui.shoot
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Shots.PHONE)
class HomeShots {
    @get:Rule val compose = createComposeRule()
    private val ready = HomeInputs(true, 0, Link.Ready, TalkPhase.IDLE, false, true, false)

    @Test fun historyOpensAtLatestAndClearNeedsConfirmation() {
        var cleared = false
        val items = List(60) { gg.neighbor.musedive.ChatLine("line$it", 0, it % 2 == 0, "Message $it") }
        compose.setContent {
            gg.neighbor.musedive.ui.theme.MuseDiveTheme {
                HomePanel(HomeModel.of(ready), null, {}, {}, {}, history = items, clearHistory = { cleared = true })
            }
        }
        compose.onNodeWithText("Message 59").assertIsDisplayed()
        compose.onNodeWithTag("home-avatar").assertIsDisplayed()
        compose.onNodeWithText("Clear").performClick()
        compose.onNodeWithText("Clear local chat?").assertIsDisplayed()
        assertEquals(false, cleared)
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(false, cleared)
    }

    @Test fun avatarOnlyAcceptsCompletedCircularTaps() {
        var taps = 0
        compose.shoot("avatarTap") {
            HomePanel(HomeModel.of(ready), null, {}, {}, { taps++ })
        }
        val avatar = compose.onNodeWithTag("home-avatar")
        avatar.performTouchInput { click(androidx.compose.ui.geometry.Offset(3f, 3f)) }
        avatar.performTouchInput { down(center); cancel() }
        compose.runOnIdle { assertEquals(0, taps) }
        avatar.performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(1, taps) }
    }

    @Test fun welcomeAndOutcome() {
        compose.shoot("welcome") {
            HomePanel(HomeModel.of(ready), null, {}, {}, {}, name = "Mori", motion = java.io.File("waking-test.mp4"))
        }
        compose.onNodeWithText("Hi, I’m Mori", substring = true).assertExists()
    }

    @Test fun taskResultDoesNotReplaceReply() {
        compose.shoot("outcome") {
            HomePanel(HomeModel.of(ready), null, {}, {}, {}, name = "Mori", reply = "Report", outcome = "Task ended")
        }
        compose.onNodeWithText("Report").assertExists()
        compose.onNodeWithText("Task ended").assertExists()
    }

    @Test @Config(qualifiers = "zh-rCN-w360dp-h720dp-mdpi")
    fun avatarMovesOnlyWhenUserMessageAppears() {
        val message = androidx.compose.runtime.mutableStateOf("")
        val clip = androidx.compose.runtime.mutableStateOf<java.io.File?>(java.io.File("waking-test.mp4"))
        compose.setContent {
            gg.neighbor.musedive.ui.theme.MuseDiveTheme {
                HomePanel(HomeModel.of(ready), null, {}, {}, {}, name = "小白", motion = clip.value, transcript = message.value)
            }
        }
        val welcome = "你好，我是小白。\n今天想让我帮你做什么？"
        compose.onNodeWithText(welcome).assertExists()
        fun avatar() = compose.onNodeWithTag("home-avatar").fetchSemanticsNode().boundsInRoot
        val initial = avatar()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { clip.value = null }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(320)
        compose.onNodeWithText(welcome).assertExists()
        compose.mainClock.advanceTimeBy(450)
        val prompt = compose.onNodeWithText("可以开始对话了")
        prompt.assertExists()
        compose.mainClock.advanceTimeBy(1050)
        assertEquals(initial, avatar())
        compose.runOnIdle { message.value = "打开设置" }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(360)
        compose.onNodeWithText("打开设置").assertExists()
        val middle = avatar()
        compose.mainClock.advanceTimeBy(650)
        val end = avatar()
        prompt.assertDoesNotExist()
        compose.mainClock.autoAdvance = true
        org.junit.Assert.assertTrue(initial.top > middle.top && middle.top > end.top)
        org.junit.Assert.assertTrue(initial.width > middle.width && middle.width > end.width)
        val contentWidth = compose.onRoot().fetchSemanticsNode().boundsInRoot.width * .90f
        assertEquals(contentWidth * .52f, initial.width, 1f)
        assertEquals(contentWidth * .35f, end.width, 1f)
    }

    @Test @Config(qualifiers = "zh-rCN-w360dp-h720dp-mdpi")
    fun welcomeEntersGraduallyEvenWithoutVideoFrames() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            gg.neighbor.musedive.ui.theme.MuseDiveTheme {
                HomePanel(HomeModel.of(ready), null, {}, {}, {}, name = "小白",
                    motion = java.io.File("waking-unavailable.mp4"))
            }
        }
        fun top() = compose.onNodeWithText("你好，我是小白。", substring = true)
            .fetchSemanticsNode().boundsInRoot.top
        compose.mainClock.advanceTimeBy(100)
        val start = top()
        compose.mainClock.advanceTimeBy(1050)
        val middle = top()
        compose.mainClock.advanceTimeBy(750)
        val end = top()
        compose.mainClock.autoAdvance = true
        org.junit.Assert.assertTrue("entry: $start $middle $end", start > middle && middle > end)
    }

    @Test fun readyPromptWaitsButComposerWorks() {
        val pending = androidx.compose.runtime.mutableStateOf(true)
        var sent = false
        compose.setContent {
            gg.neighbor.musedive.ui.theme.MuseDiveTheme {
                HomePanel(HomeModel.of(ready), null, {}, {}, {}, pendingWelcome = pending.value,
                    composer = { gg.neighbor.musedive.ui.MessageBar("Test", true, {}, { sent = true }, null) })
            }
        }
        compose.onNodeWithText("Ready to talk").assertDoesNotExist()
        compose.onNodeWithText("Send").performClick()
        assertEquals(true, sent)
        compose.runOnIdle { pending.value = false }
        compose.onNodeWithText("Ready to talk").assertExists()
    }

    @Test fun ready() {
        var taps = 0
        compose.shoot("home") { HomePanel(HomeModel.of(ready), null, {}, {}, { taps++ }) }
        compose.onNodeWithText("Talk").performClick()
        assertEquals(1, taps)
        compose.onNodeWithText("Put the avatar away").assertDoesNotExist()
        compose.onNodeWithText("Stop").assertDoesNotExist()
    }

    @Test @Config(qualifiers = "+ja-night")
    fun listening() = compose.shoot("listening_ja") {
        HomePanel(HomeModel.of(ready.copy(talk = TalkPhase.LISTENING)), null, {}, {}, {})
    }

    @Test @Config(qualifiers = "w320dp-h480dp-mdpi")
    fun compact() {
        var stopped = false
        compose.shoot("working_small") {
            HomePanel(HomeModel.of(ready.copy(working = true)), null, {}, {}, { stopped = true })
        }
        compose.onNodeWithText("Stop").assertDoesNotExist()
        compose.onNodeWithText("Tap the chat avatar", substring = true).assertExists()
        compose.onNodeWithContentDescription("Stop").performClick()
        assertEquals(true, stopped)
    }
}
