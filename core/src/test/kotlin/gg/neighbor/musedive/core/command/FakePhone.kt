// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

/** Virtual time: sleeping moves the clock forward at once. */
class FakeClock(var now: Long = 1_000) : Clock {
    override fun nowMs() = now
    override suspend fun sleep(ms: Long) {
        now += ms.coerceAtLeast(1)
    }
}

/**
 * A phone in memory: a screen of items per app, a focused field, and actions that change them. Every change is
 * stamped as an accessibility event at the current virtual time.
 */
class FakePhone(val clock: FakeClock) : PhoneActions {
    override var speed = ActionSpeed.STABLE
    var accessibility = true
    var imeAccess = true
    var items = mutableListOf<ScreenItem>()
    var pkg: String? = "com.example.app"
    var lastEvent = 0L
    var field: TextField? = null
    var onTap: (Double, Double) -> Unit = { _, _ -> }
    var taps = mutableListOf<Pair<Double, Double>>()
    var globals = mutableListOf<GlobalAction>()
    var setTextWorks = true
    var pasteWorks = true
    /** What a field does to set_text (e.g. a phone-number field that formats its input). */
    var transform: (String) -> String = { it }
    var apps = listOf(LauncherApp("Settings", "com.android.settings"), LauncherApp("Chrome", "com.android.chrome"))
    var launched = mutableListOf<String>()
    var enterSent = 0
    var shot: Screenshot = Screenshot.Jpeg(byteArrayOf(1, 2, 3), 320, 640)
    /** When set, screenshots depend on the size and quality asked for; every request is noted in [shotsAsked]. */
    var shooter: ((maxSide: Int, quality: Double) -> Screenshot)? = null
    val shotsAsked = mutableListOf<Pair<Int, Double>>()
    /** Packages of every visible window; the active one by default. */
    var visible: Set<String>? = null

    fun show(vararg texts: Pair<String, Pair<Double, Double>>) {
        items = texts.map { (t, c) -> ScreenItem(t, c.first - 40, c.second - 10, c.first + 40, c.second + 10) }.toMutableList()
        changed()
    }

    fun changed() {
        lastEvent = clock.now
    }

    override fun readiness() = Readiness(accessibility, 35, true, imeAccess)
    override fun lastEventMs() = lastEvent
    override fun displaySizeDp() = Point(411.0, 914.0)
    override fun activePackage() = pkg
    override fun visiblePackages() = visible ?: setOfNotNull(pkg)
    override suspend fun snapshot() = ScreenSnapshot(411.0, 914.0, items.toList(), pkg, field != null, visiblePackages())

    override suspend fun tap(x: Double, y: Double, kind: TapKind, target: ScreenItem?): String {
        taps += x to y
        onTap(x, y)
        return if (target != null) "click_action" else "gesture"
    }

    override suspend fun swipe(fromX: Double, fromY: Double, toX: Double, toY: Double, durationMs: Long, fling: Boolean): Boolean {
        items = items.map { it.copy(top = it.top - 100, bottom = it.bottom - 100) }.toMutableList()
        changed()
        return true
    }

    override suspend fun global(action: GlobalAction): Boolean {
        globals += action
        if (action == GlobalAction.HOME) {
            pkg = "com.android.launcher"
            show("Phone" to (50.0 to 800.0))
        } else if (action == GlobalAction.BACK) {
            show("Previous" to (200.0 to 100.0))
        }
        return true
    }

    override suspend fun scroll(forward: Boolean) = swipe(0.0, 0.0, 0.0, 0.0, 300)
    override suspend fun launcherApps() = apps
    override suspend fun launch(app: LauncherApp): Boolean {
        launched += app.packageName
        pkg = app.packageName
        show(app.label to (200.0 to 60.0))
        return true
    }

    override fun homePackages() = setOf("com.android.launcher")
    var rotationValue = 0
    var windowValue = 1
    var captures = 0
    override fun rotation() = rotationValue
    override fun windowId() = windowValue
    override suspend fun screenshot(request: ShotRequest): Screenshot {
        captures++
        return request.fit { side, quality ->
            shotsAsked += side to quality
            shooter?.invoke(side, quality) ?: shot
        }
    }
    override suspend fun focusedField() = field
    override suspend fun reread(field: TextField) = this.field

    override suspend fun setText(field: TextField, value: String, caret: Int): Boolean {
        if (!setTextWorks) return false
        this.field = field.copy(text = transform(value), selectionStart = caret, selectionEnd = caret)
        changed()
        return true
    }

    override suspend fun paste(field: TextField, text: String, replaceAll: Boolean): Boolean {
        if (!pasteWorks) return false
        val edit = TextInsert.apply(field, text, replaceAll)
        this.field = field.copy(text = edit.value, selectionStart = edit.caret, selectionEnd = edit.caret)
        changed()
        return true
    }

    override suspend fun imeCommit(field: TextField, text: String, replaceAll: Boolean) = paste(field, text, replaceAll)

    override suspend fun enter(field: TextField): String {
        enterSent++
        changed()
        return "ime_action"
    }

    override suspend fun key(action: KeyAction, field: TextField?): String? = when (action) {
        KeyAction.Backspace -> field?.let { f -> TextInsert.backspace(f)?.let { setText(f, it.value, it.caret); "set_text" } }
        else -> null
    }
}
