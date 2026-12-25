// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import gg.neighbor.musedive.AppStatus
import gg.neighbor.musedive.core.command.ActionSpeed
import gg.neighbor.musedive.BuildConfig
import gg.neighbor.musedive.R
import gg.neighbor.musedive.a11y.AppLauncher
import gg.neighbor.musedive.a11y.shizuku.ShizukuBridge
import gg.neighbor.musedive.a11y.shizuku.ShizukuState
import gg.neighbor.musedive.a11y.shizuku.ShizukuToggleResult
import gg.neighbor.musedive.cue.Notifications
import gg.neighbor.musedive.link.MuseLinkService
import gg.neighbor.musedive.museDive
import gg.neighbor.musedive.ui.theme.ActionRow
import gg.neighbor.musedive.ui.theme.Key
import gg.neighbor.musedive.ui.theme.Module
import gg.neighbor.musedive.ui.theme.MuseType
import gg.neighbor.musedive.ui.theme.PageTop
import gg.neighbor.musedive.ui.theme.SectionHeading
import gg.neighbor.musedive.ui.theme.Signal
import gg.neighbor.musedive.ui.theme.Space
import gg.neighbor.musedive.ui.theme.StatusRow

@Composable
fun DetailsScreen(setup: SetupState, onBack: () -> Unit, onPair: () -> Unit, onSetup: () -> Unit) {
    val context = LocalContext.current
    val app = context.museDive
    val portraitState by app.pairing.portrait.status.collectAsState()
    val link by app.status.link.collectAsState()
    val trace by app.status.trace.entries.collectAsState()
    val speed by app.prefs.actionSpeed.collectAsState()
    val shizukuEnabled by app.prefs.shizukuEnabled.collectAsState()
    val shizukuState by ShizukuBridge.state.collectAsState()
    val shizukuNotice by ShizukuBridge.lastNotice.collectAsState()
    LaunchedEffect(Unit) { ShizukuBridge.refresh(context) }
    val heard by app.status.heard.collectAsState()
    val reply by app.status.reply.collectAsState()
    val hasTurn = heard.isNotBlank() || reply.isNotBlank()
    val policy by app.prefs.policy.collectAsState()
    val running by MuseLinkService.running.collectAsState()
    val apps = remember {
        AppLauncher(context).apps().filter { it.packageName != context.packageName }.sortedBy { it.label.lowercase() }
    }
    var confirm by remember { mutableStateOf(false) }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            text = { Text(stringResource(R.string.details_confirm_forget)) },
            confirmButton = {
                Key(stringResource(R.string.details_forget), {
                    confirm = false
                    app.pairing.clear()
                    MuseLinkService.instance?.restartLink()
                }, fill = Signal.stop)
            },
            dismissButton = { Key(stringResource(R.string.details_keep), { confirm = false }) },
        )
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(Modifier.widthIn(max = 560.dp).fillMaxSize().padding(horizontal = Space.side)) {
            item {
                PageTop(stringResource(R.string.details_title), onBack)
                LanguagePicker()
                SectionHeading("02", stringResource(R.string.details_link))
                Module {
                    Text(stringResource(if (policy.paused) R.string.link_paused else Notifications.linkText(link)),
                        style = MuseType.headline)
                    (link as? AppStatus.Link.Retrying)?.let {
                        Text(stringResource(R.string.link_retrying_reason, it.reason), style = MuseType.note)
                    }
                    if (link == AppStatus.Link.Ready && !policy.paused) {
                        Text(stringResource(portraitState), style = MuseType.note)
                        Key(stringResource(R.string.face_refresh), { app.pairing.portrait.refresh.trySend(Unit) },
                            enabled = portraitState != R.string.face_pending)
                    }
                    Toggle(stringResource(R.string.home_running), running) { on ->
                        when {
                            !on -> MuseLinkService.quit(context)
                            !setup.essentials -> onSetup()
                            else -> MuseLinkService.start(context, withMicrophone = setup.microphone)
                        }
                    }
                    Toggle(stringResource(R.string.home_pause), policy.paused, app.prefs::setPaused)
                }
                SectionHeading("", stringResource(R.string.speed_title))
                Module {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        for ((mode, label) in listOf(ActionSpeed.STABLE to R.string.speed_stable,
                            ActionSpeed.BALANCED to R.string.speed_balanced, ActionSpeed.FAST to R.string.speed_fast)) {
                            Key(stringResource(label), { app.prefs.setSpeed(mode) }, Modifier.weight(1f),
                                fill = if (mode == speed) Signal.hero else null)
                        }
                    }
                    Text(stringResource(when (speed) {
                        ActionSpeed.STABLE -> R.string.speed_slow_hint
                        ActionSpeed.BALANCED -> R.string.speed_default_hint
                        ActionSpeed.FAST -> R.string.speed_fast_hint
                    }), style = MuseType.note)
                    val shizukuChecked = shizukuEnabled && shizukuState == ShizukuState.READY
                    Toggle(stringResource(R.string.shizuku_title), shizukuChecked) { on ->
                        if (on) ShizukuBridge.requestEnable(context, app.prefs)
                        else ShizukuBridge.disable(app.prefs)
                    }
                    if (shizukuChecked) {
                        val animations by app.prefs.taskNoAnimation.collectAsState()
                        val keyboard by app.prefs.taskNoKeyboard.collectAsState()
                        Toggle(stringResource(R.string.task_no_animation), animations, app.prefs::setTaskNoAnimation)
                        Toggle(stringResource(R.string.task_no_keyboard), keyboard, app.prefs::setTaskNoKeyboard)
                    }
                    val shizukuHint = when (shizukuNotice) {
                        ShizukuToggleResult.NOT_INSTALLED -> R.string.shizuku_need_install
                        ShizukuToggleResult.SERVICE_NOT_RUNNING -> R.string.shizuku_need_service
                        ShizukuToggleResult.PENDING_PERMISSION -> R.string.shizuku_pending_permission
                        ShizukuToggleResult.PERMISSION_DENIED -> R.string.shizuku_denied
                        else -> when {
                            shizukuEnabled && shizukuState != ShizukuState.READY -> R.string.shizuku_fallback_note
                            shizukuState == ShizukuState.READY -> R.string.shizuku_status_ready
                            shizukuState == ShizukuState.PERMISSION_REQUIRED -> R.string.shizuku_status_permission
                            shizukuState == ShizukuState.SERVICE_NOT_RUNNING -> R.string.shizuku_status_stopped
                            else -> R.string.shizuku_status_not_installed
                        }
                    }
                    val shizukuError = shizukuNotice in setOf(
                        ShizukuToggleResult.NOT_INSTALLED,
                        ShizukuToggleResult.SERVICE_NOT_RUNNING,
                        ShizukuToggleResult.PERMISSION_DENIED,
                    ) || (shizukuEnabled && shizukuState != ShizukuState.READY)
                    Text(
                        stringResource(shizukuHint),
                        style = MuseType.small,
                        color = if (shizukuError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                SectionHeading("03", stringResource(R.string.details_setup))
                Module {
                    SetupLamp(R.string.setup_accessibility, setup.accessibility)
                    SetupLamp(R.string.setup_mic, setup.microphone)
                    SetupLamp(R.string.setup_notifications, setup.notifications)
                    SetupLamp(R.string.setup_battery, setup.battery)
                    SetupLamp(R.string.setup_pairing, setup.paired)
                    ActionRow(stringResource(R.string.home_setup), onSetup, outward = false)
                    ActionRow(stringResource(R.string.pair_title), if (setup.agreed) onPair else onSetup, outward = false)
                    if (setup.paired) Key(stringResource(R.string.details_forget), { confirm = true })
                }
                if (hasTurn) {
                    SectionHeading("04", stringResource(R.string.details_last_turn))
                    Module {
                        if (heard.isNotBlank()) Text(stringResource(R.string.home_you, heard))
                        if (reply.isNotBlank()) Text(stringResource(R.string.home_muse, reply))
                    }
                }
                SectionHeading(if (hasTurn) "05" else "04", stringResource(R.string.details_commands))
                if (trace.isEmpty()) Text(stringResource(R.string.details_no_commands), style = MuseType.note)
                else Text(stringResource(R.string.speed_trace), style = MuseType.small)
            }
            items(trace) { entry ->
                val previous = trace.filter { it.atMs < entry.atMs }.maxByOrNull { it.atMs }
                val gap = previous?.let { entry.atMs - it.atMs - it.durationMs }
                Text(
                    stringResource(R.string.details_command_line, entry.command, entry.code, entry.durationMs),
                    style = MuseType.mono,
                    color = if (entry.ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                )
                val other = (entry.durationMs - entry.queueMs - entry.readMs - entry.imageMs - entry.uploadMs).coerceAtLeast(0)
                if (entry.source.isNotEmpty()) Text(buildString {
                    append(entry.source)
                    if (entry.reused) append(" · 复用")
                    append(" · 观察 ${entry.observations} 次 · 接管 ${entry.handoffs} 次")
                    if (entry.recognitionMs > 0) append(" · 另计转写 ${entry.recognitionMs} 毫秒")
                }, style = MuseType.small)
                Text(stringResource(R.string.timing_parts, entry.queueMs, entry.readMs, entry.imageMs,
                    entry.uploadMs, other), style = MuseType.small)
                if (entry.imageBytes > 0) Text(stringResource(R.string.image_stats, entry.captures,
                    entry.encodes, entry.imageBytes), style = MuseType.note)
                if (entry.steps.isNotEmpty()) Text(stringResource(R.string.timing_steps,
                    entry.steps.joinToString(" / ")), style = MuseType.small)
                if (gap != null && gap >= 0) Text(stringResource(R.string.speed_gap, gap),
                    style = MuseType.small, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item {
                SectionHeading(if (hasTurn) "06" else "05", stringResource(R.string.details_blocked))
                Text(stringResource(R.string.details_blocked_body), style = MuseType.note)
            }
            items(apps, key = { it.packageName + "/" + it.label }) { launcher ->
                val blocked = launcher.packageName in policy.blockedPackages
                Row(
                    Modifier.fillMaxWidth().toggleable(blocked, role = Role.Checkbox) { on ->
                        val packages = policy.blockedPackages
                        app.prefs.setBlocked(if (on) packages + launcher.packageName else packages - launcher.packageName)
                    }.padding(vertical = Space.m),
                    horizontalArrangement = Arrangement.spacedBy(Space.m),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = blocked, onCheckedChange = null)
                    Text(launcher.label)
                }
            }
            item {
                Text(stringResource(R.string.details_version, BuildConfig.VERSION_NAME),
                    Modifier.padding(vertical = Space.xl), style = MuseType.small)
            }
        }
    }
}

@Composable
private fun SetupLamp(label: Int, ok: Boolean) {
    val value = stringResource(if (ok) R.string.done_mark else R.string.state_off)
    StatusRow(stringResource(label), ok, value, value)
}

@Composable
private fun Toggle(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = change).padding(vertical = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), style = MuseType.note)
        Switch(checked, onCheckedChange = null)
    }
}
