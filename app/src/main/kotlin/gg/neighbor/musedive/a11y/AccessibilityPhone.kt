// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.a11y

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import gg.neighbor.musedive.core.command.Clock
import gg.neighbor.musedive.core.command.GlobalAction
import gg.neighbor.musedive.core.command.KeyAction
import gg.neighbor.musedive.core.command.LauncherApp
import gg.neighbor.musedive.core.command.PhoneActions
import gg.neighbor.musedive.core.command.Point
import gg.neighbor.musedive.core.command.Readiness
import gg.neighbor.musedive.core.command.ScreenItem
import gg.neighbor.musedive.core.command.ScreenSnapshot
import gg.neighbor.musedive.core.command.Screenshot
import gg.neighbor.musedive.core.command.ScrollPick
import gg.neighbor.musedive.core.command.TapKind
import gg.neighbor.musedive.core.command.TextField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

object AndroidClock : Clock {
    override fun nowMs() = SystemClock.uptimeMillis()
    override suspend fun sleep(ms: Long) = delay(ms)
}

/**
 * core's [PhoneActions] over the accessibility service. Every call finds the service afresh: the owner may turn it
 * off at any time, and then calls answer "not possible" instead of failing.
 */
class AccessibilityPhone(context: Context) : PhoneActions {
    private val lightOwner = Any()
    override fun controlLight(active: Boolean, immediate: Boolean) {
        service?.edgeLight?.signal(lightOwner, active, immediate)
    }
    override val speed get() = (app as gg.neighbor.musedive.MuseDiveApp).prefs.actionSpeed.value
    private val app = context.applicationContext
    private val display = DisplayInfo(app)
    private val launcher = AppLauncher(app)
    private var screenshotter: Pair<AccessibilityService, Screenshotter>? = null

    private val service: PilotAccessibilityService? get() = PilotAccessibilityService.current

    override fun readiness() = Readiness(
        accessibility = service != null,
        sdkInt = Build.VERSION.SDK_INT,
        screenshotSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R,
        imeAccess = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
    )

    override fun lastEventMs() = service?.lastEventMs ?: 0L
    override suspend fun awaitChange(clock: Clock, after: Long, timeoutMs: Long) {
        val events = service?.changes ?: return clock.sleep(timeoutMs)
        val start = clock.nowMs()
        kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { events.first { it > after } }
        val remaining = minOf(40L, timeoutMs) - (clock.nowMs() - start)
        if (remaining > 0) clock.sleep(remaining)
    }
    override fun displaySizeDp(): Point = display.sizeDp()
    override fun activePackage(): String? = service?.rootInActiveWindow?.packageName?.toString()

    override fun visiblePackages(): Set<String> {
        val s = service ?: return emptySet()
        val windows = runCatching { s.windows }.getOrDefault(emptyList())
            .filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY && it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            .mapNotNull { it.root?.packageName?.toString() }
        return windows.toSet() + setOfNotNull(activePackage())
    }

    override suspend fun snapshot(): ScreenSnapshot? = withContext(Dispatchers.Default) {
        service?.let { runCatching { ScreenTreeReader(it, display).read() }.getOrNull() }
    }

    override suspend fun tap(x: Double, y: Double, kind: TapKind, target: ScreenItem?): String? {
        val s = service ?: return null
        val node = target?.ref as? AccessibilityNodeInfo
        if (target != null) {
            if (node == null || !node.refresh() || !node.isVisibleToUser || !node.isEnabled ||
                node.isPassword || node.windowId != windowId() || node.windowId != target.windowId ||
                node.packageName?.toString() != target.app || target.app != activePackage() ||
                (target.resourceId != null && node.viewIdResourceName != target.resourceId)) return null
            val density = display.density()
            val box = android.graphics.Rect().also(node::getBoundsInScreen)
            if (!box.contains((x * density).toInt(), (y * density).toInt())) return null
            val text = when {
                target.hint -> node.hintText ?: node.text
                !node.isShowingHintText && !node.text.isNullOrBlank() -> node.text
                else -> node.contentDescription
            }
            if (text?.toString()?.trim() != target.text) return null
        }
        return GestureDriver(s, display).tap(x, y, kind, node)
    }

    override suspend fun swipe(fromX: Double, fromY: Double, toX: Double, toY: Double, durationMs: Long): Boolean {
        val s = service ?: return false
        return GestureDriver(s, display).swipe(fromX, fromY, toX, toY, durationMs)
    }

    override suspend fun global(action: GlobalAction): Boolean = service?.performGlobalAction(GlobalKeys.id(action) ?: return false) == true

