// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

/** Time for commands; tests use a virtual one. Milliseconds on a monotonic clock. */
interface Clock {
    fun nowMs(): Long
    suspend fun sleep(ms: Long)
}

/** What the phone can do right now, for `device.health` and the not-ready guard. */
data class Readiness(
    val accessibility: Boolean,
    val sdkInt: Int,
    val screenshotSupported: Boolean,
    val imeAccess: Boolean,
    val shizukuActive: Boolean = false,
)

enum class GlobalAction { BACK, HOME, RECENTS, NOTIFICATIONS, QUICK_SETTINGS, POWER_DIALOG, LOCK_SCREEN, TAKE_SCREENSHOT }

sealed class TapKind {
    data object Single : TapKind()
    data object Double : TapKind()
    data class Long(val ms: Int) : TapKind()
}

/** An installed app as its launcher icon shows it. */
data class LauncherApp(val label: String, val packageName: String)

sealed class Screenshot {
    sealed class Frame(val width: Int, val height: Int, val captures: Int) : Screenshot()
    class Local(width: Int, height: Int, captures: Int) : Frame(width, height, captures)
    class Jpeg(val bytes: ByteArray, width: Int, height: Int,
        val encodes: Int = 1, captures: Int = 1) : Frame(width, height, captures)
    /** [reason]: `api_level`, `secure_window`, `rate_limited`, `failed`. */
    data class Unavailable(val reason: String) : Screenshot()
}

/** The field that has input focus. [text] is "" while it shows its hint; a selection of -1 means unknown. */
data class TextField(
    val text: String,
    val selectionStart: Int,
    val selectionEnd: Int,
    val password: Boolean = false,
    val ref: Any? = null,
    val className: String? = null,
)

/**
 * The Android side of every command, in dp. Implemented by the app over its accessibility service (optionally
 * accelerated via Shizuku), and by fakes in tests. Every call returns false or null instead of throwing when the
 * phone cannot do it.
 */
interface PhoneActions {
    /** Visual feedback only. Call after input guards, never for queueing or observation. */
    fun controlLight(active: Boolean, immediate: Boolean = false) {}
    val speed: ActionSpeed get() = ActionSpeed.STABLE
    /** When true, reverts VisualFrame/tap freshness checks to strict event-timestamp equality. */
    val strictFreshness: Boolean get() = false
    /** Numeric-only accessibility event counters (never contains package names or screen text). */
    fun eventMetrics(): Map<String, Long> = emptyMap()
    fun readiness(): Readiness

    /** Monotonic time of the latest window, content or scroll event: the settle wait watches it. */
    fun lastEventMs(): Long
    /** Wake on a new event or the deadline. Timeouts preserve polling on quiet screens. */
    suspend fun awaitChange(clock: Clock, after: Long, timeoutMs: Long) = clock.sleep(timeoutMs)

    /** The whole display in dp, without reading any window. */
    fun displaySizeDp(): Point

    /** The app of the active window, without reading its content. */
    fun transientMessages(pkg: String): List<String> = emptyList()
    fun matchesFocus(item: ScreenItem, field: TextField): Boolean = item.ref != null && item.ref == field.ref
    fun activePackage(): String?
    /** Package-only verification. Never authorize capture or input with this weaker signal. */
    fun foregroundMatches(pkg: String): Boolean = activePackage() == pkg

    /** The apps of every window on the screen (split screen, dialogs over an app), without reading their content. */
    fun visiblePackages(): Set<String>

    suspend fun snapshot(): ScreenSnapshot?

    /** Returns how the tap went out (`click_action` or `gesture`), or null when it could not be delivered. */
    suspend fun tap(x: Double, y: Double, kind: TapKind, target: ScreenItem?): String?

    suspend fun swipe(fromX: Double, fromY: Double, toX: Double, toY: Double, durationMs: Long, fling: Boolean = false): Boolean

    suspend fun global(action: GlobalAction): Boolean

    /** Scrolls the largest scrollable view; false when there is none or it would not move. */
    suspend fun scroll(forward: Boolean): Boolean
    fun touchEpoch(): Long = 0
    fun inputEpoch(): Long = 0
    suspend fun scrollList(window: Int, path: String, touch: Long): Boolean = false

    suspend fun launcherApps(): List<LauncherApp>

    suspend fun launch(app: LauncherApp): Boolean

    /** Tier-0 zero-read bypass: opens an allow-listed Android Settings page directly via system Intent. */
    suspend fun openRoute(route: DirectRoute, uri: String): Boolean = false
    suspend fun openPage(page: SystemPage): Boolean = false

    /** Packages of the default launcher (Home). */
    fun homePackages(): Set<String>

    suspend fun screenshot(request: ShotRequest): Screenshot
    suspend fun recognize(image: Screenshot.Jpeg, region: OcrRegion): List<ScreenItem>? = null
    fun rotation(): Int = 0
    fun windowId(): Int = 0

    suspend fun focusedField(): TextField?

    /** The same field read again, or null when it went away. */
    suspend fun reread(field: TextField): TextField?

    suspend fun setText(field: TextField, value: String, caret: Int): Boolean

    suspend fun paste(field: TextField, text: String, replaceAll: Boolean): Boolean

    /** Through the accessibility input method (Android 13+). */
    suspend fun imeCommit(field: TextField, text: String, replaceAll: Boolean): Boolean

    /** Returns how Enter went out, or null when the field takes no Enter. */
    suspend fun enter(field: TextField): String?

    /** Returns how the key went out, or null when this phone cannot press it. */
    suspend fun key(action: KeyAction, field: TextField?): String?
}
