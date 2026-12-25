package gg.neighbor.musedive.ui

import android.content.Intent
import gg.neighbor.musedive.core.command.LocalRoute
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import gg.neighbor.musedive.Finish
import gg.neighbor.musedive.R
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import gg.neighbor.musedive.avatar.MuseMode
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import gg.neighbor.musedive.link.MuseLinkService
import gg.neighbor.musedive.museDive
import gg.neighbor.musedive.talk.TalkTrigger
import gg.neighbor.musedive.ui.home.*
import gg.neighbor.musedive.ui.theme.*
import kotlinx.coroutines.delay

@Composable
fun HomeScreen(setup: SetupState, onDetails: () -> Unit, onSetup: () -> Unit, onPair: () -> Unit) {
    val context = LocalContext.current
    val app = context.museDive
    val link by app.status.link.collectAsState()
    val phase by app.status.talk.collectAsState()
    val banner by app.status.banner.collectAsState()
    val working by app.status.working.collectAsState()
    val policy by app.prefs.policy.collectAsState()
    val running by MuseLinkService.running.collectAsState()
    LaunchedEffect(setup.essentials, setup.accessibility, setup.paired, running) {
        if (gg.neighbor.musedive.BuildConfig.DEBUG) android.util.Log.d("MuseReadiness",
            "accessibility=" + setup.accessibility + " paired=" + setup.paired + " running=" + running)
    }
    val remaining = listOf(setup.microphone, setup.notifications, setup.battery).count { !it }
    val home = HomeModel.of(HomeInputs(setup.essentials, remaining, link, phase, policy.paused, running, working, setup.microphone))
        .let { model ->
            if (model.primary == Primary.SETUP && setup.agreed && setup.accessibility && !setup.paired)
                model.copy(phase = R.string.link_not_paired, primary = Primary.PAIR)
            else model
        }
    LaunchedEffect(banner) {
        val shown = banner ?: return@LaunchedEffect
        delay(3000)
        app.status.banner.compareAndSet(shown, null)
    }
    val resident by app.prefs.showAvatar.collectAsState()
    val taskAvatar by app.prefs.showTaskAvatar.collectAsState()
    val heard by app.status.heard.collectAsState()
    val reply by app.status.reply.collectAsState()
    val portrait by app.pairing.portrait.face.collectAsState()
    val draft by app.status.draft.collectAsState()
    val localScope = rememberCoroutineScope()
    val textInFlight by app.status.textInFlight.collectAsState()
    LaunchedEffect(setup.paired) { if (!setup.paired) app.status.draft.value = "" }
    val ready = running && setup.essentials && !policy.paused && !working &&
        link == gg.neighbor.musedive.AppStatus.Link.Ready && phase == gg.neighbor.musedive.core.cue.TalkPhase.IDLE
    HomePanel(home, banner, { app.status.banner.value = null }, onDetails, resident = resident, portrait = portrait,
        textInFlight = textInFlight,
        taskAvatar = taskAvatar, toggleTaskAvatar = { app.prefs.setTaskAvatar(!taskAvatar) },
        shortcuts = { QuickMenu(setup.agreed && setup.accessibility && !policy.paused && !working &&
            !textInFlight && phase == gg.neighbor.musedive.core.cue.TalkPhase.IDLE) },
        composer = if (ready || textInFlight) ({
            MessageBar(draft, ready && !textInFlight, { app.status.draft.value = it }, {
                val route = LocalRoute.parse(draft)
                if (route != null && setup.accessibility) {
                    if (app.status.draft.compareAndSet(draft, "")) localScope.launch {
                        navigateLocal(context, route, "首页文字")
                    }
                } else if (MuseLinkService.instance?.talk?.sendText() != true)
                    android.widget.Toast.makeText(context, R.string.text_busy, android.widget.Toast.LENGTH_SHORT).show()
            }, if (setup.microphone) ({ TalkTrigger.press(context) }) else null)
        }) else null,
        quit = { MuseLinkService.quit(context) }, toggle = { app.prefs.setAvatar(!resident) }, transcript = heard, reply = reply,
        press = {
        when (home.primary) {
            Primary.TALK, Primary.SEND -> TalkTrigger.press(context)
            Primary.STOP -> context.startService(Intent(context, MuseLinkService::class.java).setAction(MuseLinkService.ACTION_STOP_WORK))
            Primary.RESUME -> app.prefs.setPaused(false)
            Primary.START -> MuseLinkService.start(context, withMicrophone = setup.microphone)
            Primary.PAIR -> onPair()
            Primary.SETUP -> onSetup()
        }
    })
}

