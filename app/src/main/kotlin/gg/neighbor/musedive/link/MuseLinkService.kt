// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.link

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import gg.neighbor.musedive.AppStatus
import gg.neighbor.musedive.BuildConfig
import gg.neighbor.musedive.a11y.AccessibilityPhone
import gg.neighbor.musedive.a11y.AndroidClock
import gg.neighbor.musedive.core.command.OwnerPolicy
import gg.neighbor.musedive.core.command.PhoneDispatcher
import gg.neighbor.musedive.core.link.DefaultNetwork
import gg.neighbor.musedive.core.link.GadgetConnection
import gg.neighbor.musedive.core.link.GadgetTools
import gg.neighbor.musedive.core.link.LinkState
import gg.neighbor.musedive.cue.Notifications
import gg.neighbor.musedive.cue.WorkNotifier
import gg.neighbor.musedive.cue.TaskEnd
import gg.neighbor.musedive.museDive
import gg.neighbor.musedive.talk.TalkController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import gg.neighbor.musedive.a11y.shizuku.ShizukuBridge
import gg.neighbor.musedive.a11y.shizuku.ShizukuState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Holds the gadget link to the owner's Muse while the owner has pressed Start (DESIGN.md 12): the connection with
 * reconnection, the command dispatcher, the talk controller and the working/finished cues.
 */
