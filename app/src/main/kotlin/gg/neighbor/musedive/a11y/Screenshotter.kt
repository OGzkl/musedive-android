// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.a11y

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.HardwareRenderer
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RenderNode
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.os.Build
import android.os.SystemClock
import android.view.Display
import androidx.annotation.RequiresApi
import gg.neighbor.musedive.core.command.Screenshot
import gg.neighbor.musedive.core.command.ShotRequest
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine

/** Screenshots through the accessibility service (Android 11+), targeting the 540 px short-side sweet spot. */
class Screenshotter(private val service: AccessibilityService) {
    private val vision by lazy { NativeVision(service) }
    private val executor = Dispatchers.Default.asExecutor()
    @Volatile private var lastShotUptimeMs = 0L

    suspend fun jpeg(request: ShotRequest): Screenshot = kotlinx.coroutines.coroutineScope {
        if (request.vision?.ocr == true && request.valid() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            launch(Dispatchers.Default) { vision.prepareOcr() }
        capture(request)
    }

    private suspend fun capture(request: ShotRequest): Screenshot {
        var attempts = 1
        if (!request.valid()) return Screenshot.Unavailable("screen_changed")
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return Screenshot.Unavailable("api_level")
        // Respect Android's 333 ms takeScreenshot rate limit proactively instead of failing and sleeping 400 ms.
        val waitMs = MIN_INTERVAL_MS - (SystemClock.uptimeMillis() - lastShotUptimeMs)
        if (lastShotUptimeMs > 0L && waitMs > 0L) {
            delay(waitMs)
            if (!request.valid()) return Screenshot.Unavailable("screen_changed")
        }
        val gpuDownscale = request.vision == null && request.crop == null
        var shot = take(gpuDownscale)
        // Fallback retry if another call or OS jitter still triggered rate limiting.
        if (shot is Shot.Failed && shot.code == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
            val retryWait = (MIN_INTERVAL_MS - (SystemClock.uptimeMillis() - lastShotUptimeMs)).coerceIn(80L, RETRY_MS)
            delay(retryWait)
            if (!request.valid()) return Screenshot.Unavailable("screen_changed")
            attempts++
            shot = take(gpuDownscale)
        }
        return when (shot) {
            is Shot.Taken -> process(shot.bitmap, request, attempts)
            is Shot.Failed -> Screenshot.Unavailable(reason(shot.code))
        }
    }

    private suspend fun process(image: Bitmap, request: ShotRequest, attempts: Int): Screenshot {
        var owned = true
        try {
            if (request.crop != null) {
                val roi = gg.neighbor.musedive.core.command.OcrRegion.parse(request.crop, image.width, image.height)
                    ?: return Screenshot.Unavailable("invalid_region")
                val width = roi.right - roi.left
                val height = roi.bottom - roi.top
                val density = DisplayInfo(service).density().toDouble()
                request.cropDp = gg.neighbor.musedive.core.command.ScreenItem("", roi.left / density,
                    roi.top / density, roi.right / density, roi.bottom / density)
                val cropped = Bitmap.createBitmap(image, roi.left, roi.top, width, height)
                if (cropped === image) owned = false
                return FrameEncoder.encode(cropped, request, attempts)
            }
            val v = request.vision
            if (v != null) {
                val error = vision.analyze(image, v, request.valid, takeOwnership = !v.encode) { owned = false }
                if (error != null) return Screenshot.Unavailable(error)
                if (!request.valid()) return Screenshot.Unavailable("screen_changed")
                if (!v.encode) return Screenshot.Local(v.width, v.height, attempts)
            }
            owned = false
            return FrameEncoder.encode(image, request, attempts)
        } finally {
            if (owned && !image.isRecycled) image.recycle()
        }
    }

    private sealed class Shot {
        class Taken(val bitmap: Bitmap) : Shot()
        class Failed(val code: Int) : Shot()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun take(gpuDownscale: Boolean): Shot = suspendCancellableCoroutine { cont ->
        service.takeScreenshot(Display.DEFAULT_DISPLAY, executor, object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                lastShotUptimeMs = SystemClock.uptimeMillis()
                val buffer = result.hardwareBuffer
                val software = try {
                    if (!cont.isActive) return
                    val hardware = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                    try {
                        if (hardware == null) null
                        else (if (gpuDownscale) downscaleOnGpu(hardware, buffer) else null)
                            ?: hardware.copy(Bitmap.Config.ARGB_8888, false)
                    } finally {
                        hardware?.recycle()
                    }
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

    /**
     * Downscales the hardware buffer to the 540 px short-side target directly on the GPU via [HardwareRenderer]
     * before CPU readback, cutting UBWC detiling + DDR readback traffic by ~4x-9x on FHD+/QHD+ displays.
     * Falls back cleanly to standard software copy if the device driver declines offscreen rendering.
     */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun downscaleOnGpu(hardware: Bitmap, buffer: HardwareBuffer): Bitmap? {
        val srcW = buffer.width
        val srcH = buffer.height
        val (dstW, dstH) = FrameEncoder.targetSize(srcW, srcH, ShotRequest.CAPTURE_SIDE)
        if (dstW >= srcW && dstH >= srcH) return null
        return runCatching {
            val reader = ImageReader.newInstance(dstW, dstH, PixelFormat.RGBA_8888, 2)
            val renderer = HardwareRenderer()
            val node = RenderNode("MuseHandDownscale")
            try {
                node.setPosition(0, 0, dstW, dstH)
                val canvas = node.beginRecording(dstW, dstH)
                val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                canvas.drawBitmap(hardware, null, Rect(0, 0, dstW, dstH), paint)
                node.endRecording()
                renderer.setSurface(reader.surface)
                renderer.setContentRoot(node)
                renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()
                val image = reader.acquireLatestImage() ?: return@runCatching null
                try {
                    val plane = image.planes[0]
                    val pixelStride = plane.pixelStride
                    val rowStride = plane.rowStride
                    val rowPadding = rowStride - pixelStride * dstW
                    val out = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
                    val srcBuf = plane.buffer
                    srcBuf.rewind()
                    if (rowPadding == 0) {
                        out.copyPixelsFromBuffer(srcBuf)
                    } else {
                        val packed = ByteBuffer.allocateDirect(dstW * dstH * 4)
                        val rowBytes = ByteArray(dstW * 4)
                        for (y in 0 until dstH) {
                            srcBuf.position(y * rowStride)
                            srcBuf.get(rowBytes, 0, dstW * 4)
                            packed.put(rowBytes)
                        }
                        packed.rewind()
                        out.copyPixelsFromBuffer(packed)
                    }
                    out
                } finally {
                    image.close()
                }
            } finally {
                renderer.destroy()
                reader.close()
            }
        }.getOrNull()
    }

    private fun reason(code: Int): String = when (code) {
        AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "rate_limited"
        SECURE_WINDOW -> "secure_window"
        else -> "failed"
    }

    private companion object {
        const val MIN_INTERVAL_MS = 340L
        const val RETRY_MS = 350L
        /** Android 14 refuses capture of a FLAG_SECURE window. */
        const val SECURE_WINDOW = 6
    }
}

internal object FrameEncoder {
    fun targetSize(width: Int, height: Int, maxSide: Int): Pair<Int, Int> {
        val shortCap = maxSide.toDouble() * ShotRequest.TARGET_SHORT_SIDE / ShotRequest.CAPTURE_SIDE
        val ratio = minOf(
            1.0,
            maxSide.toDouble() / maxOf(width, height),
            shortCap / minOf(width, height),
        )
        if (ratio >= 1.0) return width to height
        return (width * ratio).toInt().coerceAtLeast(1) to (height * ratio).toInt().coerceAtLeast(1)
    }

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
                    val (w, h) = if (request.crop == null) targetSize(bitmap.width, bitmap.height, maxSide)
                    else {
                        val scale = minOf(1.0, minOf(1080, maxSide).toDouble() / maxOf(bitmap.width, bitmap.height))
                        (bitmap.width * scale).toInt().coerceAtLeast(1) to (bitmap.height * scale).toInt().coerceAtLeast(1)
                    }
                    scaled = if (w == bitmap.width && h == bitmap.height) bitmap
                    else Bitmap.createScaledBitmap(bitmap, w, h, true)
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
