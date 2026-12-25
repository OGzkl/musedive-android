// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.a11y

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.Build
import android.view.Display
import androidx.annotation.RequiresApi
import gg.neighbor.musedive.core.command.Screenshot
import java.io.ByteArrayOutputStream
import gg.neighbor.musedive.core.command.ShotRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine

/** Screenshots through the accessibility service (Android 11+), as a JPEG whose longest side is capped. */
class Screenshotter(private val service: AccessibilityService) {
    private val vision by lazy { NativeVision(service) }
    private val executor = Dispatchers.Default.asExecutor()

    suspend fun jpeg(request: ShotRequest): Screenshot {
        var attempts = 1
        if (!request.valid()) return Screenshot.Unavailable("screen_changed")
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return Screenshot.Unavailable("api_level")
        var shot = take()
        // The system allows about three screenshots a second.
        if (shot is Shot.Failed && shot.code == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
            delay(RETRY_MS)
            if (!request.valid()) return Screenshot.Unavailable("screen_changed")
            attempts++
            shot = take()
        }
        return when (shot) {
            is Shot.Taken -> process(shot.bitmap, request, attempts)
            is Shot.Failed -> Screenshot.Unavailable(reason(shot.code))
        }
    }

    private suspend fun process(image: Bitmap, request: ShotRequest, attempts: Int): Screenshot {
        try {
            val v = request.vision
            if (v != null) {
                val error = vision.analyze(image, v, request.valid)
                if (error != null) return Screenshot.Unavailable(error)
                if (!request.valid()) return Screenshot.Unavailable("screen_changed")
                if (!v.encode) return Screenshot.Local(image.width, image.height, attempts)
            }
            return FrameEncoder.encode(image, request, attempts)
        } finally {
            if (!image.isRecycled) image.recycle()
        }
    }

    private sealed class Shot {
        class Taken(val bitmap: Bitmap) : Shot()
        class Failed(val code: Int) : Shot()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun take(): Shot = suspendCancellableCoroutine { cont ->
        service.takeScreenshot(Display.DEFAULT_DISPLAY, executor, object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                val buffer = result.hardwareBuffer
                val software = try {
                    if (!cont.isActive) return
                    val hardware = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                    try { hardware?.copy(Bitmap.Config.ARGB_8888, false) } finally { hardware?.recycle() }
                } catch (_: RuntimeException) {
                    null
                } finally {
                    buffer.close()
                }
                val value: Shot = if (software != null) Shot.Taken(software) else Shot.Failed(-1)
                cont.resume(value) { _, lost, _ -> (lost as? Shot.Taken)?.bitmap?.recycle() }
            }

            override fun onFailure(errorCode: Int) {
                if (cont.isActive) cont.resume(Shot.Failed(errorCode))
            }
        })
    }

    private fun reason(code: Int): String = when (code) {
        AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "rate_limited"
        SECURE_WINDOW -> "secure_window"
        else -> "failed"
    }

    private companion object {
        const val RETRY_MS = 400L
        /** Android 14 refuses capture of a FLAG_SECURE window. */
        const val SECURE_WINDOW = 6
    }
}

internal object FrameEncoder {
    suspend fun encode(bitmap: Bitmap, request: ShotRequest, attempts: Int): Screenshot {
        var scaled = bitmap
        var side = 0
        val context = currentCoroutineContext()
        return try {
            val out = ByteArrayOutputStream()
            request.fit(attempts) { maxSide, quality ->
                context.ensureActive()
                if (side != maxSide) {
                    if (scaled !== bitmap) scaled.recycle()
                    val ratio = minOf(1.0, maxSide.toDouble() / maxOf(bitmap.width, bitmap.height))
                    scaled = if (ratio == 1.0) bitmap else Bitmap.createScaledBitmap(bitmap,
                        (bitmap.width * ratio).toInt().coerceAtLeast(1),
                        (bitmap.height * ratio).toInt().coerceAtLeast(1), true)
                    side = maxSide
                }
                out.reset()
                if (!scaled.compress(Bitmap.CompressFormat.JPEG, (quality * 100).toInt().coerceIn(1, 100), out))
                    Screenshot.Unavailable("encode_failed")
                else Screenshot.Jpeg(out.toByteArray(), scaled.width, scaled.height)
            }
        } finally {
            if (scaled !== bitmap) scaled.recycle()
            bitmap.recycle()
        }
    }

}
