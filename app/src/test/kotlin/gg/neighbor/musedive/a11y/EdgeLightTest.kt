package gg.neighbor.musedive.a11y

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.WindowManager.LayoutParams as Params
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EdgeLightTest {
    @Test fun touchAndFocusPassThrough() {
        val p = EdgeLight.params()
        assertEquals(Params.TYPE_ACCESSIBILITY_OVERLAY, p.type)
        assertTrue(p.flags and Params.FLAG_NOT_TOUCHABLE != 0)
        assertTrue(p.flags and Params.FLAG_NOT_FOCUSABLE != 0)
        val band = EdgeBand(RuntimeEnvironment.getApplication())
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, band.importantForAccessibility)
        assertFalse(band.isClickable)
    }

    @Test fun fourSidesAndClearInteriorAfterRotation() {
        val band = EdgeBand(RuntimeEnvironment.getApplication())
        for ((w,h) in listOf(540 to 1080, 1080 to 540)) {
            band.layout(0, 0, w, h)
            val image = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            band.draw(Canvas(image))
            fun alpha(x: Int, y: Int) = Color.alpha(image.getPixel(x, y))
            assertEquals(0, alpha(w / 2, h / 2))
            assertEquals(0, alpha(100, 100))
            assertTrue((0..18).any { alpha(it, h / 2) > 140 })
            assertTrue((0..18).any { alpha(w - it - 1, h / 2) > 140 })
            assertTrue((0..18).any { alpha(w / 2, it) > 140 })
            assertTrue((0..18).any { alpha(w / 2, h - it - 1) > 140 })
            image.recycle()
        }
    }
}
