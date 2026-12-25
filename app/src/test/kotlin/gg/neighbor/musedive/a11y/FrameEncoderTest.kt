package gg.neighbor.musedive.a11y

import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
        assertTrue(decoded.height <= 768)
        decoded.recycle()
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
