package gg.neighbor.musedive.a11y

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.os.*
import gg.neighbor.musedive.core.command.*
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Collections
import java.util.WeakHashMap

internal class NativeVision(private val context: Context) {
    @Volatile private var glyphs: GlyphModel? = null
    @Synchronized private fun model() = glyphs ?: context.assets.open("ui-glyphs.bin").buffered()
        .use { GlyphModel(DataInputStream(it)) }.also { glyphs = it }
    private val handler = Handler(Looper.getMainLooper())
    private class Cached(val scope: String, val region: OcrRegion, val hash: ByteArray,
        val lines: List<ScreenItem>, val time: Long)
    @Volatile private var recent: Cached? = null
    private val purge = Runnable { recent = null }

    init {
        synchronized(instances) { instances[this] = Unit }
    }

    @Synchronized fun trimMemory() {
        glyphs = null
        handler.removeCallbacks(purge)
        recent = null
    }

    private var nextForecast = 0L
    private var forecastHot = false

    @Synchronized private fun thermalForecast(power: PowerManager): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val now = android.os.SystemClock.elapsedRealtime()
        if (now >= nextForecast) {
            nextForecast = now + 10_000L
            val headroom = runCatching { power.getThermalHeadroom(THERMAL_FORECAST_SEC) }.getOrNull()
            if (headroom != null && headroom.isFinite()) forecastHot = headroom >= THERMAL_HEADROOM_THRESHOLD
        }
        return forecastHot
    }

    private fun constrained(): Boolean {
        val power = context.getSystemService(PowerManager::class.java)
        val manager = context.getSystemService(ActivityManager::class.java)
        val memory = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(memory)
        val headroomHot = thermalForecast(power)
        return manager.isLowRamDevice || memory.lowMemory || power.isPowerSaveMode || !power.isInteractive ||
            headroomHot ||
            (Build.VERSION.SDK_INT >= 29 && power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE)
    }

    fun prepareOcr() {
        if (!constrained()) LocalOcr.prepare()
    }

    suspend fun analyze(image: Bitmap, v: VisionRequest, valid: () -> Boolean): String? =
        analyze(image, v, valid, takeOwnership = false, onConsumed = {})

    suspend fun analyze(
        image: Bitmap,
        v: VisionRequest,
        valid: () -> Boolean,
        takeOwnership: Boolean,
        onConsumed: () -> Unit,
    ): String? {
        val start = SystemClock.elapsedRealtime()
        v.width = image.width
        v.height = image.height
        if (!valid()) return "screen_changed"
        v.reduced = constrained()
        if (v.inspect) {
            v.grid = grid(image)
            if (!v.reduced && v.targets.isNotEmpty()) v.icons = model().candidates(image, v)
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
            val lines = hit?.lines ?: LocalOcr.native(image, region, takeOwnership = takeOwnership && !v.encode, onConsumed = onConsumed)
            if (!valid()) return "screen_changed"
            if (lines != null && ScreenSafety.risky(lines)) {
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
        private const val SAMPLE_COLS = 96
        private const val THERMAL_FORECAST_SEC = 10
        private const val THERMAL_HEADROOM_THRESHOLD = 0.80f
        private val instances = Collections.synchronizedMap(WeakHashMap<NativeVision, Unit>())

        fun trimMemoryAll() {
            val snapshot = synchronized(instances) { instances.keys.toList() }
            snapshot.forEach { it.trimMemory() }
        }
        private const val SAMPLE_ROWS = 144

        /** Fast strided-grid SHA-256 fingerprint (~55 KB vs 10 MB full-frame scan; exact 1:1 on small regions). */
        fun fingerprint(image: Bitmap, region: OcrRegion): ByteArray {
            val sha = MessageDigest.getInstance("SHA-256")
            val width = region.right - region.left
            val height = region.bottom - region.top
            val stepX = maxOf(1, width / SAMPLE_COLS)
            val stepY = maxOf(1, height / SAMPLE_ROWS)
            val rowBuf = IntArray(width)
            val cols = (width + stepX - 1) / stepX
            val bytes = ByteBuffer.allocate(maxOf(16, cols * 4)).order(ByteOrder.nativeOrder())
            bytes.putInt(region.left).putInt(region.top).putInt(width).putInt(height)
            sha.update(bytes.array(), 0, 16)
            bytes.clear()
            val ints = bytes.asIntBuffer()
            for (y in region.top until region.bottom step stepY) {
                image.getPixels(rowBuf, 0, width, region.left, y, width, 1)
                ints.clear()
                var x = 0
                var written = 0
                while (x < width) {
                    ints.put(rowBuf[x])
                    x += stepX
                    written++
                }
                sha.update(bytes.array(), 0, written * 4)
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
