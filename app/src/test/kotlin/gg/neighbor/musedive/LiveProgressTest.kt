package gg.neighbor.musedive

import android.app.Notification
import gg.neighbor.musedive.cue.Notifications
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class LiveProgressTest {
    @Test @Config(sdk = [36], qualifiers = "zh-rCN")
    fun promotedProgressUsesOnlyStepAndAction() {
        val n = Notifications.working(RuntimeEnvironment.getApplication(), "phone.tap", 3, 6)
        assertEquals("3/6", n.shortCriticalText)
        assertTrue(n.extras.getBoolean("android.requestPromotedOngoing"))
        assertTrue(n.hasPromotableCharacteristics())
        assertTrue(n.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("正在点击"))
        assertEquals(1, n.actions.size)
    }

    @Test @Config(sdk = [35])
    fun legacyProgressKeepsStop() {
        val n = Notifications.working(RuntimeEnvironment.getApplication(), "phone.type", 2, 5)
        assertEquals(5, n.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
        assertEquals(1, n.extras.getInt(Notification.EXTRA_PROGRESS))
        assertEquals(1, n.actions.size)
    }
}
