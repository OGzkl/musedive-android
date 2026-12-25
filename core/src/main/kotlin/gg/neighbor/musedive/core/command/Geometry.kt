// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

import java.util.Locale

data class Point(val x: Double, val y: Double)

/** The iPhone's swipe strokes, in dp. */
object SwipeGeometry {
    /** Inset from the screen edge for every touch (the iPhone's 2 points). */
    const val EDGE = 2.0

    /** `down` scrolls the list down: the finger moves up. Null for an unknown direction. */
    fun direction(name: String, width: Double, height: Double): Pair<Point, Point>? =
        when (name.trim().lowercase(Locale.ROOT)) {
            "down" -> Point(width * 0.5, height * 0.68) to Point(width * 0.5, height * 0.32)
            "up" -> Point(width * 0.5, height * 0.32) to Point(width * 0.5, height * 0.68)
            "left" -> Point(width * 0.8, height * 0.5) to Point(width * 0.2, height * 0.5)
            "right" -> Point(width * 0.2, height * 0.5) to Point(width * 0.8, height * 0.5)
            else -> null
        }

    fun clamp(p: Point, width: Double, height: Double) =
        Point(p.x.coerceIn(EDGE, maxOf(EDGE, width - EDGE)), p.y.coerceIn(EDGE, maxOf(EDGE, height - EDGE)))

    /**
     * Stroke time for the iPhone's `speed` (1–40, default 12): 3600 / speed ms, 90–1500 ms. 12 gives 300 ms, a
     * brisk scroll that still stops where a list ends; below 90 ms Android may read a fling as a tap.
     */
    fun durationMs(speed: Int?): Long = (3600.0 / (speed ?: 12).coerceIn(1, 40)).toLong().coerceIn(90, 1500)
}

/** Picking an app from the launcher's list by what Muse calls it. */
object AppMatcher {
    sealed class Result {
        data class Found(val app: LauncherApp) : Result()
        data class NotFound(val closest: List<String>) : Result()
    }

    /** Exact label (folded), then package name, then the one label that contains the name. */
    fun match(apps: List<LauncherApp>, name: String): Result {
        val wanted = ScreenText.fold(name)
        if (wanted.isEmpty()) return Result.NotFound(emptyList())
        val sorted = apps.sortedWith(compareBy({ it.label }, { it.packageName }))
        sorted.firstOrNull { ScreenText.fold(it.label) == wanted }?.let { return Result.Found(it) }
        sorted.firstOrNull { it.packageName.equals(name.trim(), ignoreCase = true) }?.let { return Result.Found(it) }
        aliases[wanted]?.let { pkg ->
            return sorted.firstOrNull { it.packageName == pkg }?.let { Result.Found(it) }
                ?: Result.NotFound(emptyList())
        }
        val containing = sorted.filter { ScreenText.fold(it.label).contains(wanted) }
        if (containing.size == 1) return Result.Found(containing.single())
        if (containing.size > 1) return Result.NotFound(containing.map { it.label }.distinct().take(MAX_SUGGESTIONS))
        return Result.NotFound(closest(sorted, wanted))
    }

    const val MAX_SUGGESTIONS = 5

    private val aliases = mapOf(
        "微信" to "com.tencent.mm", "wx" to "com.tencent.mm", "wechat" to "com.tencent.mm",
        "weixin" to "com.tencent.mm", "qq" to "com.tencent.mobileqq", "扣扣" to "com.tencent.mobileqq",
        "b站" to "tv.danmaku.bili", "哔哩哔哩" to "tv.danmaku.bili", "bilibili" to "tv.danmaku.bili",
        "高德" to "com.autonavi.minimap", "高德地图" to "com.autonavi.minimap",
        "抖音" to "com.ss.android.ugc.aweme", "小红书" to "com.xingin.xhs",
        "淘宝" to "com.taobao.taobao", "京东" to "com.jingdong.app.mall",
        "系统设置" to "com.android.settings", "设置" to "com.android.settings",
        "谷歌浏览器" to "com.android.chrome", "chrome" to "com.android.chrome",
        "企业微信" to "com.tencent.wework", "钉钉" to "com.alibaba.android.rimet",
        "百度地图" to "com.baidu.BaiduMap", "腾讯地图" to "com.tencent.map",
        "美团" to "com.sankuai.meituan", "网易云音乐" to "com.netease.cloudmusic",
        "微博" to "com.sina.weibo", "知乎" to "com.zhihu.android",
        "拼多多" to "com.xunmeng.pinduoduo", "支付宝" to "com.eg.android.AlipayGphone",
    )

    private fun closest(apps: List<LauncherApp>, wanted: String): List<String> =
        apps.map { it.label }.distinct()
            .map { it to distance(ScreenText.fold(it), wanted) }
            .filter { it.second <= maxOf(2, wanted.length / 2) }
            .sortedWith(compareBy({ it.second }, { it.first }))
            .take(MAX_SUGGESTIONS).map { it.first }

    private fun distance(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            prev = cur
        }
        return prev[b.length]
    }
}
