package com.phoshdroid.app

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/** A single focus target. The dark backing keeps type legible over the skyline in day mode. */
internal fun Context.steamBanner(title: String, action: String, colors: HomeTheme, open: () -> Unit) = FrameLayout(this).apply {
    val density = resources.displayMetrics.density
    fun dp(size: Int) = (size * density).roundToInt()
    val sky = 0xff191931.toInt()
    val mint = colors.forDay(false).accent
    setBackgroundColor(sky)
    addView(ImageView(context).apply {
        setImageResource(R.drawable.home_arcade)
        scaleType = ImageView.ScaleType.FIT_END
    }, -1, -1)
    addView(View(context).apply {
        background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(sky, sky, 0xeb191931.toInt(), 0x00191931, 0x00191931))
    }, -1, -1)
    fun line(value: String, size: Int, color: Int) = TextView(context).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
        typeface = resources.getFont(R.font.jetbrains_mono_bold)
    }
    addView(LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(14), dp(12), dp(14))
        addView(line("OMDROID  /  GAMES", 11, mint))
        addView(line(title, if (resources.configuration.screenWidthDp >= 600) 26 else 20, 0xffffffff.toInt())
            .apply { setPadding(0, dp(3), 0, dp(12)) })
        addView(line(action, 14, sky).apply {
            setBackgroundColor(mint)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            gravity = Gravity.CENTER
        })
    }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL))
    isFocusable = true
    if (android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
    contentDescription = action
    foreground = context.homeFocusForeground(0x4396ffec, mint)
    setOnClickListener { open() }
}
