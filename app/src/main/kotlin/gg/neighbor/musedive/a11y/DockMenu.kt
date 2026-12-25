package gg.neighbor.musedive.a11y

import android.app.Dialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.*
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.WindowManager
import android.widget.*
import gg.neighbor.musedive.R
import gg.neighbor.musedive.museDive
import kotlin.math.roundToInt

/** Uses the accessibility overlay window only for the lifetime of an explicit long press. */
internal class DockMenu(context: Context, actions: List<Pair<Int, () -> Unit>>, allowed: () -> Boolean) :
    Dialog(context, android.R.style.Theme_Material_Dialog_NoActionBar) {
    private val resources = context.resources
    private val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private val ink = if (dark) Color.WHITE else 0xff152f35.toInt()
    private val muted = if (dark) 0xffb5c5c5.toInt() else 0xff55686a.toInt()
    private val surface = if (dark) 0xff162529.toInt() else 0xfffffcf7.toInt()
    private val soft = if (dark) 0xff263b40.toInt() else 0xffedf2f0.toInt()
    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()
    private fun shape(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        window?.apply {
            setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(.32f)
        }
        setCanceledOnTouchOutside(true)
        val portrait = context.museDive.pairing.portrait
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(18), dp(16), dp(10))
        }
        val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = shape(soft, 24)
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            val face = portrait.face.value
            if (face == null) setImageResource(R.mipmap.ic_musehand) else setImageBitmap(face)
        }, dp(46), dp(46))
        header.addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
            addView(TextView(context).apply {
                text = portrait.displayName.value ?: "Muse"
                textSize = 19f
                setTextColor(ink)
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            addView(TextView(context).apply {
                setText(R.string.dock_quick)
                textSize = 13f
                setTextColor(muted)
            })
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        panel.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) })
        for ((i, action) in actions.withIndex()) {
            val primary = i == 0
            val tint = if (primary) 0xff243330.toInt() else ink
            val row = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(56)
                setPadding(dp(16), dp(10), dp(14), dp(10))
                background = RippleDrawable(android.content.res.ColorStateList.valueOf(0x24000000),
                    shape(if (primary) 0xffffd5a6.toInt() else soft, 18), null)
                isFocusable = true
                setOnClickListener {
                    dismiss()
                    if (allowed()) action.second()
                }
            }
            row.addView(ImageView(context).apply {
                setImageResource(when (action.first) {
                    R.string.action_resume -> R.drawable.dock_play
                    R.string.dock_open -> R.drawable.dock_launch
                    else -> R.drawable.dock_close
                })
                setColorFilter(tint)
            }, dp(22), dp(22))
            row.addView(TextView(context).apply {
                setText(action.first)
                setTextColor(tint)
                textSize = 16f
                setPadding(dp(12), 0, 0, 0)
                if (primary) setTypeface(typeface, Typeface.BOLD)
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            panel.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })
        }
        panel.addView(TextView(context).apply {
            setText(R.string.dock_cancel)
            setTextColor(muted)
            textSize = 15f
            minimumHeight = dp(48)
            gravity = Gravity.CENTER
            isFocusable = true
            setOnClickListener { dismiss() }
        }, MATCH_PARENT, WRAP_CONTENT)
        setContentView(ScrollView(context).apply {
            background = shape(surface, 28)
            clipToOutline = true
            addView(panel)
        })
    }

    override fun onStart() {
        super.onStart()
        val available = resources.displayMetrics.widthPixels
        window?.setLayout(minOf((available * .88f).roundToInt(), dp(360)), WRAP_CONTENT)
    }
}
