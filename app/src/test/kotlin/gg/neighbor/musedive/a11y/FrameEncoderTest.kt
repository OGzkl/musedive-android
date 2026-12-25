package gg.neighbor.musedive.a11y

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import gg.neighbor.musedive.core.command.OcrRegion
import gg.neighbor.musedive.core.command.Screenshot
import gg.neighbor.musedive.core.command.ShotRequest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FrameEncoderTest {
    private fun source(): Bitmap {
        val pixels = IntArray(720 * 1520) { (it * 1597334677) or 0xff000000.toInt() }
        return Bitmap.createBitmap(pixels, 720, 1520, Bitmap.Config.ARGB_8888)
    }

    @Test fun jpegFitsAndHasActualDimensions() = runBlocking {
        val src = source()
        val image = FrameEncoder.encode(src, ShotRequest(.85, 190000) { true }, 1) as Screenshot.Jpeg
        assertTrue(src.isRecycled)
        assertTrue(image.bytes.size <= 190000)
        val decoded = BitmapFactory.decodeByteArray(image.bytes, 0, image.bytes.size)
        assertEquals(image.width, decoded.width)
        assertEquals(image.height, decoded.height)
        assertTrue(minOf(decoded.width, decoded.height) <= ShotRequest.TARGET_SHORT_SIDE)
        assertTrue(maxOf(decoded.width, decoded.height) <= ShotRequest.CAPTURE_SIDE)
        decoded.recycle()
    }

    @Test fun modernFullScreenTargets540pxShortSideSweetSpot() = runBlocking {
        val ui = Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(ui)
        canvas.drawColor(Color.WHITE)
        val paint = Paint().apply { color = Color.DKGRAY; textSize = 48f }
        canvas.drawText("Settings", 64f, 180f, paint)
        val image = FrameEncoder.encode(ui, ShotRequest(ShotRequest.SCREEN_QUALITY, 190000) { true }, 1) as Screenshot.Jpeg
        assertTrue(ui.isRecycled)
        assertEquals(540, image.width)
        assertEquals(1200, image.height)
        assertEquals(1, image.encodes)
        assertTrue(image.bytes.size <= 190000)
    }

    @Test fun stridedFingerprintDetectsLocalChanges() {
        val bmp = Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        val region = OcrRegion.parse(null, bmp.width, bmp.height)!!
        val h1 = NativeVision.fingerprint(bmp, region)
        val h2 = NativeVision.fingerprint(bmp, region)
        assertArrayEquals(h1, h2)
        val paint = Paint().apply { color = Color.BLACK; strokeWidth = 24f }
        canvas.drawRect(300f, 900f, 340f, 940f, paint)
        val h3 = NativeVision.fingerprint(bmp, region)
        assertFalse(h1.contentEquals(h3))
        bmp.recycle()
    }

    @Test fun fourPassesShareSourceAndAlwaysReleaseIt() = runBlocking {
        val src = source()
        var checks = 0
        val result = FrameEncoder.encode(src, ShotRequest(.65, 1) { checks++; true }, 1)
        assertEquals("exceeded_256kb_budget", (result as Screenshot.Unavailable).reason)
        assertEquals(4, checks)
        assertTrue(src.isRecycled)
    }

    @Test fun stopOnPolicyChange() = runBlocking {
        val src = source()
        var checks = 0
        val result = FrameEncoder.encode(src, ShotRequest(.65, 1) { ++checks == 1 }, 1)
        assertEquals("screen_changed", (result as Screenshot.Unavailable).reason)
        assertEquals(2, checks)
        assertTrue(src.isRecycled)
    }
}