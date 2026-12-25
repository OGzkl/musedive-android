package gg.neighbor.musedive.a11y

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams as Params
import gg.neighbor.musedive.museDive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.sin

/** One main-thread window shared by local navigation and link actions. */
internal class EdgeLight(private val service: PilotAccessibilityService) {
    private val main = Handler(Looper.getMainLooper())
    private var owner: Any? = null
    private var view: EdgeBand? = null
    private var suppressed = 0
    private val remove = Runnable { clear() }
    private val windows get() = service.getSystemService(WindowManager::class.java)

    fun signal(source: Any, active: Boolean, immediate: Boolean) {
        main.post {
            if (!active && source !== owner) return@post
            main.removeCallbacks(remove)
            if (!active) {
                if (immediate) clear() else {
                    view?.release()
                    main.postDelayed(remove, 600)
                }
                return@post
            }
            if (PilotAccessibilityService.current !== service || service.museDive.prefs.policy.value.paused ||
                !service.museDive.prefs.agreed.value) return@post
            owner = source
            val band = view ?: EdgeBand(service).also {
                if (suppressed > 0) it.alpha = 0f
                if (runCatching { windows.addView(it, params()) }.isFailure) {
                    owner = null
                    return@post
                }
                view = it
            }
            band.pulse()
        }
    }

    /** Hide by alpha, without changing the active window or rebuilding the overlay during capture. */
    suspend fun <T> withoutGlow(block: suspend () -> T): T = withContext(Dispatchers.Main.immediate) {
        suppressed++
        try {
            view?.let { band ->
                val visible = band.alpha > 0f && !band.isVisuallyGone()
                band.alpha = 0f
                if (visible) awaitFrames(2)
            }
            block()
        } finally {
            if (--suppressed == 0) view?.alpha = 1f
        }
    }

    /** Wait up to [frames] VSync commits so SurfaceFlinger latches the transparent overlay (16-33 ms vs fixed 50 ms). */
    private suspend fun awaitFrames(frames: Int) {
        withTimeoutOrNull(45L) {
            repeat(frames) {
                suspendCancellableCoroutine<Unit> { cont ->
                    val choreographer = Choreographer.getInstance()
                    val callback = Choreographer.FrameCallback { if (cont.isActive) cont.resume(Unit) }
                    choreographer.postFrameCallback(callback)
                    cont.invokeOnCancellation { choreographer.removeFrameCallback(callback) }
                }
            }
        }
    }

    fun clear() {
        main.removeCallbacks(remove)
        owner = null
        view?.let {
            it.alpha = 0f
            runCatching { windows.removeViewImmediate(it) }
        }
        view = null
    }

    companion object {
        fun params() = Params(Params.MATCH_PARENT, Params.MATCH_PARENT, Params.TYPE_ACCESSIBILITY_OVERLAY,
            Params.FLAG_NOT_TOUCHABLE or Params.FLAG_NOT_FOCUSABLE or Params.FLAG_NOT_TOUCH_MODAL or
                Params.FLAG_LAYOUT_IN_SCREEN or Params.FLAG_LAYOUT_NO_LIMITS or Params.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            title = "MuseDive.EdgeLight"
            if (Build.VERSION.SDK_INT >= 30) {
                setFitInsetsTypes(0)
                layoutInDisplayCutoutMode = Params.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode = Params.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }
}

/** Transparent centre, soft inward bloom and two opposing highlights at constant perimeter speed. */
internal class EdgeBand(context: Context) : View(context) {
    private val dp = resources.displayMetrics.density
    private val outline = Path()
    private val segment = Path()
    private val track = PathMeasure()
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val widths = floatArrayOf(29f, 22f, 16f, 11f, 7f, 4.5f, 2.6f)
    private val opacity = intArrayOf(8, 13, 20, 30, 48, 84, 245)
    private val start = SystemClock.uptimeMillis()
    private var beat = start
    private var end = 0L
    private var animate = ValueAnimator.areAnimatorsEnabled()
    private var gradient: Shader? = null

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        isFocusable = false
        isClickable = false
    }

    fun isVisuallyGone(): Boolean =
        animate && end != 0L && SystemClock.uptimeMillis() >= end + 320L

    fun pulse() {
        beat = SystemClock.uptimeMillis()
        end = 0L
        animate = ValueAnimator.areAnimatorsEnabled()
        invalidate()
    }

    fun release() {
        end = maxOf(SystemClock.uptimeMillis() + 120, beat + 240)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        rebuild(w, h)
    }

    override fun onApplyWindowInsets(insets: android.view.WindowInsets): android.view.WindowInsets {
        rebuild(width, height)
        return super.onApplyWindowInsets(insets)
    }

    private fun rebuild(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val inset = 1.65f * dp
        val radii = FloatArray(8) { i ->
            val radius = if (Build.VERSION.SDK_INT >= 31) rootWindowInsets?.getRoundedCorner(i / 2)?.radius else null
            ((radius?.toFloat() ?: (25f * dp)) - inset).coerceAtLeast(6f * dp)
        }
        outline.rewind()
        outline.addRoundRect(RectF(inset, inset, w - inset, h - inset), radii, Path.Direction.CW)
        track.setPath(outline, true)
        gradient = SweepGradient(w / 2f, h / 2f, intArrayOf(
            0xff51eeff.toInt(), 0xff408aff.toInt(), 0xffa779ff.toInt(), 0xff6355ff.toInt(),
            0xff47dfff.toInt(), 0xff32f0d6.toInt(), 0xff51eeff.toInt()), null)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val gain = if (!animate) 1f else if (end == 0L) 1f else (1f - (now - end) / 320f).coerceIn(0f, 1f)
        if (gain <= 0f || track.length <= 0f) return
        val phase = ((now - start) % 4200L) / 4200f
        val energy = if (!animate) 1f else .86f + .06f * sin(phase * 12.56637f) +
            .08f * (1f - (now - beat) / 420f).coerceAtLeast(0f)
        ink.shader = gradient
        for (i in widths.indices) {
            ink.strokeWidth = widths[i] * dp
            ink.alpha = (opacity[i] * gain * energy).toInt()
            canvas.drawPath(outline, ink)
        }
        if (!animate) return
        ink.shader = null
        ink.color = Color.WHITE
        val length = track.length
        for (side in 0..1) {
            val head = ((phase + side * .5f) % 1f) * length
            for (i in 1..5) {
                val tail = head - length * (.165f - .027f * i)
                segment.rewind()
                if (tail < 0) track.getSegment(length + tail, length, segment, true)
                track.getSegment(maxOf(0f, tail), head, segment, true)
                ink.strokeWidth = (3.5f - .34f * i) * dp
                ink.alpha = ((15 + 11 * i) * gain).toInt()
                canvas.drawPath(segment, ink)
            }
        }
        postInvalidateDelayed(32L)
    }
}