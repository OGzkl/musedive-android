// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.a11y

import android.content.Context
import android.graphics.Point as AndroidPoint
import android.hardware.display.DisplayManager
import android.util.DisplayMetrics
import android.view.Display
import gg.neighbor.musedive.core.command.Point

/**
 * The whole display (system bars included), in pixels and dp; Muse's coordinates are dp. Read from the
 * DisplayManager, which any context may use (a service has no window to ask WindowManager about).
 */
class DisplayInfo(private val context: Context) {
    fun rotation(): Int = context.getSystemService(DisplayManager::class.java)
        .getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: -1

    fun density(): Float = metrics().density

    fun sizePx(): AndroidPoint = metrics().let { AndroidPoint(it.widthPixels, it.heightPixels) }

    fun sizeDp(): Point {
        val m = metrics()
        return Point(m.widthPixels / m.density.toDouble(), m.heightPixels / m.density.toDouble())
    }

    fun toPx(dp: Double): Float = (dp * density()).toFloat()

    private fun metrics(): DisplayMetrics {
        val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        return DisplayMetrics().also {
            @Suppress("DEPRECATION")
            display.getRealMetrics(it)
        }
    }
}
