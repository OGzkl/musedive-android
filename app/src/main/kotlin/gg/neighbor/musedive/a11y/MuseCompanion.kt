package gg.neighbor.musedive.a11y

import android.app.KeyguardManager
import android.app.AlertDialog
import android.accessibilityservice.AccessibilityServiceInfo
import android.widget.Toast
import android.content.*
import android.graphics.*
import android.os.PowerManager
import android.os.SystemClock
import android.view.*
import android.view.WindowManager.LayoutParams as Params
import gg.neighbor.musedive.R
import gg.neighbor.musedive.avatar.*
import gg.neighbor.musedive.core.cue.TalkPhase
import gg.neighbor.musedive.link.MuseLinkService
import gg.neighbor.musedive.museDive
import gg.neighbor.musedive.talk.TalkTrigger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal class MuseCompanion(private val service: PilotAccessibilityService) : View(service) {
    private val app = service.museDive
    private val wm = service.getSystemService(WindowManager::class.java)
    private val display = DisplayInfo(service)
    private val position = service.getSharedPreferences("avatar_position", Context.MODE_PRIVATE)
    private var fx = position.getFloat("x", 1f)
    private var fy = position.getFloat("y", .23f)
    private var tucked = position.getBoolean("tucked", false)
    private var peeking = false
    private var suppressed = false
    private val flagsBase = Params.FLAG_NOT_FOCUSABLE or Params.FLAG_NOT_TOUCH_MODAL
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
        scope.launch { app.pairing.portrait.face.collect { invalidate() } }
        screen.value = service.getSystemService(PowerManager::class.java).isInteractive &&
            !service.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        service.registerReceiver(receiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        })
        val visibility = combine(app.prefs.agreed, app.pairing.paired, MuseLinkService.running,
            app.status.appInFront, screen) { _, _, _, _, _ -> Unit }
        val control = combine(app.prefs.policy, app.prefs.showTaskAvatar, app.status.localTasks,
            app.status.working) { _, _, _, _ -> Unit }
        scope.launch {
            combine(visibility, control, app.prefs.showAvatar, app.status.talk) { _, _, _, _ -> Unit }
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
        menu?.dismiss()
        touching = false
        pressedBusy = false
        removeCallbacks(longPress)
        if (parent != null) wm.removeViewImmediate(this)
    }

    private var look = MuseLook(MuseMode.IDLE)
    private var paused = false
    private var working = false
    private var touching = false
    private var takeover = false
    private var menu: AlertDialog? = null
    private var cooldown: Job? = null
    private val shortcut = VolumeShortcut()
    private val busy get() = app.status.working.value || app.status.localTasks.value > 0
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
        if (app.prefs.policy.value.paused) return
        takeover = true
        app.prefs.setPaused(true)
        app.actionGate.expireAll()
        service.edgeLight.clear()
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        refresh()
        Toast.makeText(service, "已停止操作，现在由你控制", Toast.LENGTH_SHORT).show()
    }

    private fun showMenu() {
        if (menu != null) return
        val dialog = AlertDialog.Builder(service, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle("已暂停屏幕控制")
            .setMessage("恢复后只接收新指令，不会重新执行已中断的任务。")
            .setNegativeButton("保持暂停", null)
            .setPositiveButton("恢复控制") { _, _ ->
                if (screen.value && app.prefs.agreed.value && !busy) app.prefs.setPaused(false)
                else Toast.makeText(service, "请等待当前任务停止", Toast.LENGTH_SHORT).show()
            }.create()
        dialog.window?.setType(Params.TYPE_ACCESSIBILITY_OVERLAY)
        dialog.setOnDismissListener { menu = null }
        try {
            dialog.show()
            menu = dialog
        } catch (_: WindowManager.BadTokenException) { /* Service unbound. */ }
    }

    internal fun update(enabled: Boolean, resident: Boolean, phase: TalkPhase, working: Boolean) {
        screen.value = enabled
        app.prefs.setAvatar(resident)
        app.status.talk.value = phase
        app.status.working.value = working
        refresh()
    }

    private fun refresh() {
        paused = app.prefs.policy.value.paused
        if (!paused) {
            takeover = false
            menu?.dismiss()
        }
        val enabled = screen.value && app.prefs.agreed.value
        val linked = app.pairing.paired.value && MuseLinkService.running.value
        val resident = app.prefs.showAvatar.value
        val phase = app.status.talk.value
        if (busy || paused) {
            cooldown?.cancel()
            cooldown = null
            working = busy && !paused
        } else if (working && cooldown == null) {
            cooldown = scope.launch {
                delay(800)
                working = false
                cooldown = null
                refresh()
            }
        }
        filterKeys(enabled && working)
        if (!enabled || (!linked && !working && !takeover) ||
            (app.status.appInFront.value && !working && !takeover)) return hide()
        val active = phase != TalkPhase.IDLE
        if (!resident && tucked) setTucked(false)
        if (!active || resident) suppressed = false
        val visible = when {
            paused -> resident || (takeover && app.prefs.showTaskAvatar.value)
            working -> resident || app.prefs.showTaskAvatar.value
            else -> !suppressed && (resident || active)
        }
        if (!visible) return hide()
        peeking = tucked && !active && !working && !paused
        if (working || paused) removeCallbacks(longPress)
        look = MuseLook(when (phase) {
            TalkPhase.IDLE -> if (working) MuseMode.THINKING else MuseMode.IDLE
            TalkPhase.PREPARING -> MuseMode.BOOT
            TalkPhase.LISTENING -> MuseMode.LISTENING
            TalkPhase.ANSWERING -> MuseMode.SPEAKING
            else -> MuseMode.THINKING
        }, working)
        contentDescription = service.getString(when {
            working -> R.string.avatar_takeover
            paused -> R.string.avatar_paused
            peeking -> R.string.avatar_show
            phase == TalkPhase.LISTENING -> R.string.home_send
            else -> R.string.home_talk
        })
        params.width = dp(if (working || paused) 84 else if (active) 124 else if (peeking) 48 else 84)
        params.height = params.width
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
        if (working && !position.getBoolean("takeover_hint", false)) {
            position.edit().putBoolean("takeover_hint", true).apply()
            Toast.makeText(service, "点击悬浮角色，随时中断", Toast.LENGTH_SHORT).show()
        }
    }

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun place(dx: Float = 0f, dy: Float = 0f) {
        val size = display.sizePx()
        val w = (size.x - params.width - dp(16)).coerceAtLeast(1)
        val h = (size.y - params.height - dp(112)).coerceAtLeast(1)
        fx = (fx + dx / w).coerceIn(0f, 1f)
        fy = (fy + dy / h).coerceIn(0f, 1f)
        params.x = if (peeking) {
            if (fx < .5f) 0 else size.x - params.width
        } else dp(8) + (fx * w).toInt()
        params.y = dp(8) + (fy * h).toInt()
        if (parent != null) wm.updateViewLayout(this, params)
    }

    override fun onConfigurationChanged(config: android.content.res.Configuration) {
        super.onConfigurationChanged(config)
        place()
    }

    private var x0 = 0f
    private var y0 = 0f
    private var moving = false
    private val slop = ViewConfiguration.get(service).scaledTouchSlop
    private var held = false
    private val longPress = Runnable { if (!moving && isAttachedToWindow) performLongClick() }

    private fun setTucked(value: Boolean) {
        tucked = value
        position.edit().putBoolean("tucked", value).putFloat("x", fx).putFloat("y", fy).apply()
    }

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
                        dy + dp(8) + (v * (size.y - params.height - dp(112))).toInt())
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
            when (avatarAction(app.prefs.policy.value.paused, working || busy || pressedBusy, peeking)) {
                AvatarAction.TAKE_OVER -> takeOver()
                AvatarAction.PAUSE_MENU -> showMenu()
                AvatarAction.SHOW -> { setTucked(false); refresh() }
                AvatarAction.TALK -> TalkTrigger.press(service)
            }
        }
        setOnLongClickListener {
            if (working || busy || paused) return@setOnLongClickListener false
            held = true
            suppressed = true
            setTucked(false)
            app.prefs.setAvatar(false)
            hide()
            true
        }
    }

    private var pressedBusy = false
    override fun onTouchEvent(event: MotionEvent): Boolean {
        touching = event.actionMasked != MotionEvent.ACTION_UP && event.actionMasked != MotionEvent.ACTION_CANCEL
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                x0 = event.rawX
                y0 = event.rawY
                moving = false
                held = false
                pressedBusy = working || busy
                if (!pressedBusy && !paused) postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                if (held) return true
                val dx = event.rawX - x0
                val dy = event.rawY - y0
                if (moving || dx * dx + dy * dy > slop * slop) {
                    removeCallbacks(longPress)
                    if (peeking) {
                        setTucked(false)
                        refresh()
                    }
                    moving = true
                    place(dx, dy)
                    x0 = event.rawX
                    y0 = event.rawY
                }
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    removeCallbacks(longPress)
                    if (moving) {
                        val edge = event.rawX <= dp(28) || event.rawX >= display.sizePx().x - dp(28)
                        setTucked(edge && !paused && !working && look.mode == MuseMode.IDLE)
                        refresh()
                    } else performClick()
                    pressedBusy = false
                }
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                pressedBusy = false
                removeCallbacks(longPress)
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
        if (working || paused) {
            val accent = if (paused) 0xffb45a00.toInt() else 0xffcd283e.toInt()
            paint.color = accent
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = side * .04f
            if (working) {
                paint.alpha = 170 + (80 * kotlin.math.sin(SystemClock.uptimeMillis() * .005)).toInt()
                postInvalidateDelayed(40)
            }
            canvas.drawCircle(c, c, side * .46f, paint)
            paint.style = Paint.Style.FILL
            val b = side * .8f
            val s = side * .064f
            paint.color = Color.WHITE
            canvas.drawCircle(b, b, s * 2.6f, paint)
            paint.color = accent
            canvas.drawCircle(b, b, s * 2.2f, paint)
            paint.color = Color.WHITE
            if (paused) {
                canvas.drawRect(b-s, b-s, b-s*.3f, b+s, paint)
                canvas.drawRect(b+s*.3f, b-s, b+s, b+s, paint)
            } else canvas.drawRoundRect(b-s, b-s, b+s, b+s, s*.2f, s*.2f, paint)
        } else if (!peeking) {
            paint.color = Color.WHITE
            canvas.drawCircle(side*.8f, side*.8f, side*.092f, paint)
            paint.color = when (look.mode) {
                MuseMode.LISTENING -> Color.rgb(36, 122, 236)
                MuseMode.SPEAKING -> Color.rgb(158, 85, 210)
                MuseMode.THINKING, MuseMode.BOOT -> Color.rgb(221, 137, 40)
                else -> Color.rgb(41, 165, 101)
            }
            canvas.drawCircle(side*.8f, side*.8f, side*.068f, paint)
        }
    }
}
