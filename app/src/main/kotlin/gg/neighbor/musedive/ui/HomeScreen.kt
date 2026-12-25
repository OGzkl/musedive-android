package gg.neighbor.musedive.ui

import android.content.Intent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.ui.unit.sp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import gg.neighbor.musedive.ChatLine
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
import gg.neighbor.musedive.link.HomeMotion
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
    val saved by app.chat.lines.collectAsState()
    val history = if (setup.agreed && setup.paired) saved else emptyList()
    val intro by app.motion.home.collectAsState(initial = HomeMotion.Waiting)
    val name by app.pairing.portrait.displayName.collectAsState()
    val end by app.journal.end.collectAsState()
    val portrait by app.pairing.portrait.face.collectAsState()
    val draft by app.status.draft.collectAsState()
    val textInFlight by app.status.textInFlight.collectAsState()
    LaunchedEffect(setup.paired) { if (!setup.paired) app.status.draft.value = "" }
    val ready = running && setup.essentials && !policy.paused && !working &&
        link == gg.neighbor.musedive.AppStatus.Link.Ready && phase == gg.neighbor.musedive.core.cue.TalkPhase.IDLE
    HomePanel(home, banner, { app.status.banner.value = null }, onDetails, portrait = portrait, motion = intro.clip,
        pendingWelcome = intro.pending,
        name = name ?: "Muse", history = history,
        clearHistory = { app.chat.clear(); app.journal.newTurn() },
        outcome = end?.takeIf { it == gg.neighbor.musedive.cue.TaskEnd.INTERRUPTED && history.lastOrNull()?.notice != true }
            ?.let { stringResource(it.message) }.orEmpty(),
        textInFlight = textInFlight,
        composer = if (ready || textInFlight) ({
            MessageBar(draft, ready && !textInFlight, { app.status.draft.value = it }, {
                if (MuseLinkService.instance?.talk?.sendText() != true)
                    android.widget.Toast.makeText(context, R.string.text_busy, android.widget.Toast.LENGTH_SHORT).show()
            }, if (setup.microphone) ({ TalkTrigger.press(context) }) else null)
        }) else null,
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
internal fun MessageBar(value: String, enabled: Boolean, edit: (String) -> Unit, send: () -> Unit, voice: (() -> Unit)?) {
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
        val action = Modifier.widthIn(max = (LocalLayout.current.chatWidth * .36f).coerceAtLeast(48.dp))
        if (enabled && value.isEmpty() && voice != null) Key(stringResource(R.string.action_talk), voice, action, fill = Signal.hero)
        else Key(stringResource(R.string.home_send), submit, action, fill = Signal.hero, enabled = enabled && value.isNotBlank())
    }
}

