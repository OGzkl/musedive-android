package gg.neighbor.musedive.a11y

import android.graphics.BitmapFactory
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import gg.neighbor.musedive.core.command.ScreenItem
import gg.neighbor.musedive.core.command.Screenshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** The async recognizer owns its input until ML Kit finishes, even on cancellation. */
internal object LocalOcr {
    private val handler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
    private var warm: TextRecognizer? = null
    private val close = Runnable { synchronized(this) {
        warm?.close()
        warm = null
    } }
    /** Immediately closes the warm ML Kit recognizer under OS memory trim to prevent LMKD kills of target apps. */
    fun trimMemory() = synchronized(this) {
        handler.removeCallbacks(close)
        warm?.close()
        warm = null
    }

    /** Initialize lazily in parallel with screenshot acquisition, without feeding dummy images. */
    @Synchronized fun prepare() {
        if (warm == null) runCatching { release(acquire()) }
    }

    @Synchronized private fun acquire(): TextRecognizer {
        val cached = warm
        warm = null
        handler.removeCallbacks(close)
        return cached ?: TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }
    @Synchronized private fun release(client: TextRecognizer) {
        warm?.close()
        warm = client
        handler.removeCallbacks(close)
        handler.postDelayed(close, 15000L)
    }
    suspend fun read(image: Screenshot.Jpeg, region: gg.neighbor.musedive.core.command.OcrRegion): List<ScreenItem>? = withContext(Dispatchers.Default) {
        val full = BitmapFactory.decodeByteArray(image.bytes, 0, image.bytes.size) ?: return@withContext null
        if (full.width != image.width || full.height != image.height) {
            full.recycle()
            return@withContext null
        }
        val bitmap = android.graphics.Bitmap.createBitmap(full, region.left, region.top,
            region.right - region.left, region.bottom - region.top)
        if (bitmap !== full) full.recycle()
        recognize(bitmap, region)
    }

    suspend fun native(
        full: android.graphics.Bitmap,
        region: gg.neighbor.musedive.core.command.OcrRegion,
        takeOwnership: Boolean = false,
        onConsumed: () -> Unit = {},
    ): List<ScreenItem>? {
        val crop = android.graphics.Bitmap.createBitmap(full, region.left, region.top,
            region.right - region.left, region.bottom - region.top)
        val input = if (crop === full) {
            if (takeOwnership) {
                onConsumed()
                full
            } else {
                full.copy(android.graphics.Bitmap.Config.ARGB_8888, false) ?: return null
            }
        } else {
            crop
        }
        return recognize(input, region, reuse = true)
    }

    private suspend fun recognize(bitmap: android.graphics.Bitmap,
        region: gg.neighbor.musedive.core.command.OcrRegion, reuse: Boolean = false): List<ScreenItem>? {
        return withTimeoutOrNull(6000L) {
            suspendCancellableCoroutine { continuation ->
                try {
                    val client = if (reuse) acquire() else TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
                    try {
                        client.process(InputImage.fromBitmap(bitmap, 0)).addOnCompleteListener { task ->
                            val lines = if (!task.isSuccessful) null else task.result.textBlocks.asSequence()
                                .flatMap { it.lines.asSequence() }.mapNotNull { line ->
                                    val box = line.boundingBox ?: return@mapNotNull null
                                    if (box.isEmpty || line.text.isBlank()) return@mapNotNull null
                                    region.line(line.text, box.left, box.top, box.right, box.bottom)
                                }.take(40).toList()
                            if (reuse && task.isSuccessful && continuation.isActive) release(client) else client.close()
                            bitmap.recycle()
                            continuation.resume(lines)
                        }
                    } catch (e: Exception) {
                        client.close()
                        throw e
                    }
                } catch (_: Exception) {
                    bitmap.recycle()
                    continuation.resume(null)
                }
            }
        }
    }
}
