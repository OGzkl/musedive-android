// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.ui

import android.Manifest
import android.app.StatusBarManager
import android.content.ComponentName
import android.graphics.drawable.Icon
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import gg.neighbor.musedive.R
import gg.neighbor.musedive.link.MuseLinkService
import gg.neighbor.musedive.museDive
import gg.neighbor.musedive.talk.TalkTileService
import gg.neighbor.musedive.ui.theme.ActionRow
import gg.neighbor.musedive.ui.theme.Key
import gg.neighbor.musedive.ui.theme.Lamp
import gg.neighbor.musedive.ui.theme.LocalPalette
import gg.neighbor.musedive.ui.theme.Module
import gg.neighbor.musedive.ui.theme.MuseType
import gg.neighbor.musedive.ui.theme.PageColumn
import gg.neighbor.musedive.ui.theme.PageTop
import gg.neighbor.musedive.ui.theme.Signal
import gg.neighbor.musedive.ui.theme.Space

internal enum class Step(val title: Int, val body: Int) {
    WELCOME(R.string.step_welcome_title, R.string.step_welcome_body),
    DISCLOSURE(R.string.step_disclosure_title, R.string.step_disclosure_body),
    ACCESSIBILITY(R.string.step_a11y_title, R.string.step_a11y_body),
    MICROPHONE(R.string.step_mic_title, R.string.step_mic_body),
    NOTIFICATIONS(R.string.step_notif_title, R.string.step_notif_body),
    BATTERY(R.string.step_battery_title, R.string.step_battery_body),
    PAIRING(R.string.step_pair_title, R.string.step_pair_body),
    BUTTON(R.string.step_button_title, R.string.step_button_body),
    START(R.string.step_start_title, R.string.step_start_body),
}

internal enum class SetupAction {
    BACK, NEXT, AGREE, DECLINE, ACCESSIBILITY, APP_INFO, MIC, NOTIFY, BATTERY, PAIR, TILE, ASSISTANT, START, HOME,
}

@Composable
fun Onboarding(resumes: Int, onPair: () -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    val tileLabel = stringResource(R.string.tile_label)
    val prefs = context.museDive.prefs
    var index by rememberSaveable {
        mutableIntStateOf(Step.entries.firstOrNull { it.name == prefs.setupStep }?.ordinal ?: 0)
    }
    fun move(to: Int) {
        index = to.coerceIn(0, Step.entries.lastIndex)
        prefs.setupStep = Step.entries[index].name
    }
    var refresh by remember { mutableIntStateOf(0) }
    val state = remember(resumes, refresh) { SetupState.read(context) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh++ }
    BackHandler(index > 0) { move(if (state.agreed) index - 1 else 0) }
    SetupPage(Step.entries[index], state) { action ->
        when (action) {
            SetupAction.BACK -> move(if (state.agreed) index - 1 else 0)
            SetupAction.NEXT -> move(index + 1)
            SetupAction.AGREE -> {
                context.museDive.prefs.setAgreed(true)
                refresh++
                move(Step.ACCESSIBILITY.ordinal)
            }
            SetupAction.DECLINE -> {
                val app = context.museDive
                app.prefs.setAgreed(false)
                if (MuseLinkService.running.value) MuseLinkService.quit(context) else app.prefs.shouldRun = false
                onDone()
            }
            SetupAction.ACCESSIBILITY -> SettingsLinks.open(context, SettingsLinks.accessibility())
            SetupAction.APP_INFO -> SettingsLinks.open(context, SettingsLinks.appInfo(context))
            SetupAction.MIC -> permission.launch(Manifest.permission.RECORD_AUDIO)
            SetupAction.NOTIFY -> if (Build.VERSION.SDK_INT >= 33) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            SetupAction.BATTERY -> SettingsLinks.open(context, SettingsLinks.battery())
            SetupAction.PAIR -> onPair()
            SetupAction.TILE -> if (Build.VERSION.SDK_INT >= 33) {
                context.getSystemService(StatusBarManager::class.java).requestAddTileService(
                    ComponentName(context, TalkTileService::class.java),
                    tileLabel,
                    Icon.createWithResource(context, R.drawable.ic_talk),
                    context.mainExecutor,
                ) { }
            }
            SetupAction.ASSISTANT -> SettingsLinks.open(context, SettingsLinks.defaultApps())
            SetupAction.START -> {
                if (state.essentials) MuseLinkService.start(context, withMicrophone = state.microphone)
                onDone()
            }
            SetupAction.HOME -> onDone()
        }
    }
}

