// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.a11y

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import gg.neighbor.musedive.link.MuseLinkService
import gg.neighbor.musedive.cue.TaskEnd
import gg.neighbor.musedive.museDive
import gg.neighbor.musedive.talk.TalkActivity
import gg.neighbor.musedive.talk.TalkTrigger
import gg.neighbor.musedive.core.command.TransientMessages
import gg.neighbor.musedive.core.command.ScreenSafety

/**
 * MuseDive's hands and eyes on Android. It watches for payment windows, times the settle wait and handles gestures; reading and acting happen in [AccessibilityPhone] when a Muse command asks for it.
 */
class PilotAccessibilityService : AccessibilityService() {
    internal val messages = TransientMessages()

    private fun captureHint(event: AccessibilityEvent, pkg: String, toast: Boolean) {
        if (current !== this || pkg == SYSTEM_UI_PACKAGE || pkg == packageName || event.isPassword) return
        val app = museDive
        if (!app.status.working.value || !app.prefs.agreed.value) return
        val state = windowState ?: return
        val policy = app.prefs.policy.value
        if (state.activePackage != pkg || policy.paused || pkg in policy.blockedPackages ||
            policy.blocksAny(state.visiblePackages) || ScreenSafety.privateWindow(state.visiblePackages, pkg) ||
            pkg == currentImePackage()) return
        val text = if (toast) {
            if (event.className?.toString() != "android.widget.Toast" ||
                event.parcelableData is android.app.Notification) return
            event.text.singleOrNull()?.toString()
        } else {
            if (event.windowId != state.activeWindowId ||
                event.contentChangeTypes and AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT == 0) return
            val node = event.source ?: return
            try {
                if (node.liveRegion == android.view.View.ACCESSIBILITY_LIVE_REGION_NONE || node.isEditable ||
                    node.isPassword || !node.isVisibleToUser || node.packageName?.toString() != pkg) return
                node.text?.toString()
            } finally {
                node.recycle()
            }
        }
        if (text != null) messages.add(pkg, text, event.eventTime)
    }

    internal data class WindowState(
        val activePackage: String?,
        val activeWindowId: Int,
        val visiblePackages: Set<String>,
        val capturedAtMs: Long,
    )

