package gg.neighbor.musedive

import android.app.UiAutomation
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import gg.neighbor.musedive.a11y.DockMenu
import gg.neighbor.musedive.a11y.PilotAccessibilityService
import gg.neighbor.musedive.debug.TestTargetActivity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class HomeUxDeviceTest {
    @Test fun recentChatMenuAndIcon() = runBlocking {
        val inst = InstrumentationRegistry.getInstrumentation()
        inst.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val context = inst.targetContext
        val name = "chat-instrumentation"
        val file = File(context.noBackupFilesDir, name)
        val key = context.museDive.pairing::chatKey
        var chat = RecentChat(context, key, name)
        try {
            chat.clear()
            chat.add("partial", true, "voice")
            chat.add("transcript-private-test", true, "voice")
            chat.add("reply-private-test")
            withTimeout(5000) {
                chat.lines.first { it.size == 2 && it.first().text == "transcript-private-test" }
                while (!file.exists() || file.length() == 0L) delay(50)
            }
            delay(400)
            assertFalse(file.readBytes().decodeToString().contains("private-test"))
            chat.close()
            chat = RecentChat(context, key, name)
            val restored = withTimeout(5000) { chat.lines.first { it.size == 2 } }
            assertEquals("reply-private-test", restored.last().text)
            chat.clear()
            withTimeout(5000) {
                chat.lines.first { it.isEmpty() }
                while (file.exists()) delay(50)
            }
        } finally {
            chat.close()
            file.delete()
        }
        val until = SystemClock.uptimeMillis() + 10000
        while (PilotAccessibilityService.current == null && SystemClock.uptimeMillis() < until) delay(100)
        val service = checkNotNull(PilotAccessibilityService.current)
        fun save(bitmap: Bitmap, path: String) {
            File(checkNotNull(context.externalCacheDir), path).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val icon = context.packageManager.getApplicationIcon(context.packageName)
        val bitmap = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
        icon.setBounds(0, 0, 320, 320)
        icon.draw(Canvas(bitmap))
        save(bitmap, "mh-icon.png")
        ActivityScenario.launch(TestTargetActivity::class.java).use {
            lateinit var dialog: DockMenu
            inst.runOnMainSync {
                dialog = DockMenu(service, listOf(R.string.dock_open to {}, R.string.dock_hide to {})) { true }
                dialog.show()
            }
            try {
                delay(500)
                inst.runOnMainSync {
                    val root = dialog.window!!.decorView
                    assertTrue(root.isShown)
                    assertTrue(root.width > 0 && root.height > 0)
                    val shot = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
                    root.draw(Canvas(shot))
                    save(shot, "mh-menu.png")
                }
            } finally { inst.runOnMainSync { dialog.dismiss() } }
        }
        Unit
    }
}
