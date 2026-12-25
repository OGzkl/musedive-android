// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.a11y

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Build
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import gg.neighbor.musedive.core.command.TapKind
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import gg.neighbor.musedive.museDive

/** Touches through `dispatchGesture`, or a node's own click action when the label's node takes one. */
class GestureDriver(
    private val service: PilotAccessibilityService,
    private val display: DisplayInfo,
    private val cursor: MuseCursor? = service.cursor,
) {
    /** Returns `click_action` or `gesture`, or null when neither went out. */
    suspend fun tap(xDp: Double, yDp: Double, kind: TapKind, node: AccessibilityNodeInfo?): String? {
        val x = display.toPx(xDp)
        val y = display.toPx(yDp)
        fun indicate() {
            val second = if (kind is TapKind.Double) TAP_MS + DOUBLE_GAP_MS else 0L
            cursor?.tap(x, y, (kind as? TapKind.Long)?.ms?.toLong() ?: (second + TAP_MS), second)
        }
        if (node != null && kind !is TapKind.Double) {
            // A node action targets the app directly. No synthetic touch can land on the avatar.
            val app = service.museDive
            val epoch = app.actionGate.generation
            if (withContext(Dispatchers.Main.immediate) {
                    service.companionFace?.ownerTouching == true || app.prefs.policy.value.paused ||
                        epoch != app.actionGate.generation
                }) return null
            val action = if (kind is TapKind.Long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
            clickableAncestor(node, x.toInt(), y.toInt(), action)?.let {
                if (it.performAction(action)) {
                    indicate()
                    return "click_action"
                }
            }
        }
        val gesture = GestureDescription.Builder()
        when (kind) {
            TapKind.Single -> gesture.addStroke(stroke(x, y, x, y, 0, TAP_MS))
            TapKind.Double -> {
                gesture.addStroke(stroke(x, y, x, y, 0, TAP_MS))
                gesture.addStroke(stroke(x, y, x, y, TAP_MS + DOUBLE_GAP_MS, TAP_MS))
            }
            is TapKind.Long -> gesture.addStroke(stroke(x, y, x, y, 0, kind.ms.toLong()))
        }
        return if (guarded(x, y, x, y, gesture.build(), ::indicate)) "gesture" else null
    }

    suspend fun swipe(fromX: Double, fromY: Double, toX: Double, toY: Double, durationMs: Long, fling: Boolean = false): Boolean {
        val x = display.toPx(fromX)
        val y = display.toPx(fromY)
        val endX = display.toPx(toX)
        val endY = display.toPx(toY)
        val moveMs = durationMs.coerceAtLeast(1)
        if (!fling && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && (x != endX || y != endY)) {
            val movePath = Path().apply {
                moveTo(x, y)
                lineTo(endX, endY)
            }
            val moveStroke = GestureDescription.StrokeDescription(movePath, 0, moveMs, true)
            val movedOk = guarded(x, y, endX, endY, GestureDescription.Builder().addStroke(moveStroke).build()) {
                cursor?.swipe(x, y, endX, endY, moveMs + SWIPE_DWELL_MS)
            }
            if (!movedOk) return false
            val holdPath = Path().apply {
                moveTo(endX, endY)
                lineTo(endX, endY)
            }
            val holdStroke = moveStroke.continueStroke(holdPath, 0, SWIPE_DWELL_MS, false)
            return withContext(Dispatchers.Main.immediate) {
                dispatch(GestureDescription.Builder().addStroke(holdStroke).build()) {}
            }
        }
        val stroke = stroke(x, y, endX, endY, 0, moveMs)
        return guarded(x, y, endX, endY, GestureDescription.Builder().addStroke(stroke).build()) {
            cursor?.swipe(x, y, endX, endY, moveMs)
        }
    }

    private fun stroke(x1: Float, y1: Float, x2: Float, y2: Float, start: Long, duration: Long): GestureDescription.StrokeDescription {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        return GestureDescription.StrokeDescription(path, start, duration.coerceAtLeast(1))
    }

    /** The node itself or the nearest ancestor that takes [action] and still covers the point. */
    private fun clickableAncestor(node: AccessibilityNodeInfo, x: Int, y: Int, action: Int): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth++ < MAX_DEPTH) {
            val takes = current.actionList.any { it.id == action }
            if (takes) {
                val box = Rect().also(current::getBoundsInScreen)
                return if (box.contains(x, y)) current else null
            }
            current = current.parent
        }
        return null
    }

    private suspend fun guarded(x: Float, y: Float, endX: Float, endY: Float,
        gesture: GestureDescription, accepted: () -> Unit): Boolean {
        val app = service.museDive
        val epoch = app.actionGate.generation
        return withContext(Dispatchers.Main.immediate) {
            if (service.companionFace?.makeRoom(x, y, endX, endY) == false ||
                app.prefs.policy.value.paused || epoch != app.actionGate.generation) return@withContext false
            dispatch(gesture, accepted)
        }
    }

    private suspend fun dispatch(gesture: GestureDescription, accepted: () -> Unit): Boolean = suspendCancellableCoroutine { cont ->
        if (!cont.isActive) return@suspendCancellableCoroutine
        val callback = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                service.expectedGestureStarts = 0
                if (cont.isActive) cont.resume(true)
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                service.expectedGestureStarts = 0
                if (cont.isActive) cont.resume(false)
            }
        }
        if (service.dispatchGesture(gesture, callback, null)) {
            service.expectGesture(gesture.strokeCount)
            accepted()
        } else if (cont.isActive) cont.resume(false)
    }

    private companion object {
        /** A short press reads as a tap everywhere; under ~30 ms some views miss it. */
        const val TAP_MS = 50L
        const val DOUBLE_GAP_MS = 100L
        /** Stationary hold (> AOSP VelocityTracker 40 ms cutoff) before lift to prevent OverScroller fling coast. */
        const val SWIPE_DWELL_MS = 45L
        const val MAX_DEPTH = 12
    }
}
