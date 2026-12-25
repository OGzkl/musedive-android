// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.command

/**
 * Page-level safety gate for remote Muse sessions.
 * Password managers, 2FA authenticators, system permission dialogs and PayPay always require human takeover;
 * WeChat, Alipay and banking apps are protected at the page level (payment/transfer/password/biometric cues)
 * and may additionally be blocked whole-app by the owner via [OwnerPolicy.blockedPackages].
 * Local matching only — never put matched strings or account details into diagnostics.
 */
object ScreenSafety {
    private val privateApps = setOf(
        "jp.ne.paypay.android.app",
        "com.azure.authenticator", "com.google.android.apps.authenticator2",
        "com.x8bit.bitwarden", "com.onepassword.android", "com.agilebits.onepassword",
        "com.lastpass.lpandroid", "com.kunzisoft.keepass.free",
        "com.android.permissioncontroller", "com.google.android.permissioncontroller",
    )
    private val highRisk = Regex(
        """确认支付|立即支付|立即付款|付款码|收银台|确认转账|转账金额|转账给|向商家付款|免密支付|支付密码|输入支付密码|输入密码|指纹验证|指纹支付|人脸验证|刷脸支付|身份验证|允许此应用|認証コード|支払いを確定|パスワードを入力|\b(otp|pay now|confirm payment|confirm transfer|enter (your )?(password|pin)|verify your identity|use fingerprint)\b""",
        RegexOption.IGNORE_CASE,
    )

    fun privateWindow(packages: Collection<String>, active: String?) =
        active in privateApps || packages.any { it in privateApps }

    fun risky(items: List<ScreenItem>) = ScreenItems.protected(items) || items.any {
        highRisk.containsMatchIn(it.text) || highRisk.containsMatchIn(it.description.orEmpty()) ||
            highRisk.containsMatchIn(it.placeholder.orEmpty())
    }
}

internal class HumanRequired : Exception()