// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.a11y

import android.content.Context
import android.graphics.Point as AndroidPoint
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Display
import gg.neighbor.musedive.core.command.Point

/**
 * The whole display (system bars included), in pixels and dp; Muse's coordinates are dp. Read from the
 * DisplayManager, which any context may use (a service has no window to ask WindowManager about).
 * Cached process-wide and invalidated immediately on [DisplayManager.DisplayListener] callbacks to avoid
 * repeated cross-process DisplayManager IPC during tree traversal and frame validation.
 */
class DisplayInfo(private val context: Context) {
    private val appContext = context.applicationContext ?: context

    fun rotation(): Int = snapshot().rotation

    fun density(): Float = snapshot().density

    fun sizePx(): AndroidPoint = snapshot().let { AndroidPoint(it.widthPx, it.heightPx) }

    fun sizeDp(): Point = snapshot().let { Point(it.widthPx / it.density.toDouble(), it.heightPx / it.density.toDouble()) }

    fun toPx(dp: Double): Float = (dp * density()).toFloat()

    private fun snapshot(): Snapshot = Cache.get(appContext)

    internal data class Snapshot(val widthPx: Int, val heightPx: Int, val density: Float, val rotation: Int)

    internal object Cache {
        @Volatile private var current: Snapshot? = null
        @Volatile private var registered = false

        fun invalidate() {
            current = null
        }

        fun get(context: Context): Snapshot {
            current?.let { return it }
            return synchronized(this) {
                current?.let { return it }
                ensureRegistered(context)
                read(context).also { if (registered) current = it }
            }
        }

        private fun ensureRegistered(context: Context) {
            if (registered) return
            val dm = context.getSystemService(DisplayManager::class.java) ?: return
            runCatching {
                dm.registerDisplayListener(object : DisplayManager.DisplayListener {
                    override fun onDisplayAdded(displayId: Int) {
                        if (displayId == Display.DEFAULT_DISPLAY) current = null
                    }

                    override fun onDisplayRemoved(displayId: Int) {
                        if (displayId == Display.DEFAULT_DISPLAY) current = null
                    }

                    override fun onDisplayChanged(displayId: Int) {
                        if (displayId == Display.DEFAULT_DISPLAY) current = null
                    }
                }, Handler(Looper.getMainLooper()))
                registered = true
            }
        }

        private fun read(context: Context): Snapshot {
            val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
            val m = DisplayMetrics()
            if (display != null) {
                @Suppress("DEPRECATION")
                display.getRealMetrics(m)
            }
            val density = m.density.takeIf { it > 0f } ?: context.resources.displayMetrics.density.coerceAtLeast(1f)
            return Snapshot(m.widthPixels, m.heightPixels, density, display?.rotation ?: -1)
        }
    }
}