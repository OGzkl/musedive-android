// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.a11y

import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import gg.neighbor.musedive.link.MuseLinkService
import gg.neighbor.musedive.museDive
import gg.neighbor.musedive.talk.TalkActivity
import gg.neighbor.musedive.talk.TalkTrigger

/**
 * MuseDive's hands and eyes on Android. It watches for payment windows, times the settle wait and answers the
 * accessibility button; reading and acting happen in [AccessibilityPhone] when a Muse command asks for it.
 */
class PilotAccessibilityService : AccessibilityService() {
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

    private val buttonCallback = object : AccessibilityButtonController.AccessibilityButtonCallback() {
        override fun onClicked(controller: AccessibilityButtonController) {
            TalkTrigger.press(this@PilotAccessibilityService)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        PaymentStop.dismiss(this)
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
        if (event?.eventType == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START) touchEpoch++
        if (event?.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED ||
            event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) inputEpoch++
        lastEventMs = SystemClock.uptimeMillis()
        if (event != null && event.packageName?.toString() != packageName) changes.value = lastEventMs
        if (current !== this || event == null || !PaymentStop.matches(event.eventType, event.packageName)) return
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
        internal val connected = kotlinx.coroutines.flow.MutableStateFlow(false)
        /** The connected service, or null while the owner has it turned off. */
        @Volatile var current: PilotAccessibilityService? = null
            private set
    }
}