class MuseLinkService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val app by lazy { museDive }
    private lateinit var work: WorkNotifier
    private lateinit var dispatcher: PhoneDispatcher
    lateinit var talk: TalkController
        private set
    @Volatile private var connection: GadgetConnection? = null
    private var portraitJob: Job? = null
    private var portraitVm = ""
    private var linkJob: Job? = null
    private var notificationJob: Job? = null
    private val defaultNetwork = DefaultNetwork()
    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (defaultNetwork.available(network.networkHandle)) connection?.networkChanged()
            else connection?.reconnectNow()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        work = WorkNotifier(this)
        dispatcher = PhoneDispatcher(
            phone = gg.neighbor.musedive.a11y.shizuku.ShizukuPhone(this, AccessibilityPhone(this)),
            clock = AndroidClock,
            owner = ::ownerPolicy,
            museConnected = { connection?.session?.isRegistered == true },
            upload = ::upload,
            listener = work,
            trace = app.status.trace,
            gate = app.actionGate,
            onHandoff = { work.stopped(TaskEnd.HANDOFF); app.prefs.setPaused(true) },
        )
        talk = TalkController(this, scope, { connection?.session }, { connection?.record?.nodeId }, work::replied)
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(network)
        // However the owner pauses (the Home switch, the notification, withdrawing consent), what runs stops at once.
        scope.launch {
            combine(app.prefs.policy, app.prefs.agreed) { policy, agreed -> policy.paused || !agreed }
                .distinctUntilChanged()
                .collect { paused ->
                    if (paused) {
                        dispatcher.requireResync()
                        dispatcher.stopAll()
                        work.stopped(TaskEnd.PAUSE)
                    }
                }
        }
        scope.launch {
            val active = combine(app.status.working, app.prefs.shizukuEnabled, ShizukuBridge.state, ShizukuBridge.taskConnection) { working, enabled, state, backend ->
                working && enabled && state == ShizukuState.READY && backend != null
            }
            combine(active, app.prefs.taskNoAnimation, app.prefs.taskNoKeyboard,
                gg.neighbor.musedive.a11y.PilotAccessibilityService.connected) { running, animations, keyboard, connected ->
                (running && animations) to (running && keyboard && connected)
            }.distinctUntilChanged().collect { (animations, keyboard) ->
                kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
                    runCatching { gg.neighbor.musedive.a11y.PilotAccessibilityService.current?.suppressKeyboard(keyboard) }
                }
                ShizukuBridge.setTaskBoost(this@MuseLinkService, app.prefs, animations)
            }
        }
        scope.launch {
            var wasConnected = gg.neighbor.musedive.a11y.PilotAccessibilityService.connected.value
            var lastRecoverMs = 0L
            gg.neighbor.musedive.a11y.PilotAccessibilityService.connected.collect { online ->
                if (wasConnected && !online && app.prefs.shouldRun && !app.prefs.policy.value.paused &&
                    !gg.neighbor.musedive.a11y.PilotAccessibilityService.stoppedByPayment) {
                    val now = android.os.SystemClock.uptimeMillis()
                    if (now - lastRecoverMs >= 30_000L) {
                        lastRecoverMs = now
                        val component = "$packageName/${gg.neighbor.musedive.a11y.PilotAccessibilityService::class.java.name}"
                        gg.neighbor.musedive.a11y.shizuku.ShizukuBridge.recoverAccessibility(this@MuseLinkService, app.prefs, component)
                    }
                }
                wasConnected = online
            }
        }
        scope.launch {
            while (isActive) {
                work.tick()
                delay(TICK_MS)
            }
        }
        instance = this
        running.value = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> app.prefs.setPaused(true).also { dispatcher.stopAll() }
            ACTION_RESUME -> app.prefs.setPaused(false)
            ACTION_STOP_WORK -> {
                dispatcher.stopAll()
                work.stopped()
            }
            ACTION_QUIT -> {
                work.stopped(TaskEnd.EXIT)
                app.prefs.shouldRun = false
                stopSelf()
            }
            else -> {
                if (!promote(intent?.getBooleanExtra(EXTRA_MIC, false) == true)) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                app.prefs.shouldRun = true
                followStatusInNotification()
                ensureLink()
                if (intent?.action == ACTION_TALK) talk.press()
            }
        }
        return START_STICKY
    }

    internal fun ownerTouched() {
        if (!app.status.working.value || app.prefs.policy.value.paused) return
        dispatcher.requireResync()
        work.stopped(TaskEnd.HANDOFF)
        app.prefs.setPaused(true)
        dispatcher.stopAll()
    }

    internal fun interruptTask(reason: TaskEnd) {
        work.stopped(reason)
        dispatcher.stopAll()
    }

    override fun onDestroy() {
        work.stopped(TaskEnd.INTERRUPTED)
        instance = null
        running.value = false
        micReady.value = false
        runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(network) }
        talk.shutdown()
        dispatcher.stopAll()
        scope.cancel()
        runCatching { gg.neighbor.musedive.a11y.PilotAccessibilityService.current?.suppressKeyboard(false) }
        ShizukuBridge.setTaskBoost(this, app.prefs, false)
        app.status.link.value = AppStatus.Link.Off
        getSystemService(NotificationManager::class.java).cancel(Notifications.ID_WORK)
        super.onDestroy()
    }

    /** Starts the link again with a newly imported pairing. */
    fun restartLink() {
        val old = linkJob
        linkJob = scope.launch {
            old?.cancelAndJoin()
            linkLoop()
        }
    }

    // Started only after startForeground: its notification would otherwise overwrite a newer one posted from here.
    private fun followStatusInNotification() {
        if (notificationJob != null) return
        notificationJob = scope.launch {
            combine(app.status.link, app.prefs.policy, app.status.talk) { link, policy, phase -> Triple(link, policy.paused, phase) }
                .collect { (link, paused, phase) ->
                    getSystemService(NotificationManager::class.java)
                        .notify(Notifications.ID_LINK, Notifications.link(this@MuseLinkService, link, paused, phase))
                }
        }
    }

    private fun ensureLink() {
        if (linkJob?.isActive == true) return
        linkJob = scope.launch { linkLoop() }
    }

    private suspend fun linkLoop() {
        while (true) {
            val record = app.pairing.load()
            if (record == null) {
                app.status.link.value = AppStatus.Link.NotPaired
                // Still "paired" after a failed load means the Keystore had a transient error: try again shortly.
                if (app.pairing.paired.value) delay(LOAD_RETRY_MS) else app.pairing.paired.first { it }
                continue
            }
            val current = GadgetConnection(
                record = record,
                http = OkHttpMuseHttp(),
                sockets = OkHttpSockets(),
                appVersion = BuildConfig.VERSION_NAME,
                onInvoke = { command, params ->
                    dispatcher.handlePaired(record.nodeId + "/" + record.preferredVmId, command, params)
                },
                onState = ::onLinkState,
                onRecordChanged = app.pairing::save,
            )
            connection = current
            try {
                current.run()
            } finally {
                connection = null
                portraitJob?.cancel()
                work.stopped(TaskEnd.LOST)
                dispatcher.museGone()
            }
            // Muse forgot this gadget, or its tokens can no longer be refreshed: the owner has to pair again.
            app.pairing.clear()
            app.status.link.value = AppStatus.Link.PairAgain
            app.pairing.paired.first { it }
        }
    }

    private fun onLinkState(state: LinkState) {
        portraitJob?.cancel()
        if (state is LinkState.Connecting) {
            portraitVm = state.sessionId
            connection?.record?.nodeId?.let { app.pairing.portrait.restoreMotion(it, portraitVm) }
        }
        if (state == LinkState.Connected) {
            val current = connection
            val session = current?.session
            if (current != null && session != null && portraitVm.isNotBlank()) {
                val store = app.pairing.portrait
                val binding = store.bind(current.record.nodeId, portraitVm)
                portraitJob = scope.launch(Dispatchers.IO) {
                    store.watch(binding, session) {
                        app.pairing.paired.value && !app.prefs.policy.value.paused &&
                            getSystemService(android.os.PowerManager::class.java).isInteractive
                    }
                }
            }
        }
        app.status.link.value = when (state) {
            LinkState.Connected -> AppStatus.Link.Ready
            is LinkState.Retrying -> AppStatus.Link.Retrying(state.reason)
            else -> AppStatus.Link.Connecting
        }
        if (state != LinkState.Connected) {
            work.stopped(TaskEnd.LOST)
            dispatcher.museGone()
        }
    }

    /**
     * What Muse may do now. Without the owner's consent it may do nothing. A release build also treats MuseDive
     * itself as blocked, so Muse cannot change these settings; debug builds keep their test screen in this package.
     */
    private fun ownerPolicy(): OwnerPolicy {
        val policy = app.prefs.policy.value
        val own = if (BuildConfig.DEBUG) emptySet() else setOf(packageName)
        return policy.copy(paused = policy.paused || !app.prefs.agreed.value, blockedPackages = policy.blockedPackages + own)
    }

    private suspend fun upload(jpeg: ByteArray): String? {
        val session = connection?.session ?: return null
        val path = GadgetTools.SCREEN_UPLOAD_PATH
        return if (session.uploadFile(path, jpeg, path.substringAfterLast('/'), "image/jpeg")) path else null
    }

    /**
     * Foreground with the microphone only when started from something the owner can see (Android lets a service
     * use the microphone only then); otherwise without it, and the next talk press goes through TalkActivity.
     */
    private fun promote(withMic: Boolean): Boolean {
        val notification = Notifications.link(this, app.status.link.value, app.prefs.policy.value.paused, app.status.talk.value)
        val micAllowed = withMic && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        return try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(Notifications.ID_LINK, notification)
            } else {
                val special = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                try {
                    startForeground(Notifications.ID_LINK, notification,
                        if (micAllowed) special or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else special)
                } catch (e: SecurityException) {
                    startForeground(Notifications.ID_LINK, notification, special)
                    return true
                }
            }
            if (micAllowed) micReady.value = true
            true
        } catch (e: IllegalStateException) {
            // Android 12+ refuses a foreground start from the background (e.g. a sticky restart).
            false
        }
    }

    companion object {
        const val ACTION_START = "gg.neighbor.musedive.START"
        const val ACTION_TALK = "gg.neighbor.musedive.TALK"
        const val ACTION_PAUSE = "gg.neighbor.musedive.PAUSE"
        const val ACTION_RESUME = "gg.neighbor.musedive.RESUME"
        const val ACTION_STOP_WORK = "gg.neighbor.musedive.STOP_WORK"
        const val ACTION_QUIT = "gg.neighbor.musedive.QUIT"
        private const val EXTRA_MIC = "microphone"
        private const val TICK_MS = 500L
        private const val LOAD_RETRY_MS = 5_000L

        val running = MutableStateFlow(false)
        /** The service runs as a microphone foreground service, so a talk press can record straight away. */
        val micReady = MutableStateFlow(false)
        @Volatile var instance: MuseLinkService? = null
            private set

        /** False when Android refuses a foreground start from the background (Android 12+). */
        fun start(context: Context, withMicrophone: Boolean, talk: Boolean = false): Boolean {
            val intent = Intent(context, MuseLinkService::class.java)
                .setAction(if (talk) ACTION_TALK else ACTION_START)
                .putExtra(EXTRA_MIC, withMicrophone)
            return runCatching { context.startForegroundService(intent) }.isSuccess
        }

        fun pendingAction(context: Context, action: String): PendingIntent = PendingIntent.getService(
            context, action.hashCode(), Intent(context, MuseLinkService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        fun quit(context: Context) {
            context.startService(Intent(context, MuseLinkService::class.java).setAction(ACTION_QUIT))
        }
    }
}