@Composable
private fun MessageBar(value: String, enabled: Boolean, edit: (String) -> Unit, send: () -> Unit, voice: (() -> Unit)?) {
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val submit = {
        if (enabled && value.isNotBlank()) {
            focus.clearFocus()
            send()
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        androidx.compose.material3.OutlinedTextField(
            value = value, onValueChange = edit, modifier = Modifier.weight(1f),
            placeholder = { Text(stringResource(R.string.text_hint), maxLines = 1) },
            shape = RoundedCornerShape(26.dp), singleLine = true,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                imeAction = androidx.compose.ui.text.input.ImeAction.Send),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSend = { submit() }),
        )
        if (enabled && value.isEmpty() && voice != null) Key(stringResource(R.string.action_talk), voice, fill = Signal.hero)
        else Key(stringResource(R.string.home_send), submit, fill = Signal.hero, enabled = enabled && value.isNotBlank())
    }
}

@Composable
internal fun HomePanel(home: HomeModel, banner: Finish?, dismiss: () -> Unit, details: () -> Unit, press: () -> Unit,
    composer: (@Composable () -> Unit)? = null,
    shortcuts: (@Composable () -> Unit)? = null,
    textInFlight: Boolean = false,
    resident: Boolean = true, toggle: () -> Unit = {}, transcript: String = "", quit: () -> Unit = {}, reply: String = "", portrait: android.graphics.Bitmap? = null,
    taskAvatar: Boolean = true, toggleTaskAvatar: (() -> Unit)? = null,
) {
    val waiting = !textInFlight && (composer != null || (home.primary == Primary.TALK && !home.talking))
    val palette = LocalPalette.current
    val ink = palette.ink
    val label = stringResource(home.primary.label)
    val chatting = transcript.isNotBlank() || reply.isNotBlank()
    Box(Modifier.fillMaxSize().background(palette.paper), Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 480.dp).fillMaxSize().padding(horizontal = Space.side, vertical = Space.l),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("MuseHand", Modifier.weight(1f), style = MuseType.phase, color = ink, maxLines = 1)
                shortcuts?.invoke()
                Spacer(Modifier.width(Space.s))
                Key(stringResource(R.string.home_details), details)
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                val scroll = rememberScrollState()
                LaunchedEffect(transcript, reply) { if (chatting) scroll.scrollTo(scroll.maxValue) }
                val limit = maxWidth * .86f
                Column(Modifier.fillMaxWidth().verticalScroll(scroll), horizontalAlignment = Alignment.CenterHorizontally) {
                    val tap = !textInFlight && (home.primary == Primary.TALK || home.primary == Primary.SEND)
                    val portraitModifier = Modifier.size(if (chatting) 88.dp else 164.dp)
                        .then(if (tap) Modifier.clickable(onClickLabel = label, onClick = press) else Modifier)
                    if (portrait == null) Sprout(home.look.mode, portraitModifier)
                    else androidx.compose.foundation.Image(portrait.asImageBitmap(), null, portraitModifier.clip(CircleShape))
                    Text(stringResource(if (composer != null && !textInFlight) R.string.home_phase_ready else home.phase), Modifier.padding(Space.l)
                        .semantics { liveRegion = LiveRegionMode.Polite }, color = ink,
                        style = if (chatting) MuseType.headline else MuseType.phase, textAlign = TextAlign.Center)
                    if (home.talking) Meter(home.look, ink)
                    for ((mine, message) in listOf(true to transcript, false to reply)) {
                        if (message.isBlank()) continue
                        Column(Modifier.align(if (mine) Alignment.End else Alignment.Start)
                            .widthIn(max = limit).padding(vertical = Space.s)) {
                            if (!mine) Text("Muse", Modifier.padding(start = Space.m, bottom = Space.xs),
                                style = MuseType.small, color = palette.ink2)
                            Text(message, Modifier.background(if (mine) palette.ink else palette.surface,
                                RoundedCornerShape(22.dp, 22.dp, if (mine) 5.dp else 22.dp, if (mine) 22.dp else 5.dp))
                                .padding(horizontal = Space.l, vertical = Space.m),
                                style = MuseType.body, color = if (mine) palette.paper else ink)
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = Space.m),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                Key(onClick = toggle, modifier = Modifier.weight(1f)) {
                    Lamp(Signal.done, resident)
                    Spacer(Modifier.width(Space.s))
                    Text(stringResource(if (resident) R.string.avatar_hide else R.string.avatar_show),
                        color = ink, style = MuseType.keySmall)
                }
                if (waiting) Key(stringResource(R.string.action_stop), quit)
                if (composer != null && home.primary == Primary.STOP) Key(label, press, fill = Signal.stop)
            }
            if (!resident && toggleTaskAvatar != null) {
                Key(onClick = toggleTaskAvatar, modifier = Modifier.fillMaxWidth()) {
                    Lamp(Signal.done, taskAvatar)
                    Text(if (taskAvatar) "任务时显示角色 · 已开启" else "任务时显示角色 · 已关闭",
                        color = ink, style = MuseType.keySmall)
                }
            }
            if (composer != null) composer()
            else if (!textInFlight || home.primary == Primary.STOP) Key(label, press, Modifier.fillMaxWidth().heightIn(min = 60.dp),
                fill = if (home.primary == Primary.STOP) Signal.stop else Signal.hero, style = MuseType.phase)
        }
        if (banner != null) {
            Row(Modifier.widthIn(max = 480.dp).fillMaxWidth().background(palette.surface)
                .clickable(onClickLabel = stringResource(R.string.home_banner_close), onClick = dismiss)
                .semantics { liveRegion = LiveRegionMode.Polite }.padding(Space.l),
                horizontalArrangement = Arrangement.spacedBy(Space.m), verticalAlignment = Alignment.CenterVertically) {
                Lamp(if (banner.ok) Signal.done else Signal.stop, true)
                Column(Modifier.weight(1f)) {
                    Text(banner.title, style = MuseType.phase)
                    Text(banner.body, style = MuseType.mono, maxLines = 3)
                }
                Text(stringResource(R.string.home_banner_close), style = MuseType.keySmall)
            }
        }
    }
}

