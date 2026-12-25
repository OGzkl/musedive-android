package gg.neighbor.musedive.a11y

import android.app.KeyguardManager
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
        val allowed = combine(app.prefs.agreed, app.pairing.paired, MuseLinkService.running,
            app.status.appInFront, app.prefs.policy) { agreed, paired, running, front, policy ->
            agreed && paired && running && !front && !policy.paused
        }
        scope.launch {
            combine(allowed, screen, app.prefs.showAvatar, app.status.talk, app.status.working) {
                ok, awake, resident, phase, working -> update(ok && awake, resident, phase, working)
            }.collect()
        }
    }

    fun stop() {
        scope.cancel()
        service.unregisterReceiver(receiver)
        hide()
    }

    fun hide() {
        removeCallbacks(longPress)
        if (parent != null) wm.removeViewImmediate(this)
    }

    private var look = MuseLook(MuseMode.IDLE)
    fun update(allowed: Boolean, resident: Boolean, phase: TalkPhase, working: Boolean) {
        val active = phase != TalkPhase.IDLE
        if (!resident && tucked) setTucked(false)
        if (!active || resident) suppressed = false
        if (!allowed || suppressed || (!resident && !active)) return hide()
        peeking = tucked && !active
        look = MuseLook(when (phase) {
            TalkPhase.IDLE -> if (working) MuseMode.THINKING else MuseMode.IDLE
            TalkPhase.PREPARING -> MuseMode.BOOT
            TalkPhase.LISTENING -> MuseMode.LISTENING
            TalkPhase.ANSWERING -> MuseMode.SPEAKING
            else -> MuseMode.THINKING
        }, working)
        contentDescription = service.getString(when {
            peeking -> R.string.avatar_show
            phase == TalkPhase.LISTENING -> R.string.home_send
            else -> R.string.home_talk
        })
        params.flags = flagsBase or if (working) Params.FLAG_NOT_TOUCHABLE else 0
        params.width = dp(if (active) 124 else if (peeking) 48 else 84)
        params.height = params.width
        place()
        if (parent == null) {
            try {
                wm.addView(this, params)
            } catch (_: WindowManager.BadTokenException) {
                return // The service can lose its overlay token during unbind.
            }
        }
        invalidate()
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

    private fun refresh() {
        update(true, app.prefs.showAvatar.value, app.status.talk.value, app.status.working.value)
    }

    init {
        setOnClickListener {
            if (peeking) {
                setTucked(false)
                refresh()
            } else TalkTrigger.press(service)
        }
        setOnLongClickListener {
            held = true
            suppressed = true
            setTucked(false)
            app.prefs.setAvatar(false)
            hide()
            true
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                x0 = event.rawX
                y0 = event.rawY
                moving = false
                held = false
                postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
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
                        setTucked(edge && look.mode == MuseMode.IDLE)
                        refresh()
                    } else performClick()
                }
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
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
        if (!peeking) {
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
