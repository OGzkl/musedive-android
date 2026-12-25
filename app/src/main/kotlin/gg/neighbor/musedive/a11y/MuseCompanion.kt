package gg.neighbor.musedive.a11y

import android.app.KeyguardManager
import gg.neighbor.musedive.ui.MainActivity
import gg.neighbor.musedive.ui.theme.AdaptiveLayout
import gg.neighbor.musedive.talk.TalkTrigger
import gg.neighbor.musedive.AppStatus
import android.accessibilityservice.AccessibilityServiceInfo
import android.widget.Toast
import android.content.*
import android.graphics.*
import android.os.PowerManager
import android.os.SystemClock
import android.view.*
import android.view.WindowManager.LayoutParams as Params
import gg.neighbor.musedive.R
import gg.neighbor.musedive.core.cue.TalkPhase
import gg.neighbor.musedive.link.MuseLinkService
import gg.neighbor.musedive.museDive
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal class MuseCompanion(
    private val service: PilotAccessibilityService,
    private val linked: () -> Boolean = { service.museDive.pairing.paired.value && MuseLinkService.running.value &&
        service.museDive.status.link.value == AppStatus.Link.Ready },
) : android.widget.FrameLayout(service) {
    private val video = gg.neighbor.musedive.ui.MotionView(service, loop = true)
    init {
        setWillNotDraw(false)
        addView(video, LayoutParams(1, 1, Gravity.CENTER))
    }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val size = (minOf(measuredWidth, measuredHeight) * .86f).toInt()
        val exact = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY)
        video.measure(exact, exact)
    }
    private val app = service.museDive
    private val wm = service.getSystemService(WindowManager::class.java)
    private val display = DisplayInfo(service)
    private val position = service.getSharedPreferences("avatar_position", Context.MODE_PRIVATE)
    private var fx = position.getFloat("x", 1f)
    private var fy = position.getFloat("y", .23f)
    private val flagsBase = Params.FLAG_NOT_FOCUSABLE or Params.FLAG_NOT_TOUCH_MODAL or Params.FLAG_HARDWARE_ACCELERATED
    private val params = Params(0, 0, Params.TYPE_ACCESSIBILITY_OVERLAY, flagsBase, PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.TOP or Gravity.LEFT
        title = "MuseHand avatar"
    }
    private val scope = MainScope()
    private val screen = MutableStateFlow(true)
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            screen.value = intent.action != Intent.ACTION_SCREEN_OFF &&
                !service.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        }
    }

    fun start() {
        scope.launch { app.motion.overlay.collect { video.show(it) } }
        scope.launch { app.pairing.portrait.face.collect { invalidate() } }
        screen.value = service.getSystemService(PowerManager::class.java).isInteractive &&
            !service.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        service.registerReceiver(receiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        })
        val visibility = combine(app.prefs.agreed, app.pairing.paired, MuseLinkService.running,
            screen) { _, _, _, _ -> Unit }
        val control = combine(app.prefs.policy, app.status.working, app.journal.dock) { _, _, _ -> Unit }
        scope.launch {
            combine(visibility, control, app.status.link) { _, _, _ -> Unit }
                .collect { refresh() }
        }
    }

    fun stop() {
        filterKeys(false)
        scope.cancel()
        service.unregisterReceiver(receiver)
        hide()
    }

    fun hide() {
        removeCallbacks(openMenu)
        menu?.dismiss()
        touching = false
        moving = false
        if (parent != null) wm.removeViewImmediate(this)
    }

    private var paused = false
    private var working = false
    private var touching = false
    private val shortcut = VolumeShortcut()
    private val busy get() = app.status.working.value
    internal val ownerTouching get() = touching
    private var filtering = false

    private fun filterKeys(enable: Boolean) {
        if (filtering == enable) return
        shortcut.reset()
        val info = service.serviceInfo ?: return
        val mask = AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        info.flags = if (enable) info.flags or mask else info.flags and mask.inv()
        try {
            service.serviceInfo = info
            filtering = enable
        } catch (_: SecurityException) {
            // An unavailable key shortcut must not break the touch control.
            filtering = false
        }
    }

    fun handleKey(event: KeyEvent) {
        if (!filtering || event.action != KeyEvent.ACTION_DOWN) return
        if (event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) shortcut.reset()
        else if (shortcut.down(event.eventTime, event.repeatCount)) takeOver()
    }

    private fun takeOver() {
        if (!busy || !linked() || app.prefs.policy.value.paused) return
        app.prefs.setPaused(true)
        app.actionGate.expireAll()
        service.edgeLight.clear()
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        refresh()
        Toast.makeText(service, "已停止操作，现在由你控制", Toast.LENGTH_SHORT).show()
    }

    internal fun update(enabled: Boolean, phase: TalkPhase, working: Boolean) {
        screen.value = enabled
        app.status.talk.value = phase
        app.status.working.value = working
        refresh()
    }

    private fun refresh() {
        paused = app.prefs.policy.value.paused
        val enabled = screen.value && app.prefs.agreed.value && linked()
        val wasWorking = working
        working = enabled && busy && !paused
        // The overlay observes only the initial outside down. It never intercepts the app's gesture.
        params.flags = if (working) flagsBase or Params.FLAG_WATCH_OUTSIDE_TOUCH else flagsBase
        filterKeys(working)
        if (!enabled || (!working && !app.journal.dock.value)) return hide()
        if (wasWorking != working) {
            held = touching
            moving = false
            removeCallbacks(openMenu)
            menu?.dismiss()
        }
        contentDescription = service.getString(when {
            working -> R.string.avatar_takeover
            paused -> R.string.avatar_paused
            else -> R.string.dock_hint
        })
        place()
        if (parent == null) {
            try {
                wm.addView(this, params)
            } catch (_: WindowManager.BadTokenException) {
                return // The service can lose its overlay token during unbind.
            }
        }
        hintIfNeeded()
        invalidate()
    }

    private fun hintIfNeeded() {
        if (!working && !position.getBoolean("dock_hint", false)) {
            position.edit().putBoolean("dock_hint", true).apply()
            Toast.makeText(service, R.string.dock_hint, Toast.LENGTH_SHORT).show()
        }
        if (working && !position.getBoolean("takeover_hint", false)) {
            position.edit().putBoolean("takeover_hint", true).apply()
            Toast.makeText(service, "点击悬浮角色，随时中断", Toast.LENGTH_SHORT).show()
        }
    }

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun travelHeight(height: Int) =
        (height - params.height - minOf(dp(112), height / 4)).coerceAtLeast(1)

    private fun place(dx: Float = 0f, dy: Float = 0f) {
        val size = display.sizePx()
        val shortSide = minOf(size.x, size.y) / resources.displayMetrics.density
        params.width = dp(AdaptiveLayout.overlayDp(shortSide, working))
        params.height = params.width
        val w = (size.x - params.width - dp(16)).coerceAtLeast(1)
        val h = travelHeight(size.y)
        fx = (fx + dx / w).coerceIn(0f, 1f)
        fy = (fy + dy / h).coerceIn(0f, 1f)
        params.x = if (working || moving) dp(8) + (fx * w).toInt() else if (fx < .5f) 0 else size.x - params.width
        params.y = dp(8) + (fy * h).toInt()
        if (parent != null) wm.updateViewLayout(this, params)
    }

    override fun onConfigurationChanged(config: android.content.res.Configuration) {
        super.onConfigurationChanged(config)
        DisplayInfo.Cache.invalidate()
        place()
    }

    private var x0 = 0f
    private var y0 = 0f
    private var moving = false
    private val slop = ViewConfiguration.get(service).scaledTouchSlop
    private var held = false

    /** Check the actual window after relayout, including system bar offsets. */
    suspend fun makeRoom(x: Float, y: Float, endX: Float, endY: Float): Boolean {
        if (busy != working || paused != app.prefs.policy.value.paused) refresh()
        if (paused || touching) return false
        if (parent == null) return true
        val loc = IntArray(2)
        fun hits(left: Int, top: Int) = crossesAvatar(x, y, endX, endY, left, top,
            params.width, params.height, dp(8))
        repeat(8) {
            if (touching || paused || !scope.isActive) return false
            if (parent == null) return true
            if (isAttachedToWindow && isLaidOut && !isLayoutRequested && width == params.width) {
                getLocationOnScreen(loc)
                if (!hits(loc[0], loc[1])) return true
                val size = display.sizePx()
                val dx = loc[0] - params.x
                val dy = loc[1] - params.y
                val candidates = listOf(1f - fx to fy, 0f to 0f, 1f to 0f, 0f to 1f, 1f to 1f)
                val next = candidates.firstOrNull { (u, v) ->
                    !hits(dx + dp(8) + (u * (size.x - params.width - dp(16))).toInt(),
                        dy + dp(8) + (v * travelHeight(size.y)).toInt())
                } ?: return false
                fx = next.first
                fy = next.second
                place()
            }
            delay(20)
        }
        return false
    }

    init {
        setOnClickListener {
            when {
                working -> takeOver()
                paused -> showActions()
                linked() && !busy -> TalkTrigger.press(service)
            }
        }
        setOnLongClickListener {
            if (working || busy) false else {
                held = true
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                showActions()
                true
            }
        }
    }

    private var menu: DockMenu? = null
    private val openMenu = Runnable { if (!working && touching && !moving && isAttachedToWindow) performLongClick() }

    private fun showActions() {
        if (menu != null || working || !linked() || !app.journal.dock.value) return
        val actions = mutableListOf<Pair<Int, () -> Unit>>()
        if (paused) actions.add(R.string.action_resume to {
            if (!busy && screen.value && app.prefs.agreed.value) app.prefs.setPaused(false)
        })
        actions.add(R.string.dock_open to {
            service.startActivity(Intent(service, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        })
        actions.add(R.string.dock_hide to { app.journal.dock.value = false; refresh() })
        val dialog = DockMenu(service, actions) { !busy && screen.value && linked() }
        dialog.setOnDismissListener { menu = null }
        try { dialog.show(); menu = dialog } catch (_: WindowManager.BadTokenException) { }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            if (working && busy && event.deviceId > 0 && event.device?.isVirtual == false &&
                event.isFromSource(android.view.InputDevice.SOURCE_TOUCHSCREEN)) service.externalTouch()
            return false
        }
        touching = event.actionMasked != MotionEvent.ACTION_UP && event.actionMasked != MotionEvent.ACTION_CANCEL
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                x0 = event.rawX
                y0 = event.rawY
                moving = false
                held = false
                if (!working) postDelayed(openMenu, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                if (event.actionMasked == MotionEvent.ACTION_UP) removeCallbacks(openMenu)
                if (held) return true
                val dx = event.rawX - x0
                val dy = event.rawY - y0
                if (moving || dx * dx + dy * dy > slop * slop) {
                    removeCallbacks(openMenu)
                    moving = true
                    place(dx, dy)
                    x0 = event.rawX
                    y0 = event.rawY
                }
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    if (moving) {
                        moving = false
                        place()
                        position.edit().putFloat("x", fx).putFloat("y", fy).apply()
                    } else performClick()
                }
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(openMenu)
                moving = false
                held = true
            }
        }
        return true
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val bounds = RectF()
    private val clip = Path()

    override fun onDraw(canvas: Canvas) {
        val side = width.toFloat()
        val r = side * .43f
        val c = side / 2
        val face = app.pairing.portrait.face.value
        paint.color = Color.WHITE
        canvas.drawCircle(c, c, r + dp(2), paint)
        paint.color = Color.rgb(245, 215, 180)
        canvas.drawCircle(c, c, r, paint)
        if (face != null) {
            val scale = 2 * r / maxOf(face.width, face.height)
            val w = face.width * scale / 2
            val h = face.height * scale / 2
            bounds.set(c - w, c - h, c + w, c + h)
            clip.reset()
            clip.addCircle(c, c, r, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(clip)
            canvas.drawBitmap(face, null, bounds, paint)
            canvas.restore()
        } else {
            paint.color = Color.rgb(65, 43, 32)
            canvas.drawCircle(c - r * .34f, c, r * .09f, paint)
            canvas.drawCircle(c + r * .34f, c, r * .09f, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = r * .06f
            canvas.drawArc(c-r*.2f, c+r*.08f, c+r*.2f, c+r*.32f, 15f, 150f, false, paint)
            paint.style = Paint.Style.FILL
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val side = width.toFloat()
        val c = side / 2
        if (!working) {
            if (paused) {
                paint.color = 0xffb45a00.toInt()
                canvas.drawCircle(side*.8f, side*.8f, side*.13f, paint)
                paint.color = Color.WHITE
                for (x in listOf(.75f, .82f))
                    canvas.drawRect(side*x, side*.74f, side*(x+.035f), side*.86f, paint)
            }
            return
        }
        val accent = 0xffcd283e.toInt()
        paint.color = accent
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = side * .04f
        paint.alpha = 170 + (80 * kotlin.math.sin(SystemClock.uptimeMillis() * .005)).toInt()
        postInvalidateDelayed(40)
        canvas.drawCircle(c, c, side * .46f, paint)
        paint.style = Paint.Style.FILL
        val b = side * .8f
        val s = side * .064f
        paint.color = Color.WHITE
        canvas.drawCircle(b, b, s * 2.6f, paint)
        paint.color = accent
        canvas.drawCircle(b, b, s * 2.2f, paint)
        paint.color = Color.WHITE
        canvas.drawRoundRect(b-s, b-s, b+s, b+s, s*.2f, s*.2f, paint)
    }
}