@Composable
private fun Sprout(mode: MuseMode, modifier: Modifier) {
    Canvas(modifier) {
        val d = size.minDimension / 100f
        fun p(x: Int, y: Int) = Offset(x * d, y * d)
        val cocoa = Color(0xFF412B20)
        val tan = Color(0xFFDFB68C)
        drawOval(cocoa.copy(alpha = .11f), p(20, 86), Size(60*d, 8*d))
        drawLine(cocoa, p(49, 26), p(55, 13), 2*d, StrokeCap.Round)
        drawOval(Color(0xFF83935D), p(53, 7), Size(15*d, 9*d))
        for (x in listOf(16, 84)) drawCircle(tan, 10*d, p(x, 60))
        drawRoundRect(Brush.radialGradient(listOf(Color(0xFFFFE7C6), tan, Color(0xFFC19069)),
            p(37, 35), 62*d), p(13, 20), Size(74*d, 68*d), CornerRadius(32*d, 32*d))
        for (x in listOf(37, 63)) {
            drawCircle(Color(0x55E78769), 5*d, p(if (x < 50) 28 else 72, 63))
            if (mode == MuseMode.OFF || mode == MuseMode.THINKING)
                drawLine(cocoa, p(x-3, 53), p(x+3, 53), 2*d, StrokeCap.Round)
            else {
                drawCircle(cocoa, (if (mode == MuseMode.LISTENING) 4 else 3)*d, p(x, 52))
                drawCircle(Color.White, d, p(x-1, 51))
            }
        }
        if (mode == MuseMode.SPEAKING) drawCircle(cocoa, 4*d, p(50, 63))
        else drawArc(cocoa, if (mode == MuseMode.ERROR) 205f else 25f, 130f, false,
            p(44, if (mode == MuseMode.ERROR) 62 else 56), Size(12*d, 9*d),
            style = androidx.compose.ui.graphics.drawscope.Stroke(2*d, cap = StrokeCap.Round))
    }
}
