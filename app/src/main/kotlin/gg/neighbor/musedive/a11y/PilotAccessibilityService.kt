// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.a11y

import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import gg.neighbor.musedive.link.MuseLinkService
import gg.neighbor.musedive.museDive
import gg.neighbor.musedive.talk.TalkActivity
import gg.neighbor.musedive.talk.TalkTrigger

/**
 * MuseDive's hands and eyes on Android. It watches for payment windows, times the settle wait and answers the
 * accessibility button; reading and acting happen in [AccessibilityPhone] when a Muse command asks for it.
 */
class PilotAccessibilityService : AccessibilityService() {
    internal data class WindowState(
        val activePackage: String?,
        val activeWindowId: Int,
        val visiblePackages: Set<String>,
        val capturedAtMs: Long,
    )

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

    private val buttonCallback = object : AccessibilityButtonController.AccessibilityButtonCallback() {
        override fun onClicked(controller: AccessibilityButtonController) {
            TalkTrigger.press(this@PilotAccessibilityService)
        }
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
        connected.value = true
        companionFace?.stop()
        companionFace = MuseCompanion(this).also { it.start() }
        lastEventMs = SystemClock.uptimeMillis()
        accessibilityButtonController.registerAccessibilityButtonCallback(buttonCallback)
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
        if (type == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START) touchEpoch++
        if (type == AccessibilityEvent.TYPE_VIEW_FOCUSED ||
            type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) inputEpoch++
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            type == AccessibilityEvent.TYPE_WINDOWS_CHANGED) windowState = null
        val isSelf = event.packageName?.toString() == packageName
        if (!isSelf) {
            val now = SystemClock.uptimeMillis()
            lastEventMs = now
            changes.value = now
        }
        if (current !== this || !PaymentStop.matches(type, event.packageName, event.className)) return
        // Preserve shouldRun so the owner can restart the link by re-enabling accessibility.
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
        runCatching { suppressKeyboard(false) }
        windowState = null
        edgeLight.clear()
        companionFace?.stop()
        companionFace = null
        cursor.clear()
        runCatching { accessibilityButtonController.unregisterAccessibilityButtonCallback(buttonCallback) }
        if (current === this) {
            current = null
            connected.value = false
        }
    }

    companion object {
        private const val WINDOW_CACHE_TTL_MS = 500L
        internal val connected = kotlinx.coroutines.flow.MutableStateFlow(false)
        /** The connected service, or null while the owner has it turned off. */
        @Volatile var current: PilotAccessibilityService? = null
            private set
    }
}