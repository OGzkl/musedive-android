package gg.neighbor.musedive.ui

import android.content.Context
import android.graphics.Outline
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import java.io.File

/** Video stays transparent until its first frame. Never request audio focus or keep the display awake. */
internal class MotionView(context: Context, private val loop: Boolean = false,
    private val onFinished: () -> Unit = {},
    private val onStarted: (File) -> Unit = {}) : TextureView(context), TextureView.SurfaceTextureListener {
    private var clip: File? = null
    private var player: MediaPlayer? = null
    private var visible = false

    init {
        alpha = 0f
        isOpaque = false
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setOval(0, 0, width, height)
        }
        clipToOutline = true
        surfaceTextureListener = this
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun show(file: File?) {
        if (clip == file) return
        release()
        clip = file
        play()
    }

    private fun release() {
        animate().cancel()
        alpha = 0f
        val old = player
        player = null
        old?.release()
    }

    private fun play() {
        val file = clip ?: return
        if (!visible || player != null || !android.animation.ValueAnimator.areAnimatorsEnabled()) return
        val texture = surfaceTexture ?: return
        try {
            val mp = MediaPlayer()
            player = mp
            val surface = Surface(texture)
            try { mp.setSurface(surface) } finally { surface.release() }
            mp.setVolume(0f, 0f)
            mp.isLooping = loop
            mp.setOnCompletionListener {
                if (!loop && player === it) {
                    val ended = it
                    animate().alpha(0f).setDuration(320L).withEndAction {
                        if (player === ended) {
                            release()
                            onFinished()
                        }
                    }.start()
                }
            }
            mp.setOnErrorListener { p, _, _ ->
                if (player === p) release()
                true
            }
            mp.setOnPreparedListener { if (player === it) it.start() }
            mp.setOnInfoListener { p, what, _ ->
                if (p === player && what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                    if (loop) alpha = 1f
                    else animate().alpha(1f).setDuration(680L)
                        .setInterpolator(android.view.animation.AccelerateDecelerateInterpolator()).start()
                    onStarted(file)
                    if (gg.neighbor.musedive.BuildConfig.DEBUG)
                        android.util.Log.i("MHMotion", "render " + file.name.substringBefore('-') +
                            if (parent is gg.neighbor.musedive.a11y.MuseCompanion) " overlay" else " chat")
                }
                false
            }
            mp.setDataSource(file.path)
            mp.prepareAsync()
        } catch (_: Exception) { release() }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        visible = isVisible
        if (visible) play() else release()
    }

    override fun onSurfaceTextureAvailable(t: SurfaceTexture, w: Int, h: Int) = play()
    override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, w: Int, h: Int) = Unit
    override fun onSurfaceTextureUpdated(t: SurfaceTexture) = Unit
    override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean {
        release()
        return true
    }
    override fun onDetachedFromWindow() {
        visible = false
        release()
        super.onDetachedFromWindow()
    }
}
