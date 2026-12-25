// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive

import android.graphics.*
import android.view.accessibility.AccessibilityNodeInfo
import org.robolectric.RobolectricTestRunner
import gg.neighbor.musedive.a11y.FrameEncoder
import gg.neighbor.musedive.a11y.VisibleArea
import gg.neighbor.musedive.core.command.Screenshot
import gg.neighbor.musedive.core.command.ShotRequest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class ComplexCaptureTest {
    @Test fun neverTapThroughAHole() {
        val area = Region(0, 0, 300, 100)
        area.op(Rect(110, 0, 210, 100), Region.Op.DIFFERENCE)
        val box = Rect(0, 0, 300, 100)
        assertTrue(VisibleArea.clip(box, area))
        assertEquals(Rect(0, 0, 110, 100), box)
        assertFalse(VisibleArea.clip(Rect(120, 20, 200, 80), area))
        assertTrue(area.contains(box.centerX(), box.centerY()))
    }

    @Suppress("DEPRECATION")
    @Test fun chromiumOffscreenOverridesVisibility() {
        val node = AccessibilityNodeInfo.obtain()
        try {
            node.isVisibleToUser = true
            assertFalse(VisibleArea.offscreen(node))
            node.extras.putBoolean("offscreen", true)
            assertTrue(VisibleArea.offscreen(node))
        } finally { node.recycle() }
    }

    @Test fun detailEncodingPreservesExtraPixels() = runBlocking {
        val bitmap = Bitmap.createBitmap(1440, 960, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.BLUE)
        val frame = FrameEncoder.encode(bitmap, ShotRequest(.78, 190000, crop = "0,0,1,0.5") { true }, 1)
            as Screenshot.Jpeg
        assertEquals(1080, frame.width)
        assertEquals(720, frame.height)
        assertTrue(bitmap.isRecycled)
    }
}
