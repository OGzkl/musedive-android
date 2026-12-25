package gg.neighbor.musedive

import android.graphics.*
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import gg.neighbor.musedive.a11y.*
import gg.neighbor.musedive.core.command.*
import gg.neighbor.musedive.core.command.Point
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

/** Offline synthetic fixture only. Never calls the accessibility service or sends a gesture. */
@RunWith(AndroidJUnit4::class)
class VisionBench {
    @Test fun synthetic() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val fixture = Bitmap.createBitmap(720, 1520, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(fixture)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 28f }
        val labels = listOf("显示与亮度", "系统设置", "应用管理", "电池信息", "无线网络", "存储空间", "通知管理", "声音与振动")
        labels.forEachIndexed { index, text ->
            canvas.drawText(text, 48f, 140f + index * 156, paint)
        }
        paint.strokeWidth = 5f
        canvas.drawLine(605f, 125f, 655f, 125f, paint)
        canvas.drawLine(630f, 100f, 630f, 150f, paint)
        val target = ScreenItem("", 590.0, 85.0, 670.0, 165.0)
        val engine = NativeVision(instrumentation.targetContext)
        fun request(key: String, region: String? = null, ocr: Boolean = true) =
            VisionRequest(ocr, region, !ocr, false, listOf(target), Point(720.0, 1520.0), key)
        val records = linkedMapOf<String, MutableList<Long>>()
        val hit = mutableMapOf<String, Int>()
        suspend fun measure(name: String, iter: Int, run: suspend () -> List<ScreenItem>?) {
            val start = System.nanoTime()
            val result = checkNotNull(run())
            val us = (System.nanoTime() - start) / 1000
            if (iter >= 0) {
                records.getOrPut(name) { mutableListOf() }.add(us)
                val words = result.joinToString("") { it.text }.replace(" ", "")
                hit[name] = (hit[name] ?: 0) + if (name == "icon_grid") {
                    if ("add" in words) 1 else 0
                } else labels.count { it in words }
            }
        }
        for (i in -1..9) {
            suspend fun old() {
                val src = fixture.copy(Bitmap.Config.ARGB_8888, false)
                measure("jpeg", i) {
                    val jpg = FrameEncoder.encode(src, ShotRequest(.62, Int.MAX_VALUE) { true }, 1) as Screenshot.Jpeg
                    LocalOcr.read(jpg, OcrRegion.parse(null, jpg.width, jpg.height)!!)
                }
            }
            if (i % 2 == 0) old()
            for ((name, input) in listOf("native" to request("full$i"), "repeat_full" to request("full$i"),
                    "quarter" to request("q$i","0,0,1,0.25"),
                    "repeat_quarter" to request("q$i","0,0,1,0.25"), "icon_grid" to request("icon",ocr=false))) {
                measure(name, i) {
                    check(engine.analyze(fixture, input) { true } == null)
                    if (name.startsWith("repeat_")) check(input.reused)
                    if (input.ocr) input.lines else input.icons
                }
            }
            if (i % 2 != 0) old()
        }
        fixture.recycle()
        for ((key, values) in records) instrumentation.sendStatus(2, Bundle().apply {
            putString("bench", "$key us=${values.sorted().joinToString(",")} hits=${hit[key]}")
        })
    }
}
