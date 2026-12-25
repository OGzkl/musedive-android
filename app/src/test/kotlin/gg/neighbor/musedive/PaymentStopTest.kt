package gg.neighbor.musedive

import android.app.NotificationManager
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import gg.neighbor.musedive.a11y.PaymentStop
import gg.neighbor.musedive.cue.Notifications
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class PaymentStopTest {
    private val payPay = "jp.ne.paypay.android.app"
    private val window = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED

    @Test fun onlyPayPayAndCashierWindowsTriggerStop() {
        assertTrue(PaymentStop.matches(window, StringBuilder(payPay)))
        assertTrue(PaymentStop.matches(window, "com.tencent.mm", "com.tencent.mm.plugin.wallet.pay.ui.WalletPayUI"))
        assertTrue(PaymentStop.matches(window, "com.eg.android.AlipayGphone", "com.alipay.android.msp.ui.views.MspAppCashierActivity"))
        // Regular WeChat / Alipay home screens must NOT disable accessibility.
        assertFalse(PaymentStop.matches(window, "com.tencent.mm", "com.tencent.mm.ui.LauncherUI"))
        assertFalse(PaymentStop.matches(window, "com.eg.android.AlipayGphone", "com.eg.android.AlipayGphone.AlipayLogin"))
        assertFalse(PaymentStop.matches(window, null))
        assertFalse(PaymentStop.matches(window, "$payPay.other"))
        assertFalse(PaymentStop.matches(window, "com.android.settings"))
        assertFalse(PaymentStop.matches(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, payPay))
    }

    @Test fun reminderOpensAccessibilitySettingsAndClearsOnReconnect() {
        val app = RuntimeEnvironment.getApplication()
        Notifications.createChannels(app)
        val manager = shadowOf(app.getSystemService(NotificationManager::class.java))
        PaymentStop.remind(app)
        val reminder = manager.getNotification(PaymentStop.ID)
        assertEquals(Settings.ACTION_ACCESSIBILITY_SETTINGS, shadowOf(reminder.contentIntent).savedIntent.action)
        PaymentStop.dismiss(app)
        assertNull(manager.getNotification(PaymentStop.ID))
    }
}
