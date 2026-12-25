package gg.neighbor.musedive.a11y

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.view.accessibility.AccessibilityEvent
import gg.neighbor.musedive.R
import gg.neighbor.musedive.cue.Notifications
import gg.neighbor.musedive.ui.SettingsLinks

internal object PaymentStop {
    const val ID = 4
    /** Apps that refuse to launch while any accessibility service is active. */
    private val strictDisablePackages = setOf("jp.ne.paypay.android.app")

    private val wechatPayActivityHints = listOf(
        ".wallet_core.", ".wxpay.", ".WalletPayUI", ".WalletCheckPwdUI", ".WalletLqtSaveFetchUI",
    )
    private val alipayCashierHints = listOf(
        "PayPwd", "Cashier", "MspApp", "FlyBirdWindow", "MiniPay", "PaymentActivity",
    )

    fun matches(type: Int, name: CharSequence?, activity: CharSequence? = null): Boolean {
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || name == null) return false
        val pkg = name.toString()
        if (pkg in strictDisablePackages) return true
        val cls = activity?.toString().orEmpty()
        if (cls.isEmpty()) return false
        return when (pkg) {
            "com.tencent.mm" -> wechatPayActivityHints.any { cls.contains(it, ignoreCase = true) }
            "com.eg.android.AlipayGphone" -> alipayCashierHints.any { cls.contains(it, ignoreCase = true) }
            else -> false
        }
    }

    fun remind(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return
        val settings = PendingIntent.getActivity(context, ID, SettingsLinks.accessibility(), PendingIntent.FLAG_IMMUTABLE)
        val body = context.getString(R.string.payment_stop_body)
        manager.notify(ID, Notification.Builder(context, Notifications.CHANNEL_RESULT)
            .setSmallIcon(R.drawable.ic_talk)
            .setContentTitle(context.getString(R.string.payment_stop_title))
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setContentIntent(settings)
            .setOnlyAlertOnce(true)
            .build())
    }

    fun dismiss(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(ID)
}
