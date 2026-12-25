package gg.neighbor.musedive.a11y

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.os.*
import gg.neighbor.musedive.core.command.*
import java.io.DataInputStream
import java.security.MessageDigest
import java.nio.ByteBuffer

internal class NativeVision(private val context: Context) {
    private val model by lazy { context.assets.open("ui-glyphs.bin").buffered().use { GlyphModel(DataInputStream(it)) } }
    private val handler = Handler(Looper.getMainLooper())
    private class Cached(val scope: String, val region: OcrRegion, val hash: ByteArray,
        val lines: List<ScreenItem>, val time: Long)
    @Volatile private var recent: Cached? = null
    private val purge = Runnable { recent = null }
    private fun constrained(): Boolean {
        val power = context.getSystemService(PowerManager::class.java)
        val memory = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
        return memory.lowMemory || power.isPowerSaveMode || !power.isInteractive ||
            (Build.VERSION.SDK_INT >= 29 && power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE)
    }

    suspend fun analyze(image: Bitmap, v: VisionRequest, valid: () -> Boolean): String? {
        val start = SystemClock.elapsedRealtime()
        v.width = image.width
        v.height = image.height
        if (!valid()) return "screen_changed"
        v.reduced = constrained()
        if (v.inspect) {
            v.grid = grid(image)
            if (!v.reduced && v.targets.isNotEmpty()) v.icons = model.candidates(image, v)
        }
        if (v.ocr) {
            val region = OcrRegion.parse(v.region, image.width, image.height) ?: return "invalid_ocr_region"
            if (v.reduced && (region.right - region.left).toLong() * (region.bottom - region.top) > 480000)
                return "power_or_memory_limit"
            val digest = fingerprint(image, region)
            val hit = recent?.takeIf { it.scope == v.scope && it.region == region &&
                start - it.time in 0..3000 && digest.contentEquals(it.hash) }
            if (!valid()) return "screen_changed"
            v.reused = hit != null
            val lines = hit?.lines ?: LocalOcr.native(image, region)
            if (!valid()) return "screen_changed"
            if (lines != null && ScreenItems.protected(lines)) {
                recent = null
                return "protected_content"
            }
            v.lines = lines
            if (hit == null && !v.reduced && lines != null) {
                recent = Cached(v.scope, region, digest, lines, SystemClock.elapsedRealtime())
                handler.removeCallbacks(purge)
                handler.postDelayed(purge, 3000)
            }
        }
        v.elapsed = SystemClock.elapsedRealtime() - start
        return null
    }

    companion object {
        fun fingerprint(image: Bitmap, region: OcrRegion): ByteArray {
            val sha = MessageDigest.getInstance("SHA-256")
            val width = region.right - region.left
            val strip = IntArray(width * 32)
            val bytes = ByteBuffer.allocate(strip.size * 4).order(java.nio.ByteOrder.nativeOrder())
            val ints = bytes.asIntBuffer()
            for (y in region.top until region.bottom step 32) {
                val height = minOf(32, region.bottom - y)
                image.getPixels(strip, 0, width, region.left, y, width, height)
                ints.clear()
                ints.put(strip, 0, width * height)
                sha.update(bytes.array(), 0, width * height * 4)
            }
            return sha.digest()
        }

        fun grid(image: Bitmap): IntArray {
            val small = Bitmap.createScaledBitmap(image, 64, 96, true)
            val data = IntArray(64 * 96)
            small.getPixels(data, 0, 64, 0, 0, 64, 96)
            if (small !== image) small.recycle()
            return IntArray(384) { i ->
                var r = 0; var g = 0; var b = 0
                val origin = i / 16 * 256 + i % 16 * 4
                for (y in 0..3) for (x in 0..3) {
                    val c = data[origin + y * 64 + x]
                    r += c shr 16 and 255
                    g += c shr 8 and 255
                    b += c and 255
                }
                ((r / 16) shl 16) or ((g / 16) shl 8) or (b / 16)
            }
        }
    }
}
