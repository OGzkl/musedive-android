// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.a11y.shizuku

import android.annotation.SuppressLint
import android.app.UiAutomation
import android.graphics.Bitmap
import android.graphics.Rect
import gg.neighbor.musedive.a11y.VisibleArea
import android.graphics.Region
import android.os.Build
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.accessibilityservice.AccessibilityServiceInfo
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.annotation.Keep
import java.io.ByteArrayOutputStream
import kotlin.system.exitProcess
import org.json.JSONArray
import org.json.JSONObject

/**
 * Resident Shizuku UserService running in a Shell (uid=2000) `app_process`.
 * Holds a warm `UiAutomation` connection with `FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES` so it coexists
 * safely with `PilotAccessibilityService`, bypasses `waitForIdle`, reads `accessibilityDataSensitive` views,
 * and captures screenshots without the 333 ms `AccessibilityService.takeScreenshot()` rate limit.
 */
@Keep
class ShizukuScreenService : IShizukuScreenService.Stub() {
    private val lock = Any()
    private val boostLock = Any()
    private var thread: HandlerThread? = null
    private var automation: UiAutomation? = null
    @Volatile private var injectSupported = true
    private var savedAnimScales: Triple<String, String, String>? = null

    override fun ping(): Boolean = true

    override fun destroy() {
        runCatching { setTaskBoost(false, null) }
        synchronized(lock) {
            runCatching { disconnectLocked() }
            thread?.quitSafely()
            thread = null
        }
        exitProcess(0)
    }

