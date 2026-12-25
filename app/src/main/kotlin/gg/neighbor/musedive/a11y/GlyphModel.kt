package gg.neighbor.musedive.a11y

import android.graphics.Bitmap
import gg.neighbor.musedive.core.command.ScreenItem
import gg.neighbor.musedive.core.command.VisionRequest
import java.io.DataInputStream
import kotlin.math.*

/** Small, synthetic glyph classifier. No coordinate search and no action dispatch. */
internal class GlyphModel(input: DataInputStream) {
    private class Layer(input: DataInputStream, val width: Int, count: Int) {
        val scale = input.readFloat()
        val weights = ByteArray(width * count).also { input.readFully(it) }
        val bias = FloatArray(count) { input.readFloat() }
        fun apply(x: FloatArray) = FloatArray(bias.size) { i ->
            var acc = 0f
            for (j in x.indices) acc += x[j] * weights[i * width + j]
            bias[i] + scale * acc
        }
    }
    private val hidden = Layer(input, 256, 32)
    private val output = Layer(input, 32, 7)
    private val names = listOf("search", "add", "close", "back", "check", "menu")

    fun classify(image: Bitmap, item: ScreenItem): String? {
        val w = item.width
        val h = item.height
        if (w !in 18.0..256.0 || h !in 18.0..256.0 || w / h !in .60..1.67) return null
        val left = item.left.toInt()
        val top = item.top.toInt()
        val stride = ceil(item.right).toInt() - left
        val rows = ceil(item.bottom).toInt() - top
        if (left < 0 || top < 0 || left + stride > image.width || top + rows > image.height) return null
        val crop = IntArray(stride * rows)
        image.getPixels(crop, 0, stride, left, top, stride, rows)
        val pixels = IntArray(64 * 64)
        var total = 0
        for (i in pixels.indices) {
            val x = i % 64
            val y = i / 64
            val col = (item.left + (x + .5) * w / 64).toInt() - left
            val row = (item.top + (y + .5) * h / 64).toInt() - top
            val c = crop[row * stride + col]
            pixels[i] = (77 * (c shr 16 and 255) + 150 * (c shr 8 and 255) + 29 * (c and 255)) shr 8
            if (x == 0 || x == 63 || y == 0 || y == 63) total += pixels[i]
        }
        val bg = total / 252
        var l = 64; var t = 64; var r = -1; var b = -1; var count = 0
        for (i in pixels.indices) if (abs(pixels[i] - bg) > 55) {
            val x = i % 64; val y = i / 64
            l = min(l,x); r = max(r,x); t = min(t,y); b = max(b,y); count++
        }
        val dx = r - l + 1; val dy = b - t + 1
        if (dx < 10 || dy < 10 || dx.toDouble() / dy !in .42..1.95 ||
            count.toDouble() / (dx * dy) !in .09.. .60) return null
        val features = FloatArray(256)
        for (y in 0..63) for (x in 0..63) {
            if (abs(pixels[(t + y * dy / 64) * 64 + l + x * dx / 64] - bg) > 55)
                features[y / 4 * 16 + x / 4] += 1f / 16
        }
        val layer = hidden.apply(features)
        for (i in layer.indices) layer[i] = max(0f, layer[i])
        val logits = output.apply(layer)
        val best = logits.indices.maxBy { logits[it] }
        val score = 1.0 / logits.sumOf { exp((it - logits[best]).toDouble()) }
        return names.getOrNull(best)?.takeIf { score >= .98 }
    }

    fun candidates(image: Bitmap, request: VisionRequest): List<ScreenItem> {
        val sx = image.width / request.viewport.x
        val sy = image.height / request.viewport.y
        return request.targets.take(16).mapNotNull {
            val target = ScreenItem("", it.left * sx, it.top * sy, it.right * sx, it.bottom * sy)
            classify(image, target)?.let { label -> target.copy(text = label) }
        }
    }
}