@Composable
internal fun SetupPage(requested: Step, state: SetupState, act: (SetupAction) -> Unit) {
    // A restored activity may point past the disclosure even after consent was withdrawn.
    val step = if (!state.agreed && requested > Step.DISCLOSURE) Step.DISCLOSURE else requested
    val granted = when (step) {
        Step.ACCESSIBILITY -> state.accessibility
        Step.MICROPHONE -> state.microphone
        Step.NOTIFICATIONS -> state.notifications
        Step.BATTERY -> state.battery
        Step.PAIRING -> state.paired
        else -> null
    }
    val incomplete = step == Step.START && !state.essentials
    key(step) {
        PageColumn {
            PageTop(
                stringResource(if (incomplete) R.string.setup_later_title else step.title),
                if (step == Step.WELCOME) null else ({ act(SetupAction.BACK) }),
            ) {
                Text(stringResource(R.string.step_count, step.ordinal + 1, Step.entries.size), style = MuseType.mono)
            }
            Row(
                Modifier.padding(vertical = Space.l),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Space.m),
            ) {
                Step.entries.forEach { Lamp(if (it == step) Signal.hero else Signal.done, it <= step) }
            }
            Module {
                if (granted == true) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        Lamp(Signal.done)
                        Text(stringResource(R.string.done_mark), style = MuseType.headline)
                    }
                } else {
                    Text(stringResource(if (incomplete) R.string.setup_later_body else step.body), style = MuseType.body)
                    StepControls(step, act)
                }
            }
            if (step == Step.WELCOME) {
                LanguagePicker(code = "")
                if (state.agreed) {
                    Key(stringResource(R.string.setup_home), { act(SetupAction.HOME) },
                        Modifier.fillMaxWidth().padding(top = Space.l))
                }
            }
            if (step == Step.ACCESSIBILITY && granted == false && Build.VERSION.SDK_INT >= 33) {
                Module(Modifier.padding(top = Space.l)) {
                    Text(stringResource(R.string.setup_restricted_title), style = MuseType.headline)
                    Text(stringResource(R.string.step_a11y_restricted), style = MuseType.note)
                    ActionRow(stringResource(R.string.open_app_info), { act(SetupAction.APP_INFO) })
                }
            }
            if (step == Step.BUTTON) {
                Module(Modifier.padding(top = Space.l)) {
                    Text(stringResource(R.string.assistant_body), style = MuseType.note)
                    ActionRow(stringResource(R.string.assistant_settings), { act(SetupAction.ASSISTANT) })
                }
            }
            Spacer(Modifier.height(Space.xl))
            when (step) {
                Step.DISCLOSURE -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                        Key(stringResource(R.string.not_now), { act(SetupAction.DECLINE) }, Modifier.weight(1f))
                        Key(stringResource(R.string.agree), { act(SetupAction.AGREE) }, Modifier.weight(1f), fill = Signal.hero)
                    }
                }
                Step.START -> if (incomplete) SetupKey(R.string.setup_home, SetupAction.HOME, act)
                    else SetupKey(R.string.start, SetupAction.START, act)
                else -> SetupKey(if (granted == false) R.string.skip else R.string.next, SetupAction.NEXT, act, granted != false)
            }
        }
    }
}

@Composable
private fun StepControls(step: Step, act: (SetupAction) -> Unit) {
    when (step) {
        Step.ACCESSIBILITY -> SetupKey(R.string.open_settings, SetupAction.ACCESSIBILITY, act)
        Step.MICROPHONE, Step.NOTIFICATIONS -> {
            val mic = step == Step.MICROPHONE
            if (mic || Build.VERSION.SDK_INT >= 33) {
                SetupKey(R.string.allow, if (mic) SetupAction.MIC else SetupAction.NOTIFY, act)
            }
            Text(stringResource(R.string.setup_denied), style = MuseType.small, color = LocalPalette.current.ink2)
            ActionRow(stringResource(R.string.open_app_info), { act(SetupAction.APP_INFO) })
        }
        Step.BATTERY -> SetupKey(R.string.open_settings, SetupAction.BATTERY, act)
        Step.PAIRING -> SetupKey(R.string.setup_pair_action, SetupAction.PAIR, act)
        Step.BUTTON -> {
            ActionRow(stringResource(R.string.open_settings), { act(SetupAction.ACCESSIBILITY) })
            if (Build.VERSION.SDK_INT >= 33) ActionRow(stringResource(R.string.add_tile), { act(SetupAction.TILE) })
        }
        else -> Unit
    }
}

@Composable
private fun SetupKey(label: Int, action: SetupAction, act: (SetupAction) -> Unit, primary: Boolean = true) {
    Key(stringResource(label), { act(action) }, Modifier.fillMaxWidth(), fill = if (primary) Signal.hero else null, style = MuseType.button)
}
