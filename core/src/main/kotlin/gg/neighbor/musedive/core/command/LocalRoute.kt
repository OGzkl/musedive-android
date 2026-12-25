package gg.neighbor.musedive.core.command

data class LocalRoute(val task: QuickTask, val appName: String = "") {
    companion object {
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
        fun alias(name: String) = aliases[ScreenText.fold(name)]
        private val prefix = Regex("^(?:请|麻烦你?)?(?:帮我|给我)?(?:先)?(?:打开一下|打开|启动|进入|去|跳转到|帮我找一下|调出|前往)")
        private val veto = Regex("不要|别|取消|不想|不用|无需|停止|别再|不要再|不许|不需要|不必|关闭|关掉|并且|顺便|发送|付款|支付给")
        fun voice(text: String): LocalRoute? {
            val line = ScreenText.fold(text).replace(" ", "")
            if (!prefix.containsMatchIn(line) && line !in setOf("返回桌面","回到桌面","回桌面","返回主屏幕","回到主屏幕")) return null
            return parse(line)
        }
        private val wechat = Regex("(?:微信|wx|wechat|weixin)(?:的|[，,、]?(?:然后|再|接着)?(?:进入|打开|点击|点开)?)?(搜索|通讯录)(?:页面|页|界面)?")
        fun parse(input: String, allowLabel: Boolean = false): LocalRoute? {
            if (input.length > 80 || veto.containsMatchIn(input.replace(" ", ""))) return null
            val line = ScreenText.fold(input).trimEnd('。','！','!','吧','.')
            val value = line.replaceFirst(prefix, "").replace(" ", "")
            val wx = wechat.matchEntire(value)
            if (wx != null) return LocalRoute(if (wx.groupValues[1] == "搜索") QuickTask.SEARCH else QuickTask.CONTACTS)
            val task = when (value) {
                "wifi设置","wi-fi设置","wlan设置","无线网络设置","无线局域网设置","无线网设置","无线网络页面" -> QuickTask.WIFI
                "声音设置","声音与振动","音量设置","铃声设置" -> QuickTask.SOUND
                "定位设置","位置信息设置","位置设置" -> QuickTask.LOCATION
                "日期和时间","日期和时间设置","时间设置","日期设置" -> QuickTask.DATE
                "应用管理","应用列表","应用管理设置" -> QuickTask.APPS
                "无障碍设置","辅助功能设置" -> QuickTask.ACCESS
                "电池设置","电量和性能","省电设置" -> QuickTask.BATTERY
                "蓝牙设置","蓝牙页面","蓝牙设置页面" -> QuickTask.BLUETOOTH
                "显示设置","显示与亮度","亮度设置" -> QuickTask.DISPLAY
                "存储空间","存储设置","存储空间设置" -> QuickTask.STORAGE
                "返回桌面","回到桌面","回桌面","回到主屏幕","返回主屏幕" -> QuickTask.HOME
                else -> null
            }
            if (task != null) return LocalRoute(task)
            val label = line.replaceFirst(prefix,"").trim()
            if (!prefix.containsMatchIn(line) || label.isBlank() || (!allowLabel && alias(label) == null)) return null
            return LocalRoute(QuickTask.APP, label)
        }
    }
}
