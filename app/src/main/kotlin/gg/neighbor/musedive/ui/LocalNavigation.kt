package gg.neighbor.musedive.ui

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.*
import gg.neighbor.musedive.R
import gg.neighbor.musedive.a11y.*
import gg.neighbor.musedive.core.command.*
import gg.neighbor.musedive.museDive
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.update

private suspend fun handoff(task: QuickTask, dismissed: (QuickFlow.Result) -> Unit): Boolean = withContext(Dispatchers.Main.immediate) {
    val service = PilotAccessibilityService.current ?: return@withContext false
    val wm = service.getSystemService(WindowManager::class.java)
    val epoch = service.museDive.actionGate.generation
    val answer = CompletableDeferred<Boolean>()
    val panel = LinearLayout(service).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(0xff18324b.toInt())
        setPadding(20, 12, 20, 12)
        addView(TextView(service).apply {
            setTextColor(android.graphics.Color.WHITE)
            text = "MuseHand 已暂停 · 请手动进入微信" +
                (if (task == QuickTask.SEARCH) "搜索页" else "通讯录") + "\n60 秒内继续，重新核对页面"
        })
        addView(LinearLayout(service).apply {
            for ((label, value) in listOf("继续" to true, "取消" to false)) {
                addView(Button(service).apply {
                    text = label
                    setOnClickListener {
                        if (answer.complete(value) && !value) dismissed(QuickFlow.Result.CANCELLED)
                    }
                })
            }
        })
    }
    val params = WindowManager.LayoutParams(-2, -2, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT).apply { gravity = Gravity.CENTER }
    wm.addView(panel, params)
    try {
        withTimeoutOrNull(60_000) {
            while (!answer.isCompleted) {
                val app = service.museDive
                if (epoch != app.actionGate.generation || PilotAccessibilityService.current !== service || !app.prefs.agreed.value ||
                    app.prefs.policy.value.paused || task.pkg in app.prefs.policy.value.blockedPackages ||
                    AccessibilityPhone(service).activePackage() != task.pkg) return@withTimeoutOrNull false
                delay(200)
            }
            answer.await()
        } ?: false.also { dismissed(QuickFlow.Result.TIMEOUT) }
    } finally {
        runCatching { wm.removeViewImmediate(panel) }
    }
}

internal fun quickPrefs(context: Context) = context.getSharedPreferences("verified_routes", Context.MODE_PRIVATE)

internal suspend fun navigateLocal(context: Context, route: LocalRoute, source: String = "快捷",
    recognitionMs: Long = 0, reused: Boolean = false): QuickFlow.Result {
    val app = context.museDive
    if (!app.status.appInFront.value || app.status.working.value) return QuickFlow.Result.BUSY
    val prefs = quickPrefs(context)
    val selectorKey = "selector_" + route.task.name
    val revision = if (route.task.target == null) null else runCatching {
        val stamp = context.packageManager.getPackageInfo(route.task.pkg, 0).lastUpdateTime
        "v3/$stamp/${context.resources.configuration.locales.toLanguageTags()}/"
    }.getOrNull()
    val known = revision?.let { key -> prefs.getString(selectorKey, null)?.takeIf { it.startsWith(key) }?.removePrefix(key) }
    val pendingKey = "pending_" + route.task.name
    if (revision != null && prefs.getString(pendingKey, null)?.startsWith(revision) == false)
        prefs.edit().remove(pendingKey).apply()
    val phone = gg.neighbor.musedive.a11y.shizuku.ShizukuPhone(context, AccessibilityPhone(context))
    val engine = QuickFlow(phone, AndroidClock, app.actionGate, app.status.trace) {
        val policy = app.prefs.policy.value
        policy.copy(paused = policy.paused || !app.prefs.agreed.value)
    }
    var handoffReason: QuickFlow.Result? = null
    app.status.localTasks.update { it + 1 }
    val result = try {
        withContext(Dispatchers.Default) {
            engine.run(route.task, route.appName, { handoff(route.task) { handoffReason = it } }, source, reused, recognitionMs, known,
                dismissal = { handoffReason },
                rememberSelector = { id ->
                    if (revision != null && known != id)
                        prefs.edit().putString("pending_" + route.task.name, revision + id).apply()
                }) { target ->
                withContext(Dispatchers.Main.immediate) launchIntent@{
                    val intent = when (target) {
                        QuickTask.WIFI -> Intent(Settings.ACTION_WIFI_SETTINGS)
                        QuickTask.BLUETOOTH -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                        QuickTask.DISPLAY -> Intent(Settings.ACTION_DISPLAY_SETTINGS)
                        QuickTask.STORAGE -> Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)
                        QuickTask.SOUND -> Intent(Settings.ACTION_SOUND_SETTINGS)
                        QuickTask.LOCATION -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                        QuickTask.DATE -> Intent(Settings.ACTION_DATE_SETTINGS)
                        QuickTask.APPS -> Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS)
                        QuickTask.ACCESS -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                        QuickTask.BATTERY -> Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)
                        else -> context.packageManager.getLaunchIntentForPackage(target.pkg)
                    } ?: return@launchIntent false
                    intent.setPackage(target.pkg)
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (intent.resolveActivity(context.packageManager)?.packageName != target.pkg ||
                        !app.status.appInFront.value || !app.prefs.agreed.value || app.prefs.policy.value.paused ||
                        target.pkg in app.prefs.policy.value.blockedPackages) return@launchIntent false
                    context.startActivity(intent)
                    true
                }
            }
        }
    } finally {
        app.status.localTasks.update { it - 1 }
    }
    if (result == QuickFlow.Result.OK && route.task != QuickTask.APP) {
        val recent = prefs.getString("recent", "").orEmpty().split(",").filter(String::isNotBlank)
        prefs.edit().putString("recent", (listOf(route.task.name) + recent).distinct().take(3).joinToString(",")).apply()
    } else if (result != QuickFlow.Result.OK) {
        if (known != null && result in setOf(QuickFlow.Result.NO_EFFECT, QuickFlow.Result.TARGET_MISSING,
                QuickFlow.Result.UNVERIFIED, QuickFlow.Result.AMBIGUOUS)) prefs.edit().remove(selectorKey).remove(pendingKey).apply()
        val reason = when (result) {
            QuickFlow.Result.BLOCKED -> context.getString(R.string.fast_blocked)
            QuickFlow.Result.UNAVAILABLE -> context.getString(R.string.fast_missing)
            QuickFlow.Result.BUSY -> context.getString(R.string.text_busy)
            QuickFlow.Result.CHANGED -> "已切换应用，任务停止"
            QuickFlow.Result.AMBIGUOUS -> "找到多个匹配项，未执行"
            QuickFlow.Result.NOT_REACHED -> "目标应用未到达前台"
            QuickFlow.Result.NO_EFFECT -> "未确认点击结果，未重复点击"
            QuickFlow.Result.TARGET_MISSING -> "未找到目标，请手动进入目标页面"
            QuickFlow.Result.CANCELLED -> "已取消"
            QuickFlow.Result.TIMEOUT -> "接管已超时，任务已停止"
            else -> context.getString(R.string.fast_failed)
        }
        withContext(Dispatchers.Main.immediate) { Toast.makeText(context, reason, Toast.LENGTH_LONG).show() }
    }
    return result
}
