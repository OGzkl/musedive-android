package gg.neighbor.musedive.ui

import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import gg.neighbor.musedive.R
import gg.neighbor.musedive.core.command.LocalRoute
import gg.neighbor.musedive.core.command.QuickTask
import gg.neighbor.musedive.talk.OfflineChinese
import gg.neighbor.musedive.talk.VoiceRecorder
import gg.neighbor.musedive.museDive
import android.os.SystemClock
import gg.neighbor.musedive.ui.theme.*
import kotlinx.coroutines.*

@Composable
internal fun QuickMenu(enabled: Boolean) {
    val context = LocalContext.current
    var command by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    var opened by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    val labels = listOf(stringResource(R.string.fast_wifi), stringResource(R.string.fast_bt),
        stringResource(R.string.fast_display), stringResource(R.string.fast_storage),
        stringResource(R.string.fast_search), stringResource(R.string.fast_contacts),
        "声音与振动", "位置信息", "日期和时间", "应用管理", "无障碍", "电池设置", "返回桌面")
    val prefs = remember { quickPrefs(context) }
    val front by context.museDive.status.appInFront.collectAsState()
    var audioJob by remember { mutableStateOf<Job?>(null) }
    var voiceStatus by remember { mutableStateOf("") }
    var ready by remember { mutableStateOf(false) }
    var transcription by remember { mutableStateOf(0L) }
    var recent by remember { mutableStateOf(listOf<QuickTask>()) }
    var pending by remember { mutableStateOf(listOf<QuickTask>()) }
    val available = enabled && audioJob == null && job == null
    LaunchedEffect(opened, enabled, front) {
        if (!opened || !enabled || !front) {
            audioJob?.cancel()
            return@LaunchedEffect
        }
        recent = prefs.getString("recent", "").orEmpty().split(",").mapNotNull { key ->
            QuickTask.entries.firstOrNull { it.name == key && it != QuickTask.APP }
        }
        pending = QuickTask.entries.filter { it.target != null && prefs.getString("pending_" + it.name, null)?.startsWith("v3/") == true }
        ready = false
        voiceStatus = "正在准备离线中文识别…"
        ready = OfflineChinese.prepare(context)
        voiceStatus = if (ready) "离线语音就绪 · 识别后请核对再执行" else "离线模型不可用，可输入文字"
    }
    fun launch(route: LocalRoute, source: String = "快捷", reuse: Boolean = false) {
        if (!available) return
        opened = false
        val cost = if (source == "离线语音") transcription else 0L
        command = ""
        transcription = 0
        job = scope.launch {
            try {
                navigateLocal(context, route, source, cost, reuse)
            } finally {
                job = null
            }
        }
    }
    if (job != null) Key(stringResource(R.string.action_stop), { job?.cancel() })
    else Key(stringResource(R.string.fast_title), { opened = true })
    if (opened) AlertDialog(
        onDismissRequest = { opened = false },
        title = { Text(stringResource(R.string.fast_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Space.m)) {
                Text(stringResource(if (enabled) R.string.fast_intro else R.string.fast_disabled), style = MuseType.note)
                OutlinedTextField(command, { command = it.take(80); transcription = 0 }, singleLine = true,
                    enabled = audioJob == null,
                    label = { Text("本地指令") }, placeholder = { Text("打开微信，进入搜索页面") })
                val route = LocalRoute.parse(command, allowLabel = true)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    Key(if (audioJob == null) "离线语音" else "取消录音", {
                        if (audioJob != null) {
                            audioJob?.cancel()
                            voiceStatus = "已取消"
                        } else audioJob = scope.launch {
                            try {
                                val recorder = VoiceRecorder(context)
                                if (!recorder.permitted()) {
                                    voiceStatus = "请先在系统设置中允许麦克风"
                                    return@launch
                                }
                                command = ""
                                transcription = 0
                                voiceStatus = "请说出指令，停顿后自动结束"
                                val note = withTimeoutOrNull(12000) { recorder.record() }
                                if (note == null || !note.heardSpeech) {
                                    voiceStatus = "没有听清，请重试"
                                    return@launch
                                }
                                voiceStatus = "正在本机转写…"
                                val start = SystemClock.elapsedRealtime()
                                val heard = try { OfflineChinese.decode(context, note.pcm) } finally { note.pcm.fill(0) }
                                transcription = SystemClock.elapsedRealtime() - start
                                command = heard?.text?.takeIf { it.length <= 80 }.orEmpty()
                                voiceStatus = if (command.isBlank()) "未识别到指令，请重试" else "请核对文字，再点本机执行"
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                voiceStatus = "语音不可用，请检查麦克风或改用文字"
                            } finally {
                                audioJob = null
                            }
                        }
                    }, Modifier.weight(1f), enabled = enabled && ready)
                    Key("本机执行", { route?.let { launch(it, if (transcription > 0) "离线语音" else "本地文字") } },
                        Modifier.weight(1f), enabled = available && route != null)
                }
                if (enabled) Text(voiceStatus, style = MuseType.note)
                pending.firstOrNull()?.let { task ->
                    val key = "pending_" + task.name
                    Text("已验证「${labels[task.ordinal]}」。允许复用入口和父控件 ID、控件类型与点击属性？仅限当前应用版本和语言，不保存聊天内容。", style = MuseType.note)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        Key("允许复用", {
                            prefs.getString(key, null)?.let { prefs.edit().putString("selector_" + task.name, it).remove(key).apply() }
                            pending = pending.drop(1)
                        }, enabled = available)
                        Key("不保存", {
                            prefs.edit().remove(key).apply()
                            pending = pending.drop(1)
                        }, enabled = available)
                    }
                }
                if (recent.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        Key("上次 · " + labels[recent.first().ordinal], { launch(LocalRoute(recent.first()), "最近任务", true) },
                            Modifier.weight(1f), enabled = available)
                        Key("清除记录", { prefs.edit().clear().apply(); recent = emptyList(); pending = emptyList() }, enabled = available)
                    }
                }
                QuickTask.entries.take(labels.size).chunked(2).forEach { pair ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        pair.forEach { task ->
                            Key(labels[task.ordinal], { launch(LocalRoute(task)) }, Modifier.weight(1f), enabled = available)
                        }
                    }
                }
                Text("本机示例：打开 B站、打开声音设置、返回桌面。离线语音使用 Vosk 中文小模型 0.22。", style = MuseType.note)
            }
        },
        confirmButton = { Key(stringResource(R.string.back), { opened = false }) },
    )
}
