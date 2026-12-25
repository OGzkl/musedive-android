// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.command

/** Local matching only. Never put matched strings or account details into a diagnostic. */
object ScreenSafety {
    private val privateApps = setOf(
        "com.tencent.mm", "com.eg.android.AlipayGphone", "com.unionpay", "jp.ne.paypay.android.app",
        "com.icbc", "com.chinamworld.main", "com.bankcomm.Bankcomm", "cmb.pb", "com.chinamworld.bocmbci",
        "com.android.bankabc", "com.azure.authenticator", "com.google.android.apps.authenticator2",
        "com.x8bit.bitwarden", "com.onepassword.android", "com.agilebits.onepassword",
        "com.lastpass.lpandroid", "com.kunzisoft.keepass.free", "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
    )
    private val highRisk = Regex(
        """确认支付|立即支付|付款码|收银台|确认转账|转账金额|支付密码|输入密码|指纹验证|人脸验证|身份验证|允许此应用|認証コード|支払いを確定|パスワードを入力|\b(otp|pay now|confirm payment|confirm transfer|enter (your )?(password|pin)|verify your identity|use fingerprint)\b""",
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
