// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.cue

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import gg.neighbor.musedive.AppStatus
import gg.neighbor.musedive.R
import gg.neighbor.musedive.core.cue.TalkPhase
import gg.neighbor.musedive.link.MuseLinkService
import gg.neighbor.musedive.talk.TalkActivity
import gg.neighbor.musedive.ui.MainActivity

/** Channels and the notifications MuseDive posts (DESIGN.md 9). */
object Notifications {
    const val CHANNEL_LINK = "link"
    const val CHANNEL_TALK = "talk"
    const val CHANNEL_RESULT = "result"
    const val ID_LINK = 1
    const val ID_WORK = 2
    const val ID_RESULT = 3

    fun createChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannels(listOf(
            NotificationChannel(CHANNEL_LINK, context.getString(R.string.channel_link), NotificationManager.IMPORTANCE_MIN),
            NotificationChannel(CHANNEL_TALK, context.getString(R.string.channel_talk), NotificationManager.IMPORTANCE_LOW)
                .apply { setSound(null, null) },
            NotificationChannel(CHANNEL_RESULT, context.getString(R.string.channel_result), NotificationManager.IMPORTANCE_DEFAULT),
        ))
    }

    /** The foreground-service notification: link state, with Talk, Pause/Resume and Quit. */
    fun link(context: Context, link: AppStatus.Link, paused: Boolean, phase: TalkPhase): Notification {
        val title = when {
            phase != TalkPhase.IDLE -> context.getString(talkText(phase))
            paused -> context.getString(R.string.link_paused)
            else -> context.getString(linkText(link))
        }
        val reason = (link as? AppStatus.Link.Retrying)?.reason
        return Notification.Builder(context, CHANNEL_LINK)
            .setSmallIcon(R.drawable.ic_talk)
            .setContentTitle(title)
            .apply { if (reason != null) setContentText(context.getString(R.string.link_retrying_reason, reason)) }
            .setContentIntent(openApp(context))
            .setOngoing(true)
            .setShowWhen(false)
            .addAction(action(context, R.string.action_talk, talkIntent(context)))
            .addAction(action(context, if (paused) R.string.action_resume else R.string.action_pause,
                MuseLinkService.pendingAction(context, if (paused) MuseLinkService.ACTION_RESUME else MuseLinkService.ACTION_PAUSE)))
            .addAction(action(context, R.string.action_quit, MuseLinkService.pendingAction(context, MuseLinkService.ACTION_QUIT)))
            .build()
    }

    fun working(context: Context, command: String = "", index: Int = 0, total: Int = 0): Notification {
        val label = context.getString(when (command) {
            "phone.tap" -> R.string.live_tap
            "phone.type", "phone.key" -> R.string.live_type
            "phone.swipe", "phone.read_list" -> R.string.live_swipe
            "phone.open" -> R.string.live_open
            "phone.home", "phone.back" -> R.string.live_nav
            "phone.wait" -> R.string.live_check
            else -> R.string.live_busy
        })
        val planned = index in 1..total
        val text = if (planned) context.getString(R.string.live_step, index, total, label)
            else if (command.isBlank()) context.getString(R.string.work_working_body) else label
        val builder = Notification.Builder(context, CHANNEL_TALK)
            .setSmallIcon(R.drawable.ic_talk)
            .setContentTitle(context.getString(R.string.work_working))
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(openApp(context))
            .addAction(action(context, R.string.action_stop, MuseLinkService.pendingAction(context, MuseLinkService.ACTION_STOP_WORK)))
        if (android.os.Build.VERSION.SDK_INT >= 36) {
            // API 36.0 lacks the newer builder setter. Use the AndroidX promotion request key.
            builder.addExtras(android.os.Bundle().apply { putBoolean("android.requestPromotedOngoing", true) })
            builder.setShortCriticalText(if (planned) "$index/$total" else label.take(7))
            val style = Notification.ProgressStyle()
            if (planned) style.setProgress((index - 1) * 100 / total) else style.setProgressIndeterminate(true)
            builder.setStyle(style)
            val standard = builder.build()
            if (standard.hasPromotableCharacteristics()) return standard
            // Early API 36 frameworks require colorization, newer ones reject it.
            val legacy = Notification.Builder.recoverBuilder(context, standard.clone()).setColorized(true).build()
            return if (legacy.hasPromotableCharacteristics()) legacy else standard
        } else builder.setProgress(total, if (planned) index - 1 else 0, !planned)
        return builder.build()
    }

    fun result(context: Context, title: String, body: String): Notification = Notification.Builder(context, CHANNEL_RESULT)
        .setSmallIcon(R.drawable.ic_talk)
        .setContentTitle(title)
        .setContentText(body)
        .setStyle(Notification.BigTextStyle().bigText(body))
        .setAutoCancel(true)
        .setTimeoutAfter(RESULT_TIMEOUT_MS)
        .setContentIntent(openApp(context))
        .build()

    fun linkText(link: AppStatus.Link) = when (link) {
        AppStatus.Link.Off -> R.string.link_off
        AppStatus.Link.NotPaired -> R.string.link_not_paired
        AppStatus.Link.Connecting -> R.string.link_connecting
        AppStatus.Link.Ready -> R.string.link_ready
        is AppStatus.Link.Retrying -> R.string.link_retrying
        AppStatus.Link.PairAgain -> R.string.link_pair_again
    }

    fun talkText(phase: TalkPhase) = when (phase) {
        TalkPhase.IDLE -> R.string.talk_idle
        TalkPhase.PREPARING -> R.string.talk_preparing
        TalkPhase.LISTENING -> R.string.talk_listening
        TalkPhase.SENDING -> R.string.talk_sending
        TalkPhase.THINKING -> R.string.talk_thinking
        TalkPhase.ANSWERING -> R.string.talk_answering
    }

    /** Through the invisible TalkActivity, which can also take the microphone after a reboot. */
    fun talkIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 10, Intent(context, TalkActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 11, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun action(context: Context, label: Int, intent: PendingIntent) =
        Notification.Action.Builder(Icon.createWithResource(context, R.drawable.ic_talk), context.getString(label), intent).build()

    /** A result notice clears itself; the next job's notice replaces it anyway. */
    private const val RESULT_TIMEOUT_MS = 60_000L
}