    override fun injectTap(xPx: Float, yPx: Float, durationMs: Int): Boolean {
        if (!injectSupported) return false
        val ui = ensureConnected() ?: return false
        val hold = durationMs.coerceIn(15, 3_000).toLong()
        return runCatching {
            val downTime = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, xPx, yPx, 0).apply {
                source = InputDevice.SOURCE_TOUCHSCREEN
            }
            val downOk = try { ui.injectInputEvent(down, true) } finally { down.recycle() }
            if (!downOk) return@runCatching false
            SystemClock.sleep(hold)
            val upTime = SystemClock.uptimeMillis()
            val up = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, xPx, yPx, 0).apply {
                source = InputDevice.SOURCE_TOUCHSCREEN
            }
            try { ui.injectInputEvent(up, true) } finally { up.recycle() }
        }.onFailure { err ->
            if (err is SecurityException) injectSupported = false
        }.getOrDefault(false)
    }

    override fun injectSwipe(fromXPx: Float, fromYPx: Float, toXPx: Float, toYPx: Float, durationMs: Int, dwellMs: Int): Boolean {
        if (!injectSupported) return false
        val ui = ensureConnected() ?: return false
        val moveMs = durationMs.coerceIn(16, 3_000).toLong()
        val dwell = dwellMs.coerceIn(0, 200).toLong()
        val steps = (moveMs / 8L).toInt().coerceIn(2, 120)
        return runCatching {
            val downTime = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, fromXPx, fromYPx, 0).apply {
                source = InputDevice.SOURCE_TOUCHSCREEN
            }
            val downOk = try { ui.injectInputEvent(down, true) } finally { down.recycle() }
            if (!downOk) return@runCatching false
            for (i in 1..steps) {
                val remaining = downTime + moveMs * i / steps - SystemClock.uptimeMillis()
                if (remaining > 0) SystemClock.sleep(remaining)
                val t = i.toFloat() / steps
                val cx = fromXPx + (toXPx - fromXPx) * t
                val cy = fromYPx + (toYPx - fromYPx) * t
                val move = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, cx, cy, 0).apply {
                    source = InputDevice.SOURCE_TOUCHSCREEN
                }
                val ok = try { ui.injectInputEvent(move, true) } finally { move.recycle() }
                if (!ok) return@runCatching false
            }
            if (dwell > 0L) {
                SystemClock.sleep(dwell)
                val hold = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, toXPx, toYPx, 0).apply {
                    source = InputDevice.SOURCE_TOUCHSCREEN
                }
                try { ui.injectInputEvent(hold, true) } finally { hold.recycle() }
            }
            val up = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, toXPx, toYPx, 0).apply {
                source = InputDevice.SOURCE_TOUCHSCREEN
            }
            try { ui.injectInputEvent(up, true) } finally { up.recycle() }
        }.onFailure { err ->
            if (err is SecurityException) injectSupported = false
        }.getOrDefault(false)
    }

    private var ownerToken: android.os.IBinder? = null
    private val ownerDeath = android.os.IBinder.DeathRecipient {
        synchronized(boostLock) {
            if (ownerToken?.isBinderAlive == false) setTaskBoost(false, null)
        }
    }

    override fun setTaskBoost(enabled: Boolean, owner: android.os.IBinder?): Boolean = synchronized(boostLock) {
        if (enabled) {
            if (owner == null) return@synchronized false
            if (savedAnimScales != null && !setTaskBoost(false, null)) return@synchronized false
            val win = readGlobalSetting("window_animation_scale")
            val trans = readGlobalSetting("transition_animation_scale")
            val anim = readGlobalSetting("animator_duration_scale")
            if (listOf(win, trans, anim).any { it != "null" && it.toFloatOrNull()?.isFinite() != true }) return@synchronized false
            owner.linkToDeath(ownerDeath, 0)
            ownerToken = owner
            savedAnimScales = Triple(win, trans, anim)
            val ok = writeGlobalSetting("window_animation_scale", "0") &&
                writeGlobalSetting("transition_animation_scale", "0") &&
                writeGlobalSetting("animator_duration_scale", "0")
            if (!ok) setTaskBoost(false, null)
            ok
        } else {
            val saved = savedAnimScales ?: return@synchronized true
            val ok1 = writeGlobalSetting("window_animation_scale", saved.first)
            val ok2 = writeGlobalSetting("transition_animation_scale", saved.second)
            val ok3 = writeGlobalSetting("animator_duration_scale", saved.third)
            if (ok1 && ok2 && ok3) {
                savedAnimScales = null
                runCatching { ownerToken?.unlinkToDeath(ownerDeath, 0) }
                ownerToken = null
            }
            ok1 && ok2 && ok3
        }
    }

    override fun recoverAccessibility(componentName: String): Boolean {
        if (componentName.isBlank()) return false
        return runCatching {
            val current = readSecureSetting("enabled_accessibility_services")
            val entries = current.split(':').map { it.trim() }.filter { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }.toMutableList()
            if (componentName !in entries) entries += componentName
            val ok1 = writeSecureSetting("enabled_accessibility_services", entries.joinToString(":"))
            val ok2 = writeSecureSetting("accessibility_enabled", "1")
            ok1 && ok2
        }.getOrDefault(false)
    }

    private fun readSecureSetting(key: String): String = runCatching {
        val proc = Runtime.getRuntime().exec(arrayOf("settings", "get", "secure", key))
        val out = proc.inputStream.bufferedReader().readText().trim()
        proc.waitFor()
        if (out.isEmpty() || out.equals("null", ignoreCase = true)) "" else out
    }.getOrDefault("")

    private fun writeSecureSetting(key: String, value: String): Boolean = runCatching {
        val proc = Runtime.getRuntime().exec(arrayOf("settings", "put", "secure", key, value))
        proc.waitFor() == 0
    }.getOrDefault(false)

    private fun readGlobalSetting(key: String): String = runCatching {
        val proc = Runtime.getRuntime().exec(arrayOf("settings", "get", "global", key))
        val out = proc.inputStream.bufferedReader().readText().trim()
        if (proc.waitFor() == 0) out else ""
    }.getOrDefault("")

    private fun writeGlobalSetting(key: String, value: String): Boolean = runCatching {
        val proc = Runtime.getRuntime().exec(if (value == "null") arrayOf("settings", "delete", "global", key)
            else arrayOf("settings", "put", "global", key, value))
        proc.waitFor() == 0
    }.getOrDefault(false)

    override fun dumpTreeJson(widthPx: Int, heightPx: Int, density: Float): String? {
        val ui = ensureConnected() ?: return null
        return runCatching {
            val d = density.toDouble().coerceAtLeast(1.0)
            val screenArea = widthPx.toLong() * heightPx.toLong()
            val contentTop = (heightPx * 0.12).toInt()
            val contentBottom = (heightPx * 0.88).toInt()
            val coveredRegion = Region()
            val packages = LinkedHashSet<String>()
            val items = JSONArray()
            var keyboard = false
            var incomplete = false
            var activePkg: String? = null
            var largeVisualSurface = false
            var surfaceBounds: Rect? = null
            var contentTexts = 0

            val windows = (if (Build.VERSION.SDK_INT >= 30) ui.windowsOnAllDisplays[android.view.Display.DEFAULT_DISPLAY].orEmpty()
                else ui.windows.orEmpty()).sortedByDescending { it.layer }
            for (window in windows) {
                when (window.type) {
                    AccessibilityWindowInfo.TYPE_INPUT_METHOD -> {
                        keyboard = true
                        coveredRegion.op(VisibleArea.window(window), Region.Op.UNION)
                        continue
                    }
                    AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> continue
                }
                val region = VisibleArea.window(window)
                val visibleArea = Region(region)
                visibleArea.op(Rect(0, 0, widthPx, heightPx), Region.Op.INTERSECT)
                if (!visibleArea.op(coveredRegion, Region.Op.DIFFERENCE)) continue
                coveredRegion.op(region, Region.Op.UNION)
                val bounds = visibleArea.bounds
                val root = window.root ?: continue
                val app = root.packageName?.toString()?.also(packages::add)
                if (window.isActive) activePkg = app
                val budget = intArrayOf(MAX_NODES)
                val ctx = WalkCtx(bounds, visibleArea, app, d, screenArea, contentTop, contentBottom)
                collect(root, ctx, items, budget)
                if (budget[0] < 0) incomplete = true
                if (ctx.largeVisualSurface && !largeVisualSurface) {
                    largeVisualSurface = true
                    surfaceBounds = ctx.surfaceBounds
                }
                contentTexts += ctx.contentTextCount
            }
            if (windows.isEmpty()) {
                val activeRoot = ui.rootInActiveWindow
                if (activeRoot != null) {
                    val app = activeRoot.packageName?.toString()?.also(packages::add)
                    if (activePkg == null) activePkg = app
                    val fullBounds = Rect(0, 0, widthPx, heightPx)
                    val budget = intArrayOf(MAX_NODES)
                    val ctx = WalkCtx(fullBounds, Region(fullBounds), app, d, screenArea, contentTop, contentBottom)
                    collect(activeRoot, ctx, items, budget)
                    if (budget[0] < 0) incomplete = true
                    if (ctx.largeVisualSurface && !largeVisualSurface) {
                        largeVisualSurface = true
                        surfaceBounds = ctx.surfaceBounds
                    }
                    contentTexts += ctx.contentTextCount
                }
            }
            if (activePkg == null) {
                activePkg = ui.rootInActiveWindow?.packageName?.toString()
            }
            if (activePkg != null) packages += activePkg
            JSONObject().apply {
                put("active", activePkg ?: JSONObject.NULL)
                put("keyboard", keyboard)
                put("incomplete", incomplete)
                put("visualFallback", largeVisualSurface && contentTexts <= 2)
                surfaceBounds?.let { put("visualRegion", VisibleArea.normalized(it, widthPx, heightPx)) }
                put("packages", JSONArray(packages.toList()))
                put("items", items)
            }.toString()
        }.getOrNull()
    }

    override fun captureJpeg(maxSide: Int, targetShortSide: Int, quality: Int): ByteArray? {
        val ui = ensureConnected() ?: return null
        return runCatching {
            val raw = ui.takeScreenshot() ?: return@runCatching null
            var scaled = raw
            try {
                val ratio = minOf(
                    1.0,
                    maxSide.toDouble() / maxOf(raw.width, raw.height),
                    targetShortSide.toDouble() / minOf(raw.width, raw.height),
                )
                if (ratio < 1.0) {
                    val w = (raw.width * ratio).toInt().coerceAtLeast(1)
                    val h = (raw.height * ratio).toInt().coerceAtLeast(1)
                    scaled = Bitmap.createScaledBitmap(raw, w, h, true)
                }
                val out = ByteArrayOutputStream()
                if (!scaled.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(1, 100), out)) return@runCatching null
                out.toByteArray()
            } finally {
                if (scaled !== raw && !scaled.isRecycled) scaled.recycle()
                if (!raw.isRecycled) raw.recycle()
            }
        }.getOrNull()
    }

    @SuppressLint("PrivateApi")
    private fun ensureConnected(): UiAutomation? = synchronized(lock) {
        automation?.let { return it }
        runCatching {
            val ht = thread ?: HandlerThread("MuseHand-ShizukuUiAuto").also { it.start(); thread = it }
            val looper = ht.looper
            val connClass = Class.forName("android.app.UiAutomationConnection")
            val iConnClass = Class.forName("android.app.IUiAutomationConnection")
            val connection = connClass.getDeclaredConstructor().newInstance()
            val ctor = UiAutomation::class.java.getDeclaredConstructor(Looper::class.java, iConnClass)
            ctor.isAccessible = true
            val instance = ctor.newInstance(looper, connection)
            val connectWithFlags = runCatching {
                UiAutomation::class.java.getDeclaredMethod("connect", Int::class.javaPrimitiveType).apply { isAccessible = true }
            }.getOrNull()
            if (connectWithFlags != null) {
                connectWithFlags.invoke(instance, FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
            } else {
                UiAutomation::class.java.getDeclaredMethod("connect").apply { isAccessible = true }.invoke(instance)
            }
            runCatching {
                val info = instance.serviceInfo
                if (info != null) {
                    info.flags = info.flags or
                        AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                        AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                    instance.serviceInfo = info
                }
            }
            automation = instance
            instance
        }.getOrNull()
    }

    private fun disconnectLocked() {
        val ui = automation ?: return
        automation = null
        runCatching {
            UiAutomation::class.java.getDeclaredMethod("disconnect").apply { isAccessible = true }.invoke(ui)
        }
    }

    private class WalkCtx(
        val window: Rect,
        var area: Region,
        val app: String?,
        val density: Double,
        val screenAreaPx: Long,
        val contentTopPx: Int,
        val contentBottomPx: Int,
    ) {
        val idPrefix: String? = app?.let { "$it:id/" }
        var largeVisualSurface = false
        var surfaceBounds: Rect? = null
        var contentTextCount = 0
    }

    private fun collect(
        node: AccessibilityNodeInfo,
        ctx: WalkCtx,
        out: JSONArray,
        budget: IntArray,
        parentId: String? = null,
        row: Int? = null,
        list: String? = null,
        path: String = "root",
        depth: Int = 0,
    ) {
        if (depth > 80) { budget[0] = -1; return }
        if (budget[0]-- <= 0) return
        if (VisibleArea.offscreen(node)) return
        val visible = node.isVisibleToUser
        val scrollable = node.isScrollable
        if (!visible && depth > 1 && !scrollable) return
        val box = Rect().also(node::getBoundsInScreen)
        if (!box.isEmpty && !Rect.intersects(box, ctx.window)) return
        val ci = node.collectionItemInfo
        val rowIndex = ci?.rowIndex?.takeIf { it >= 0 } ?: row
        val colIndex = ci?.columnIndex?.takeIf { it >= 0 }
        val resId = node.viewIdResourceName?.takeIf { ctx.idPrefix != null && it.startsWith(ctx.idPrefix) && it.length <= 120 }
        val container = if (scrollable) path else list
        if (visible) {
            val role = node.className?.toString()?.substringAfterLast('.')?.take(64)
            if (!ctx.largeVisualSurface && (role in VISUAL_SURFACE_ROLES ||
                    (node.childCount == 0 && !node.isPassword && node.text.isNullOrBlank() &&
                        node.contentDescription.isNullOrBlank())) && ctx.screenAreaPx > 0) {
                val clipped = Rect(box)
                if (VisibleArea.clip(clipped, ctx.area)) {
                    val area = clipped.width().toLong() * clipped.height().toLong()
                    if (area * 100 >= ctx.screenAreaPx * 25) {
                        ctx.largeVisualSurface = true
                        ctx.surfaceBounds = clipped
                    }
                }
            }
            emitNode(node, ctx, box, role, resId, parentId, rowIndex, colIndex, list, scrollable, out)
        }
        val parentArea = ctx.area
        val viewport = if (scrollable && !box.isEmpty) Region(parentArea).apply {
            op(box, Region.Op.INTERSECT)
        } else parentArea
        VisibleArea.children(node, viewport, budget) { i, child, area ->
            ctx.area = area
            collect(child, ctx, out, budget, resId ?: parentId, rowIndex, container, "$path/$i", depth + 1)
        }
        ctx.area = parentArea
    }

    private fun emitNode(
        node: AccessibilityNodeInfo,
        ctx: WalkCtx,
        bounds: Rect,
        role: String?,
        resourceId: String?,
        parentId: String?,
        row: Int?,
        column: Int?,
        listKey: String?,
        scrollable: Boolean,
        out: JSONArray,
    ) {
        val password = node.isPassword
        val showingHint = node.isShowingHintText
        val rawText = if (password) "" else node.text?.toString().orEmpty()
        val own = if (showingHint) "" else rawText
        val hintText = if (password) "" else node.hintText?.toString().orEmpty()
        val descText = if (password) "" else node.contentDescription?.toString().orEmpty()
        val editable = node.isEditable
        val clickable = node.isClickable
        val text: String
        val hint: Boolean
        when {
            password -> { text = "[password field]"; hint = false }
            own.isNotBlank() -> { text = own; hint = false }
            editable && (showingHint || hintText.isNotBlank()) -> { text = hintText.ifBlank { rawText }; hint = true }
            else -> { text = descText; hint = false }
        }
        if (text.isBlank() && !editable && !clickable) return
        val box = Rect(bounds)
        if (!box.intersect(ctx.window)) return
        if (!VisibleArea.clip(box, ctx.area)) return
        if (text.isNotBlank() && box.centerY() in ctx.contentTopPx..ctx.contentBottomPx) ctx.contentTextCount++
        val d = ctx.density
        val checked = if (Build.VERSION.SDK_INT >= 36) node.checked == AccessibilityNodeInfo.CHECKED_STATE_TRUE
        else @Suppress("DEPRECATION") node.isChecked
        out.put(JSONObject().apply {
            put("text", text)
            put("l", box.left / d)
            put("t", box.top / d)
            put("r", box.right / d)
            put("b", box.bottom / d)
            if (editable) put("ed", true)
            if (node.isFocused) put("fo", true)
            if (checked) put("ch", true)
            if (node.isSelected) put("se", true)
            if (hint) put("hi", true)
            if (password) put("pw", true)
            put("win", node.windowId)
            if (role != null) put("role", role)
            if (!node.isEnabled) put("en", false)
            if (clickable) put("cl", true)
            if (scrollable) put("sc", true)
            if (!password && descText.isNotEmpty()) put("desc", descText.take(160))
            if (!password && hintText.isNotBlank()) put("ph", hintText.take(160))
            if (row != null) put("row", row)
            if (column != null) put("col", column)
            if (ctx.app != null) put("app", ctx.app)
            if (!password && resourceId != null) put("rid", resourceId)
            if (parentId != null) put("w", parentId)
            if (listKey != null) put("lk", listKey)
        })
    }

    private companion object {
        const val FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES = 1
        const val MAX_NODES = 4_000
        val VISUAL_SURFACE_ROLES = setOf("SurfaceView", "TextureView", "GLSurfaceView", "FlutterView", "WebView", "UnityPlayer")
    }
}