@Composable
internal fun HomePanel(home: HomeModel, banner: Finish?, dismiss: () -> Unit, details: () -> Unit, press: () -> Unit,
    composer: (@Composable () -> Unit)? = null,
    shortcuts: (@Composable () -> Unit)? = null,
    textInFlight: Boolean = false,
    pendingWelcome: Boolean = false,
    motion: java.io.File? = null, name: String = "Muse", outcome: String = "",
    history: List<ChatLine> = emptyList(), clearHistory: (() -> Unit)? = null,
    transcript: String = "", reply: String = "", portrait: android.graphics.Bitmap? = null,
) {
    val layout = LocalLayout.current
    val palette = LocalPalette.current
    val ink = palette.ink
    val label = stringResource(home.primary.label)
    val messages = remember(history, transcript, reply, outcome) {
        history + listOf(ChatLine("user", 0, true, transcript), ChatLine("reply", 0, false, reply),
            ChatLine("result", 0, false, outcome, true)).filter { it.text.isNotBlank() }
    }
    val entered = messages.isNotEmpty()
    val move = remember { Animatable(if (entered) 1f else 0f) }
    LaunchedEffect(entered) {
        move.animateTo(if (entered) 1f else 0f, tween(if (entered) 820 else 460, easing = FastOutSlowInEasing))
    }
    val greeting = !entered && motion?.name?.startsWith("waking-") == true && home.primary != Primary.STOP && !home.talking
    val phaseLabel = if (composer != null && !textInFlight) R.string.home_phase_ready else home.phase
    val ready = phaseLabel == R.string.home_phase_ready && !home.talking && home.primary != Primary.STOP
    val waiting = pendingWelcome && ready && !entered && !greeting
    // 0 = welcome, 1 = invisible text at the handover, 2 = ready.
    var firstFrame by remember { mutableStateOf<java.io.File?>(null) }
    LaunchedEffect(motion) { if (motion == null) firstFrame = null }
    val transition = remember { Animatable(if (greeting || waiting) 1f else 2f) }
    val entrance = remember { Animatable(0f) }
    LaunchedEffect(greeting, ready, waiting, if (greeting) motion else null) {
        when {
            waiting -> transition.snapTo(1f)
            greeting -> {
                transition.snapTo(0f)
                entrance.snapTo(0f)
                // A missing video surface must never prevent a text-only greeting.
                kotlinx.coroutines.withTimeoutOrNull(650L) { snapshotFlow { firstFrame }.first { it == motion } }
                entrance.animateTo(1f, tween(820, delayMillis = 160, easing = FastOutSlowInEasing))
            }
            !ready -> transition.snapTo(2f)
            transition.value < 2f -> {
                transition.animateTo(1f, tween(650, easing = FastOutSlowInEasing))
                transition.animateTo(2f, tween(900, easing = FastOutSlowInEasing))
            }
        }
    }
    val welcoming = greeting || (ready && transition.value < 1f)
    if (gg.neighbor.musedive.BuildConfig.DEBUG) {
        val stage = when {
            entered || !ready -> "inactive"
            waiting -> "waiting"
            welcoming -> "welcome"
            else -> "ready"
        }
        LaunchedEffect(stage) { android.util.Log.d("MHIntro", stage) }
    }
    val lift = move.value
    val showIntro = welcoming || ready || (entered && lift < 1f)
    Box(Modifier.fillMaxSize().background(palette.paper), Alignment.TopCenter) {
        Column(Modifier.widthIn(max = layout.chatWidth).fillMaxSize().padding(horizontal = layout.gutter, vertical = layout.vertical),
            horizontalAlignment = Alignment.CenterHorizontally) {
            if (layout.height >= 220f || composer == null) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("MuseHand", Modifier.weight(1f), style = MuseType.phase, color = ink, maxLines = 1)
                if (history.isNotEmpty() && clearHistory != null && !textInFlight && !home.talking && home.primary != Primary.STOP)
                    ClearChat(clearHistory)
                shortcuts?.invoke()
                Spacer(Modifier.width(Space.s))
                Key(stringResource(R.string.home_details), details)
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val geometry = layout.portrait(maxWidth.value, maxHeight.value)
                val renderSize = layout.portraitSize(maxWidth.value).dp
                val large = geometry.large.dp
                val small = geometry.small.dp
                val top = geometry.top.dp
                val diameter = large - (large - small) * lift
                val limit = maxWidth * layout.bubbleFraction
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Spacer(Modifier.height(top * (1f - lift) + minOf(top, 12.dp) * lift))
                    val tap = home.primary == Primary.STOP || !textInFlight && (home.primary == Primary.TALK || home.primary == Primary.SEND)
                    AvatarButton(Modifier.size(diameter), label, tap, press, renderSize) {
                        androidx.compose.animation.Crossfade(portrait, Modifier.fillMaxSize(),
                            animationSpec = tween(500), label = "portrait") { face ->
                            if (face == null) Sprout(home.look.mode, Modifier.fillMaxSize())
                            else androidx.compose.foundation.Image(face.asImageBitmap(), null, Modifier.fillMaxSize().clip(CircleShape))
                        }
                        if (motion != null) androidx.compose.ui.viewinterop.AndroidView(
                            factory = { context -> MotionView(context, onStarted = { file ->
                                firstFrame = file
                                context.museDive.motion.started(file)
                            }, onFinished = context.museDive.motion::finished) }, modifier = Modifier.fillMaxSize().clip(CircleShape),
                            update = { it.show(motion) })
                    }
                    if (waiting) {
                        Spacer(Modifier.height((layout.introSp + 8).dp * 2 + layout.vertical * 2))
                    } else if (showIntro && lift < 1f) {
                        Text(if (welcoming) stringResource(R.string.muse_welcome, name) else stringResource(R.string.home_phase_ready),
                            Modifier.layout { measurable, constraints ->
                                val text = measurable.measure(constraints)
                                layout(text.width, (text.height * (1f - lift)).toInt()) { text.place(0, 0) }
                            }.graphicsLayer {
                                val reveal = if (welcoming) entrance.value else 1f
                                translationY = (1f - reveal) * 6.dp.toPx()
                                alpha = reveal * (if (greeting) 1f else kotlin.math.abs(transition.value - 1f)) *
                                    (1f - lift * 1.6f).coerceAtLeast(0f)
                            }.padding(horizontal = Space.s, vertical = layout.vertical)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                            color = ink, minLines = 2,
                            style = MuseType.phase.copy(fontSize = layout.introSp.sp, lineHeight = (layout.introSp + 8).sp),
                            textAlign = TextAlign.Center)
                    } else if (!ready) {
                        Text(stringResource(phaseLabel), Modifier.padding(Space.l)
                            .semantics { liveRegion = LiveRegionMode.Polite }, color = ink,
                            style = if (entered) MuseType.headline else MuseType.phase, textAlign = TextAlign.Center)
                    }
                    if (home.talking) Meter(home.look, ink)
                    if (entered) ChatTimeline(messages, name, limit, Modifier.fillMaxWidth().weight(1f))
                }
            }
            if (home.primary == Primary.STOP) {
                Text(stringResource(R.string.task_stop_hint), style = MuseType.note, color = palette.ink2,
                    modifier = Modifier.padding(vertical = layout.vertical), textAlign = TextAlign.Center)
            } else if (composer != null) composer()
            else if (!textInFlight) Key(label, press, Modifier.fillMaxWidth().heightIn(min = layout.actionHeight),
                fill = Signal.hero, style = MuseType.phase)
        }
        if (banner != null) {
            Row(Modifier.widthIn(max = layout.chatWidth).fillMaxWidth().background(palette.surface)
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
