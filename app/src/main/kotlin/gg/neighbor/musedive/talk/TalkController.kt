// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.talk

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import gg.neighbor.musedive.R
import gg.neighbor.musedive.core.cue.TalkPhase
import gg.neighbor.musedive.core.cue.TalkPress
import gg.neighbor.musedive.core.link.GadgetSession
import gg.neighbor.musedive.core.link.VoiceTurn
import gg.neighbor.musedive.cue.Tones
import gg.neighbor.musedive.museDive
import gg.neighbor.musedive.ui.navigateLocal
import gg.neighbor.musedive.core.command.QuickFlow
import gg.neighbor.musedive.a11y.PilotAccessibilityService
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A spoken turn with Muse, started by any talk trigger: listen, send the note over the gadget's own session, speak
 * the replies (DESIGN.md 8.3). A press while Muse answers starts a new turn; Muse's work on the phone goes on.
 */
class TalkController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val session: () -> GadgetSession?,
    private val nodeId: () -> String?,
    private val onReply: (String) -> Unit,
) {
    private val status = context.museDive.status
    private val recorder = VoiceRecorder(context)
    private val speaker = ReplySpeaker(context)
    private val audio = context.getSystemService(AudioManager::class.java)
    private val listenFocus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).build())
        .build()
    private val turns = AtomicInteger(0)
    private var turn: Job? = null

    @Synchronized fun sendText(): Boolean {
        val app = context.museDive
        val draft = status.draft.value
        val message = draft.trim()
        val live = session() ?: return false
        val node = nodeId() ?: return false
        if (message.isEmpty() || !live.isRegistered || app.prefs.policy.value.paused ||
            !app.prefs.agreed.value || status.working.value || turn?.isActive == true ||
            status.talk.value != TalkPhase.IDLE) return false
        status.textInFlight.value = true
        status.draft.compareAndSet(draft, "")
        status.talk.value = TalkPhase.SENDING
        status.heard.value = message
        status.reply.value = ""
        turn = scope.launch {
            var accepted = false
            try {
                val chat = app.prefs.voiceChat() ?: return@launch tell(R.string.text_failed)
                val result = VoiceTurn(live, {}, { answer ->
                    status.reply.value = listOf(status.reply.value, answer).filter { it.isNotBlank() }.joinToString("\n")
                    onReply(answer)
                    status.talk.value = TalkPhase.ANSWERING
                }, onAccepted = {
                    accepted = true
                    status.talk.value = TalkPhase.THINKING
                }).runText(chat, node, message)
                if (result !is VoiceTurn.Outcome.Replied) tell(R.string.text_failed)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                tell(R.string.text_failed)
            } finally {
                if (!accepted && app.pairing.paired.value) status.draft.compareAndSet("", draft)
                status.talk.value = TalkPhase.IDLE
                status.textInFlight.value = false
            }
        }
        return true
    }

    @Synchronized fun press() {
        if (status.textInFlight.value) return
        when (TalkPress.action(status.talk.value)) {
            TalkPress.Action.SEND_NOW -> recorder.finishNow()
            TalkPress.Action.START_LISTENING, TalkPress.Action.NEW_TURN -> startTurn()
        }
    }

    fun shutdown() {
        turn?.cancel()
        speaker.shutdown()
    }

    private fun startTurn() {
        speaker.stop()
        turn?.cancel()
        val id = turns.incrementAndGet()
        turn = scope.launch {
            try {
                runTurn(id)
            } finally {
                audio.abandonAudioFocusRequest(listenFocus)
                if (turns.get() == id) status.talk.value = TalkPhase.IDLE
            }
        }
    }

    private suspend fun runTurn(id: Int) {
        status.talk.value = TalkPhase.PREPARING
        if (!recorder.permitted()) return tell(R.string.talk_no_mic)
        val app = context.museDive
        val foreground = status.appInFront.value
        val epoch = app.actionGate.generation
        fun valid() = id == turns.get() && !app.prefs.policy.value.paused && app.prefs.agreed.value &&
            epoch == app.actionGate.generation
        if (!valid()) return
        audio.requestAudioFocus(listenFocus)
        Tones.listen()
        status.talk.value = TalkPhase.LISTENING
        val note = recorder.record() ?: return tell(R.string.talk_no_mic)
        audio.abandonAudioFocusRequest(listenFocus)
        if (!note.heardSpeech) return tell(R.string.talk_nothing_heard)
        status.talk.value = TalkPhase.SENDING
        status.heard.value = ""
        if (!valid()) return
        if (foreground && status.appInFront.value && note.pcm.size <= 16000 * 7 &&
            PilotAccessibilityService.current != null && !status.working.value) {
            val began = SystemClock.elapsedRealtime()
            val heard = OfflineChinese.decode(context, note.pcm)
            val route = heard?.command()
            if (!valid()) return
            if (route != null) {
                status.heard.value = heard.text
                status.reply.value = "正在本机执行"
                note.pcm.fill(0)
                val result = withContext(Dispatchers.Main.immediate) {
                    navigateLocal(context, route, "首页语音", SystemClock.elapsedRealtime() - began)
                }
                status.reply.value = if (result == QuickFlow.Result.OK) "已在本机核对目标页面" else "未确认完成，请检查目标页面"
                return
            }
        }
        val live = withTimeoutOrNull(CONNECT_WAIT_MS) {
            while (session()?.isRegistered != true) delay(POLL_MS)
            session()
        }
        val node = nodeId()
        if (live == null || node == null) return tell(R.string.talk_not_connected)
        val chat = app.prefs.voiceChat() ?: return tell(R.string.talk_failed)
        if (!valid()) return
        val outcome = VoiceTurn(
            session = live,
            onHeard = { heard ->
                status.heard.value = heard
                if (turns.get() == id && status.talk.value == TalkPhase.SENDING) status.talk.value = TalkPhase.THINKING
            },
            onReply = { text ->
                status.reply.value = text
                onReply(text)
                if (turns.get() == id) status.talk.value = TalkPhase.ANSWERING
                scope.launch { speaker.speak(text) }
            },
        ).run(chat, node, note.pcm)
        if (outcome is VoiceTurn.Outcome.Failed) tell(R.string.talk_failed)
        // Let the last reply be heard to the end before the turn is over.
        delay(SPEECH_START_MS)
        speaker.speaking.first { !it }
    }

    private fun tell(message: Int) {
        Handler(Looper.getMainLooper()).post { Toast.makeText(context, message, Toast.LENGTH_SHORT).show() }
    }

    private companion object {
        /** A press right after Start may come before the link is up. */
        const val CONNECT_WAIT_MS = 10_000L
        const val POLL_MS = 200L
        /** Text-to-speech takes a moment to report that it started speaking. */
        const val SPEECH_START_MS = 500L
    }
}
