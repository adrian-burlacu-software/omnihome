package com.phoshdroid.app

import android.content.Context
import android.content.DialogInterface
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.Gravity
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.drawable.toDrawable
import kotlin.math.roundToInt

/** Home draws square panels, controls and ripple masks, including inside live theme previews. */
internal fun Context.homeBox(fill: Int, edge: Int = Color.TRANSPARENT) = GradientDrawable().apply {
    setColor(fill)
    if (edge != Color.TRANSPARENT) setStroke(resources.displayMetrics.density.roundToInt().coerceAtLeast(1), edge)
}

internal fun Context.homeGlass(
    colors: HomeTheme,
    tier: HomeGlassTier,
    forcedFocus: Boolean = false,
    forcedEdge: Int = Color.TRANSPARENT,
    crossWindowBlur: Boolean = HomeGlass.crossWindowBlurEnabled(this),
) = HomeGlassDrawable(
    density = resources.displayMetrics.density,
    spec = colors.glassSpec(tier, hasBackdrop = false, crossWindowBlur = crossWindowBlur),
    forcedFocus = forcedFocus,
    forcedEdge = forcedEdge,
)

internal fun Context.homeAccentButton(colors: HomeTheme, fillColor: Int = colors.accent) = HomeGlassDrawable(
    density = resources.displayMetrics.density,
    spec = colors.accentButtonSpec(fillColor),
)

internal fun Context.homeRipple(color: Int) =
    RippleDrawable(ColorStateList.valueOf(color), null, Color.WHITE.toDrawable())

internal fun EditText.homeField(colors: HomeTheme) {
    typeface = resources.getFont(R.font.jetbrains_mono_regular)
    setTextColor(colors.foreground)
    setHintTextColor(homeAlpha(colors.foreground, if (colors.isLight) 168 else 156))
    highlightColor = colors.selection
    textCursorDrawable?.mutate()?.setTint(colors.accent)
    backgroundTintList = ColorStateList.valueOf(colors.accent)
}

/** Keep AppCompat's dismissal, scrolling, button stacking and accessibility behaviour. */
internal fun AlertDialog.Builder.showHome(title: String, colors: HomeTheme): AlertDialog {
    val density = context.resources.displayMetrics.density
    val pad = (16 * density).roundToInt()
    setCustomTitle(TextView(context).apply {
        text = title
        isAccessibilityHeading = true
        gravity = Gravity.START
        setTextColor(colors.accent)
        typeface = resources.getFont(R.font.jetbrains_mono_bold)
        textSize = 17f
        setPadding(pad, pad, pad, pad)
    })
    val dialog = show()
    dialog.window?.apply {
        val backdrop = if (HomeGlass.crossWindowBlurEnabled(context)) null else context.findDialogBackdrop()
        applyDialogGlass(context, colors, backdrop)
    }
    dialog.findViewById<TextView>(android.R.id.message)?.setTextColor(colors.foreground)
    for (id in listOf(DialogInterface.BUTTON_NEGATIVE, DialogInterface.BUTTON_POSITIVE, DialogInterface.BUTTON_NEUTRAL)) {
        dialog.getButton(id)?.apply {
            val primary = id == DialogInterface.BUTTON_POSITIVE
            val neutral = id == DialogInterface.BUTTON_NEUTRAL
            val ink = when {
                primary -> colors.background
                neutral -> colors.accent
                else -> colors.foreground
            }
            stateListAnimator = null
            setElevation(0f)
            if (Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
            typeface = resources.getFont(R.font.jetbrains_mono_bold)
            backgroundTintList = null
            background = when {
                primary -> context.homeAccentButton(colors)
                neutral -> null
                else -> context.homeGlass(colors, HomeGlassTier.CONTROL)
            }
            foreground = if (neutral) {
                context.homeFocusForeground(colors.selection, colors.accent)
            } else {
                context.homeRipple(colors.selection)
            }
            if (primary) {
                (layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.marginStart = (8 * density).roundToInt()
            }
            setTextColor(ink)
        }
    }
    return dialog
}
