// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.cue

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import gg.neighbor.musedive.Finish
import gg.neighbor.musedive.R
import gg.neighbor.musedive.core.command.CommandListener
import gg.neighbor.musedive.core.cue.FinishNotice
import gg.neighbor.musedive.core.cue.WorkCue
import gg.neighbor.musedive.museDive

/**
 * "Muse is working…" while Muse acts on the phone, then a short notice with a sound when it has finished: Muse's
 * own last words, or "Done ✓" / "Stopped ✕" (DESIGN.md 9). In front of MuseDive itself, an in-app banner instead.
 */
class WorkNotifier(private val context: Context) : CommandListener {
    private var cue = WorkCue()
    private var atWork = 0
    private val lock = Any()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val status = context.museDive.status
    private val journal = context.museDive.journal
    private var failure: TaskEnd? = null

    init {
        // A restarted service has a new cue even if the process survived.
        status.working.value = false
    }

    override fun started(command: String): Unit = synchronized(lock) {
        if (!WorkCue.isJob(command)) {
            cue.invoked()
            return
        }
        atWork++
        val began = cue.begin(now()) == WorkCue.Event.Began
        if (began) {
            failure = null
            gg.neighbor.musedive.a11y.PilotAccessibilityService.current?.messages?.clear()
            status.trace.tasks.begin(SystemClock.uptimeMillis())
            journal.begin()
        }
        status.working.value = true
        if (began && canNotify()) {
            manager.cancel(Notifications.ID_RESULT)
            manager.notify(Notifications.ID_WORK, Notifications.working(context))
        }
    }

    override fun progress(command: String, index: Int, total: Int): Unit = synchronized(lock) {
        if (cue.isWorking && WorkCue.isJob(command) && canNotify()) {
            manager.notify(Notifications.ID_WORK, Notifications.working(context, command, index, total))
        }
    }

    override fun finished(command: String, ok: Boolean): Unit = synchronized(lock) {
        if (!WorkCue.isJob(command)) return
        atWork = (atWork - 1).coerceAtLeast(0)
        if (!ok) failure = TaskEnd.failure(status.trace.entries.value.firstOrNull { it.command == command }?.code.orEmpty())
        cue.end(now(), ok)
    }

    fun replied(text: String) = synchronized(lock) { cue.replied(now(), text) }

    /** Called about twice a second by the link service. */
    fun tick() {
        val event = synchronized(lock) {
            val result = cue.check(now(), atWork, status.talk.value) as? WorkCue.Event.Finished ?: return
            status.trace.tasks.finish(SystemClock.uptimeMillis(), failure == null && result.ok)
            journal.finish(failure ?: if (result.ok) TaskEnd.DONE else TaskEnd.FAILED)
            status.working.value = false
            manager.cancel(Notifications.ID_WORK)
            if (failure == null) result else WorkCue.Event.Finished(false, null)
        }
        if (!WorkCue.maySound(status.talk.value)) return
        val (title, body) = when (val content = FinishNotice.content(event.ok, event.reply)) {
            is FinishNotice.Content.Reply -> context.getString(R.string.result_reply_title) to content.message
            is FinishNotice.Content.Mark -> if (content.ok) {
                context.getString(R.string.result_done) to context.getString(R.string.result_done_body)
            } else {
                context.getString(R.string.result_stopped) to context.getString(R.string.result_stopped_body)
            }
        }
        if (status.appInFront.value || !canNotify()) {
            status.banner.value = Finish(event.ok, title, body)
            Tones.finished()
        } else {
            manager.notify(Notifications.ID_RESULT, Notifications.result(context, title, body))
        }
    }

    /** The owner pressed Stop: the working notice goes at once. */
    internal fun stopped(reason: TaskEnd = TaskEnd.STOP) = synchronized(lock) {
        if (cue.isWorking) {
            status.trace.tasks.finish(SystemClock.uptimeMillis(), false, interrupted = true)
            journal.finish(reason)
        }
        atWork = 0
        cue = WorkCue()
        status.working.value = false
        manager.cancel(Notifications.ID_WORK)
    }

    private fun canNotify() = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun now() = SystemClock.uptimeMillis() / 1000.0
}
