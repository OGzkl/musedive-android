package gg.neighbor.musedive.core.command

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class InputStopped : Exception()

/** One guard for the dispatcher, keyboard fallback methods, list reads and plan steps. */
internal open class CheckedInputs(private val delegate: PhoneActions, private val before: suspend () -> Unit) : PhoneActions by delegate {
    private suspend fun check() {
        currentCoroutineContext().ensureActive()
        before()
    }
    override suspend fun tap(x: Double, y: Double, kind: TapKind, target: ScreenItem?): String? {
        check()
        return delegate.tap(x, y, kind, target)
    }
    override suspend fun swipe(fromX: Double, fromY: Double, toX: Double, toY: Double, durationMs: Long, fling: Boolean): Boolean {
        check()
        return delegate.swipe(fromX, fromY, toX, toY, durationMs, fling)
    }
    override suspend fun global(action: GlobalAction): Boolean {
        check()
        return delegate.global(action)
    }
    override suspend fun scrollList(window: Int, path: String, touch: Long): Boolean {
        check()
        return delegate.scrollList(window, path, touch)
    }
    override suspend fun scroll(forward: Boolean): Boolean {
        check()
        return delegate.scroll(forward)
    }
    override suspend fun openRoute(route: DirectRoute, uri: String): Boolean {
        check()
        return delegate.openRoute(route, uri)
    }
    override suspend fun openPage(page: SystemPage): Boolean {
        check()
        return delegate.openPage(page)
    }
    override suspend fun launch(app: LauncherApp): Boolean {
        check()
        return delegate.launch(app)
    }
    override suspend fun setText(field: TextField, value: String, caret: Int): Boolean {
        check()
        return delegate.setText(field, value, caret)
    }
    override suspend fun paste(field: TextField, text: String, replaceAll: Boolean): Boolean {
        check()
        return delegate.paste(field, text, replaceAll)
    }
    override suspend fun imeCommit(field: TextField, text: String, replaceAll: Boolean): Boolean {
        check()
        return delegate.imeCommit(field, text, replaceAll)
    }
    override suspend fun enter(field: TextField): String? {
        check()
        return delegate.enter(field)
    }
    override suspend fun key(action: KeyAction, field: TextField?): String? {
        check()
        return delegate.key(action, field)
    }
}
