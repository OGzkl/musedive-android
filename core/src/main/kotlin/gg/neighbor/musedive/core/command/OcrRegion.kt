package gg.neighbor.musedive.core.command

/** Normalized display coordinates, rounded outwards to JPEG pixel edges. */
data class OcrRegion(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    companion object {
        fun parse(value: String?, width: Int, height: Int): OcrRegion? {
            if (width <= 0 || height <= 0) return null
            if (value == null) return OcrRegion(0, 0, width, height)
            val parts = value.split(',', limit = 5)
            if (parts.size != 4) return null
            val (l, t, r, b) = parts.map { it.trim().toDoubleOrNull()?.takeIf { n -> n in 0.0..1.0 } ?: return null }
            if (l >= r || t >= b) return null
            return OcrRegion((l * width).toInt(), (t * height).toInt(),
                kotlin.math.ceil(r * width).toInt(), kotlin.math.ceil(b * height).toInt())
                .takeIf { it.right - it.left >= 32 && it.bottom - it.top >= 32 }
        }
    }
    fun line(text: String, x1: Int, y1: Int, x2: Int, y2: Int) =
        ScreenItem(text.take(120), (left + x1).toDouble(), (top + y1).toDouble(),
            (left + x2).toDouble(), (top + y2).toDouble())
}
