package gg.neighbor.musedive.core.command

/** Only inert navigation. No intent extras, redirects, addresses, searches or payment links. */
enum class DirectRoute(val pkg: String, val uri: String) {
    ZHIHU("com.zhihu.android", "https://www.zhihu.com/hot"),
    BILI("tv.danmaku.bili", "https://www.bilibili.com/v/popular/all"),
    BILI_INTL("com.bilibili.app.in", "https://www.bilibili.com/v/popular/all"),
    YOUTUBE("com.google.android.youtube", "https://www.youtube.com/feed/subscriptions"),
    PLAY("com.android.vending", "https://play.google.com/store/apps"),
    GMAIL("com.google.android.gm", "mailto:"),
    BAIDU("com.baidu.BaiduMap", "geo:"),
    MAPS("com.google.android.apps.maps", "geo:");

    fun accepts(value: String): Boolean {
        if (uri != "geo:") return value == uri
        val match = coordinates.matchEntire(value) ?: return false
        return match.groupValues[1].toDouble() in -90.0..90.0 &&
            match.groupValues[2].toDouble() in -180.0..180.0
    }

    companion object {
        private val coordinates = Regex("""geo:(-?\d{1,2}(?:\.\d{1,7})?),(-?\d{1,3}(?:\.\d{1,7})?)""")
        fun find(pkg: String?, value: String) = entries.firstOrNull { it.pkg == pkg && it.accepts(value) }
    }
}

/** Session-local path preference. Remember only the allowlist key, never coordinates or screen contents. */
internal class RouteMemory {
    private val paths = mutableMapOf<DirectRoute, Pair<Boolean, Long>>()
    fun recent(route: DirectRoute, now: Long) = paths[route]?.takeIf { now < it.second }?.first
    fun remember(route: DirectRoute, direct: Boolean, now: Long) {
        paths[route] = direct to (now + if (direct) 300_000L else 60_000L)
    }
}
