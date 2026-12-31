package com.phoshdroid.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.os.BatteryManager
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextClock
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt

/** Sized by the allocated rows and columns, including on the narrow cover display. */
internal class HomeTime(context: Context, clock: HomeClock, cell: HomeCell, theme: HomeTheme) : LinearLayout(context) {
    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        val density = resources.displayMetrics.density
        val padding = (8 * density).roundToInt()
        setPadding(padding, padding, padding, padding)
        fun text(format: String, maxSize: Int) = TextClock(context).apply {
            format12Hour = format
            format24Hour = format
            setTextColor(theme.foreground)
            // A matching halo keeps the clock legible on a bright patch of wallpaper in either mode.
            setShadowLayer(3 * density, 0f, density, theme.background)
            typeface = resources.getFont(R.font.jetbrains_mono_regular)
            gravity = Gravity.CENTER
            includeFontPadding = false
            maxLines = 1
            setAutoSizeTextTypeUniformWithConfiguration(10, maxSize, 1, TypedValue.COMPLEX_UNIT_SP)
        }
        val time = text("HH:mm", when {
            cell.h == 1 -> 46
            cell.h > 2 -> 112
            resources.configuration.screenWidthDp >= 600 -> 86
            else -> 68
        }).apply {
            if (clock != HomeClock.H24) format12Hour = "h:mm a"
            if (clock == HomeClock.H12) format24Hour = "h:mm a"
            typeface = resources.getFont(R.font.jetbrains_mono_bold)
            letterSpacing = -0.045f
        }
        addView(time, LayoutParams(-1, 0, 1f))
        if (cell.h > 1) {
            time.gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
            addView(text(if (cell.w < 3) "EEE, MMM d" else "EEEE, MMMM d", 16).apply {
                gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
            }, LayoutParams(-1, 0, .55f))
        }
    }
}

internal class HomeBattery(context: Context, private val theme: HomeTheme) : AppCompatTextView(context) {
    private var level = 0
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val battery = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            level = (100f * intent.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) / scale).roundToInt().coerceIn(0, 100)
            val charging = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            val percent = "$level%"
            text = if (charging) "⚡ $percent" else percent
            contentDescription = "Battery, $percent" + if (charging) ", charging" else ""
            invalidate()
        }
    }

    init {
        setTextColor(theme.foreground)
        gravity = Gravity.CENTER
        typeface = resources.getFont(R.font.jetbrains_mono_bold)
        // Single-line mode enables horizontal scrolling and lets auto-size ignore the widget width.
        maxLines = 1
        androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this, 5, 46, 1, TypedValue.COMPLEX_UNIT_SP)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // HomeWorkspace supplies exact cell bounds. Preserve space for the percentage at 1×1.
        val limit = (12 * density).roundToInt()
        val side = minOf(limit, MeasureSpec.getSize(widthMeasureSpec) / 12)
        val top = minOf(limit, MeasureSpec.getSize(heightMeasureSpec) / 8)
        setPadding(side, top, side, top * 2)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ContextCompat.registerReceiver(context, battery, IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onDetachedFromWindow() {
        context.unregisterReceiver(battery)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val gap = minOf(width * .2f, 22 * density)
        val y = height - minOf(height * .2f, 22 * density)
        val bottom = y + 4 * density
        paint.color = homeAlpha(theme.foreground, 44)
        canvas.drawRect(gap, y, width - gap, bottom, paint)
        paint.color = if (level <= 20) theme.orange else theme.green
        canvas.drawRect(gap, y, gap + (width - 2 * gap) * level / 100, bottom, paint)
    }
}