    override fun touchEpoch() = (service as? PilotAccessibilityService)?.touchEpoch ?: -1L
    override suspend fun scrollList(window: Int, path: String, touch: Long): Boolean {
        val s = service ?: return false
        var node = s.rootInActiveWindow ?: return false
        for (part in path.split('/').drop(1)) node = node.getChild(part.toIntOrNull() ?: return false) ?: return false
        if (!node.refresh() || !node.isScrollable || !node.isVisibleToUser || sideways(node) ||
            node.windowId != window || windowId() != window || node.packageName?.toString() != "com.android.settings" ||
            touchEpoch() != touch) return false
        val down = AccessibilityAction.ACTION_SCROLL_DOWN.id
        return node.performAction(if (node.actionList.any { it.id == down }) down else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
    }

    override suspend fun scroll(forward: Boolean): Boolean = withContext(Dispatchers.Default) {
        val s = service ?: return@withContext false
        val node = verticalScrollable(s) ?: return@withContext false
        val direct = if (forward) AccessibilityAction.ACTION_SCROLL_DOWN else AccessibilityAction.ACTION_SCROLL_UP
        if (node.actionList.any { it.id == direct.id }) return@withContext node.performAction(direct.id)
        node.performAction(if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
    }

    override suspend fun launcherApps(): List<LauncherApp> = withContext(Dispatchers.Default) { launcher.apps() }
    override suspend fun launch(app: LauncherApp): Boolean = AppLauncher(service ?: return false).launch(app)
    override fun homePackages(): Set<String> = launcher.homePackages()

    override fun rotation() = display.rotation()
    override fun windowId() = service?.rootInActiveWindow?.windowId ?: -1

    override suspend fun recognize(image: Screenshot.Jpeg, region: gg.neighbor.musedive.core.command.OcrRegion) =
        LocalOcr.read(image, region)

    override suspend fun screenshot(request: gg.neighbor.musedive.core.command.ShotRequest): Screenshot {
        val s = service ?: return Screenshot.Unavailable("accessibility_off")
        val shooter = screenshotter?.takeIf { it.first === s }?.second ?: Screenshotter(s).also { screenshotter = s to it }
        return s.edgeLight.withoutGlow { withContext(Dispatchers.Default) { shooter.jpeg(request) } }
    }

    override suspend fun focusedField(): TextField? = service?.let { TextEntry(it).focused() }
    override suspend fun reread(field: TextField): TextField? = service?.let { TextEntry(it).reread(field) }
    override suspend fun setText(field: TextField, value: String, caret: Int) = service?.let { TextEntry(it).setText(field, value, caret) } == true
    override suspend fun paste(field: TextField, text: String, replaceAll: Boolean) = service?.let { TextEntry(it).paste(field, text, replaceAll) } == true
    override suspend fun imeCommit(field: TextField, text: String, replaceAll: Boolean) =
        service?.let { TextEntry(it).imeCommit(field, text, replaceAll) } == true

    override suspend fun enter(field: TextField): String? = service?.let { TextEntry(it).enter(field) }

    override suspend fun key(action: KeyAction, field: TextField?): String? {
        val s = service ?: return null
        return GlobalKeys.press(s, TextEntry(s), action, field)
    }

    private fun verticalScrollable(s: AccessibilityService): AccessibilityNodeInfo? {
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        val candidates = mutableListOf<ScrollPick.Candidate>()
        fun walk(node: AccessibilityNodeInfo, budget: IntArray) {
            if (budget[0]-- <= 0) return
            if (node.isScrollable && node.isVisibleToUser) {
                val r = Rect().also(node::getBoundsInScreen)
                nodes += node
                candidates += ScrollPick.Candidate(r.width() * r.height(), sideways(node), upDown(node))
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { walk(it, budget) }
        }
        s.rootInActiveWindow?.let { walk(it, intArrayOf(4_000)) }
        return ScrollPick.vertical(candidates)?.let(nodes::get)
    }

    private fun upDown(node: AccessibilityNodeInfo): Boolean {
        val ids = node.actionList.map { it.id }
        val paging = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            listOf(AccessibilityAction.ACTION_PAGE_UP.id, AccessibilityAction.ACTION_PAGE_DOWN.id)
        } else {
            emptyList()
        }
        return (listOf(AccessibilityAction.ACTION_SCROLL_UP.id, AccessibilityAction.ACTION_SCROLL_DOWN.id) + paging).any { it in ids }
    }

    private fun sideways(node: AccessibilityNodeInfo): Boolean {
        val ids = node.actionList.map { it.id }
        val paging = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            listOf(AccessibilityAction.ACTION_PAGE_LEFT.id, AccessibilityAction.ACTION_PAGE_RIGHT.id)
        } else {
            emptyList()
        }
        val oneRow = node.collectionInfo?.let { it.rowCount == 1 && it.columnCount > 1 } == true
        return oneRow || (listOf(AccessibilityAction.ACTION_SCROLL_LEFT.id, AccessibilityAction.ACTION_SCROLL_RIGHT.id) + paging).any { it in ids }
    }
}
