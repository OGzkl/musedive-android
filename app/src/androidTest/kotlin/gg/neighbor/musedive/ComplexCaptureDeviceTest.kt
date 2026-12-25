// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive

import android.app.UiAutomation
import android.graphics.Rect
import android.accessibilityservice.AccessibilityServiceInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import gg.neighbor.musedive.a11y.VisibleArea
import gg.neighbor.musedive.debug.TestTargetActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ComplexCaptureDeviceTest {
    @Test fun readOnlyTestWindowHasReachableControl() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ui = inst.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val info = ui.serviceInfo
        val old = info.flags
        try {
            info.flags = old or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            ui.serviceInfo = info
            ActivityScenario.launch(TestTargetActivity::class.java).use {
                inst.waitForIdleSync()
                val window = ui.windows.first { w -> w.isActive && w.root?.packageName == inst.targetContext.packageName }
                val area = VisibleArea.window(window)
                val node = window.root!!.findAccessibilityNodeInfosByText("Press me").first()
                val box = Rect().also(node::getBoundsInScreen)
                assertFalse(VisibleArea.offscreen(node))
                assertTrue(VisibleArea.clip(box, area))
                assertTrue(area.contains(box.centerX(), box.centerY()))
            }
        } finally {
            info.flags = old
            ui.serviceInfo = info
        }
    }
}