    // Suppress only predicted synthetic starts. Physical outside-downs use the overlay independently.
    @Volatile internal var expectedGestureStarts = 0
    @Volatile internal var gestureDeadline = 0L
    internal fun expectGesture(count: Int = 1) {
        gestureDeadline = SystemClock.uptimeMillis() + if (count > 1) 300 else 120
        expectedGestureStarts = count
    }
    internal fun externalTouch() {
        touchEpoch++
        if (museDive.status.working.value && !museDive.prefs.policy.value.paused) {
            MuseLinkService.instance?.ownerTouched()
            android.widget.Toast.makeText(this, gg.neighbor.musedive.R.string.end_handoff, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    @Volatile var touchEpoch = 0L
        private set
    @Volatile var inputEpoch = 0L
        private set
    val cursor = MuseCursor(this)
    internal val edgeLight by lazy { EdgeLight(this) }
    internal var companionFace: MuseCompanion? = null
        private set
    internal val changes = kotlinx.coroutines.flow.MutableStateFlow(0L)
    @Volatile var lastEventMs: Long = 0
        private set
    @Volatile private var windowState: WindowState? = null
    @Volatile private var cachedImePackage: String? = null
    private val totalEvents = AtomicLong(0L)
    private val ignoredEvents = AtomicLong(0L)
    private val systemUiEvents = AtomicLong(0L)
    private val eventCounts = ConcurrentHashMap<String, AtomicLong>()

    internal fun eventMetricsSnapshot(): Map<String, Long> = mapOf(
        "total" to totalEvents.get(),
        "ignored" to ignoredEvents.get(),
        "systemui" to systemUiEvents.get(),
    )

    internal fun eventCountsByPackage(): Map<String, Long> =
        eventCounts.entries.associate { it.key to it.value.get() }

    internal fun resetEventMetrics() {
        totalEvents.set(0L)
        ignoredEvents.set(0L)
        systemUiEvents.set(0L)
        eventCounts.clear()
    }

    private fun currentImePackage(): String? = cachedImePackage ?: runCatching {
        Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.substringBefore('/')
            ?.takeIf { it.isNotBlank() }
    }.getOrNull()?.also { cachedImePackage = it }

    private data class WindowHint(val id: Int, val pkg: String, val at: Long)
    @Volatile private var windowHint: WindowHint? = null

    internal fun foregroundMatches(pkg: String): Boolean {
        cachedWindowState().activePackage?.let { return it == pkg }
        // Some Settings panels expose a window event but no readable accessibility root.
        val hint = windowHint ?: return false
        if (hint.pkg != pkg || SystemClock.uptimeMillis() - hint.at !in 0L..8_000L) return false
        return windows.any { it.id == hint.id && it.isActive && it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
    }

    internal fun cachedWindowState(): WindowState {
        val now = SystemClock.uptimeMillis()
        windowState?.takeIf { now - it.capturedAtMs in 0L..WINDOW_CACHE_TTL_MS }?.let { return it }
        return freshWindowState()
    }

    internal fun freshWindowState(): WindowState {
        val visible = mutableSetOf<String>()
        var activePkg: String? = null
        var activeWin = -1
        for (w in runCatching { windows }.getOrDefault(emptyList())) {
            if (w.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY ||
                w.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue
            val pkg = w.root?.packageName?.toString()
            if (pkg != null) visible += pkg
            if (w.isActive) {
                activePkg = pkg
                activeWin = w.id
            }
        }
        if (activeWin < 0 || activePkg == null) {
            val root = runCatching { rootInActiveWindow }.getOrNull()
            if (root != null) {
                if (activeWin < 0) activeWin = root.windowId
                if (activePkg == null) activePkg = root.packageName?.toString()
            }
        }
        if (activePkg != null) visible += activePkg
        return WindowState(activePkg, activeWin, visible, SystemClock.uptimeMillis()).also { windowState = it }
    }

    internal fun updateWindowState(activePackage: String?, activeWindowId: Int, visiblePackages: Set<String>) {
        windowState = WindowState(activePackage, activeWindowId, visiblePackages, SystemClock.uptimeMillis())
    }

    private var previousKeyboardMode: Int? = null

    internal fun suppressKeyboard(hide: Boolean) {
        val controller = softKeyboardController
        if (hide && previousKeyboardMode == null) {
            val old = controller.showMode
            if (old != SHOW_MODE_HIDDEN && controller.setShowMode(SHOW_MODE_HIDDEN)) previousKeyboardMode = old
        } else if (!hide) {
            val old = previousKeyboardMode ?: return
            if (controller.showMode != SHOW_MODE_HIDDEN || controller.setShowMode(old)) previousKeyboardMode = null
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        PaymentStop.dismiss(this)
        windowState = null
        current = this
        stoppedByPayment = false
        connected.value = true
        companionFace?.stop()
        companionFace = MuseCompanion(this).also { it.start() }
        lastEventMs = SystemClock.uptimeMillis()
        // Accessibility services are started by the system after a reboot and may start the link from the background.
        val prefs = museDive.prefs
        if (prefs.agreed.value && prefs.shouldRun && !MuseLinkService.running.value && !MuseLinkService.start(this, withMicrophone = false)) {
            // Android refused the background start: an accessibility service may open an activity, and the
            // invisible TalkActivity starts the link from the foreground.
            runCatching {
                startActivity(TalkTrigger.intent(this).putExtra(TalkActivity.EXTRA_START_ONLY, true))
            }
        }
    }

    override fun onKeyEvent(event: android.view.KeyEvent): Boolean {
        companionFace?.handleKey(event)
        return false // Preserve system volume handling.
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val type = event?.eventType ?: return
        val pkg = event.packageName?.toString()
        if (type == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
            if (pkg != null && event.className?.toString() == "android.widget.Toast") captureHint(event, pkg, true)
            return
        }
        if (pkg != null && type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) captureHint(event, pkg, false)
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && event.windowId >= 0 && pkg != null) {
            windowHint = WindowHint(event.windowId, pkg, event.eventTime)
        }
        totalEvents.incrementAndGet()
        if (pkg != null) eventCounts.computeIfAbsent(pkg) { AtomicLong(0L) }.incrementAndGet()
        val isSystemUi = pkg == SYSTEM_UI_PACKAGE
        if (isSystemUi) systemUiEvents.incrementAndGet()
        if (type == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START) {
            if (expectedGestureStarts > 0 && SystemClock.uptimeMillis() <= gestureDeadline) expectedGestureStarts--
            else externalTouch()
        }
        if (type == AccessibilityEvent.TYPE_VIEW_FOCUSED ||
            type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) inputEpoch++
        val isWindowTransition = type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            type == AccessibilityEvent.TYPE_WINDOWS_CHANGED
        val priorState = windowState
        if (isWindowTransition) {
            windowState = null
            cachedImePackage = null
        }
        val isSelf = pkg == packageName
        val isImeNoise = !isWindowTransition && pkg != null && pkg == currentImePackage()
        val isSystemUiNoise = isSystemUi && !isWindowTransition
        val isUnrelatedBackground = !isWindowTransition && pkg != null &&
            priorState != null && priorState.visiblePackages.isNotEmpty() && pkg !in priorState.visiblePackages
        if (isSelf || isImeNoise || isSystemUiNoise || isUnrelatedBackground) {
            ignoredEvents.incrementAndGet()
        } else {
            val now = SystemClock.uptimeMillis()
            lastEventMs = now
            changes.value = now
        }
        if (current !== this || !PaymentStop.matches(type, event.packageName, event.className)) return
        // Preserve shouldRun so the owner can restart the link by re-enabling accessibility.
        MuseLinkService.instance?.interruptTask(TaskEnd.PAYMENT)
        stoppedByPayment = true
        disableSelf()
        clear()
        stopService(Intent(this, MuseLinkService::class.java))
        runCatching { PaymentStop.remind(this) }
    }

    override fun onInterrupt() {
        edgeLight.clear()
        cursor.clear()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        clear()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clear()
        super.onDestroy()
    }

    private fun clear() {
        messages.clear()
        runCatching { suppressKeyboard(false) }
        windowState = null
        edgeLight.clear()
        companionFace?.stop()
        companionFace = null
        cursor.clear()
        if (current === this) {
            MuseLinkService.instance?.interruptTask(TaskEnd.ACCESS)
            current = null
            connected.value = false
        }
    }

    companion object {
        private const val WINDOW_CACHE_TTL_MS = 500L
        private const val SYSTEM_UI_PACKAGE = "com.android.systemui"
        internal val connected = kotlinx.coroutines.flow.MutableStateFlow(false)
        @Volatile internal var stoppedByPayment = false
        /** The connected service, or null while the owner has it turned off. */
        @Volatile var current: PilotAccessibilityService? = null
            private set
    }
}
