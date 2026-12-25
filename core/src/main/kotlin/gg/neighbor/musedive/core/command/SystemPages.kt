// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

/**
 * Safe read-only Android Settings sub-pages reachable directly via system Intent (Tier 0 zero-read bypass).
 * No arbitrary URIs or user-supplied Intents are allowed.
 */
enum class SystemPage(val wire: String, val pkg: String, val aliases: Set<String>) {
    WIFI("wifi", "com.android.settings", setOf("wifi", "wi-fi", "wlan", "wifi设置", "wi-fi设置", "wlan设置", "无线网络设置", "无线局域网设置")),
    BLUETOOTH("bluetooth", "com.android.settings", setOf("bluetooth", "bt", "蓝牙设置", "蓝牙页面")),
    DISPLAY("display", "com.android.settings", setOf("display", "brightness", "显示设置", "显示与亮度", "亮度设置")),
    STORAGE("storage", "com.android.settings", setOf("storage", "存储空间", "存储设置")),
    SOUND("sound", "com.android.settings", setOf("sound", "volume", "声音设置", "声音与振动", "音量设置")),
    LOCATION("location", "com.android.settings", setOf("location", "gps", "定位设置", "位置信息设置", "位置设置")),
    DATE("date", "com.android.settings", setOf("date", "time", "date_time", "日期和时间", "日期和时间设置", "时间设置")),
    APPS("apps", "com.android.settings", setOf("apps", "applications", "应用管理", "应用列表")),
    ACCESSIBILITY("accessibility", "com.android.settings", setOf("accessibility", "a11y", "无障碍设置", "辅助功能设置")),
    BATTERY("battery", "com.android.settings", setOf("battery", "power", "电池设置", "省电设置", "电量和性能")),
    NOTIFICATIONS("notifications", "com.android.settings", setOf("notifications", "notification", "通知设置", "通知管理"));

    companion object {
        /** Parse explicit `page` parameter (accepts canonical names and aliases). */
        fun parse(raw: String?): SystemPage? {
            if (raw.isNullOrBlank()) return null
            val key = ScreenText.fold(raw).replace(" ", "")
            val stripped = key.removePrefix("settings:").removePrefix("com.android.settings/")
            return entries.firstOrNull { it.wire == stripped || stripped in it.aliases }
        }

        /** Parse from `phone.open`'s `name` only when explicitly prefixed (`settings:<page>`) or unambiguous CJK settings phrase. */
        fun fromOpenName(raw: String?): SystemPage? {
            if (raw.isNullOrBlank()) return null
            val key = ScreenText.fold(raw).replace(" ", "")
            if (key.startsWith("settings:") || key.startsWith("com.android.settings/")) return parse(key)
            // Only match multi-char unambiguous CJK sub-page names so generic English app names are never hijacked.
            if (key.any { it.code > 0x7F }) return entries.firstOrNull { key in it.aliases }
            return null
        }
    }
}