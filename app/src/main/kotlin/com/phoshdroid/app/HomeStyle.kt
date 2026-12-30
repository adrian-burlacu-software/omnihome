package com.phoshdroid.app

import android.content.Context
import android.content.DialogInterface
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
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

internal fun Context.homeRipple(color: Int) =
    RippleDrawable(ColorStateList.valueOf(color), null, Color.WHITE.toDrawable())

internal fun EditText.homeField(colors: HomeTheme) {
    typeface = resources.getFont(R.font.jetbrains_mono_regular)
    setTextColor(colors.foreground)
    setHintTextColor(colors.foreground)
    highlightColor = colors.selection
    textCursorDrawable?.mutate()?.setTint(colors.accent)
    backgroundTintList = ColorStateList.valueOf(colors.accent)
}

/** Keep AppCompat's dismissal, scrolling, button stacking and accessibility behaviour. */
internal fun AlertDialog.Builder.showHome(title: String, colors: HomeTheme): AlertDialog {
    val pad = (16 * context.resources.displayMetrics.density).roundToInt()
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
        setBackgroundDrawable(context.homeBox(colors.background, colors.accent))
        setElevation(0f)
    }
    dialog.findViewById<TextView>(android.R.id.message)?.setTextColor(colors.foreground)
    for (id in listOf(DialogInterface.BUTTON_NEGATIVE, DialogInterface.BUTTON_POSITIVE)) {
        dialog.getButton(id)?.apply {
            val primary = id == DialogInterface.BUTTON_POSITIVE
            val ink = if (primary) colors.background else colors.foreground
            stateListAnimator = null
            setElevation(0f)
            typeface = resources.getFont(R.font.jetbrains_mono_bold)
            backgroundTintList = null
            background = (if (primary) colors.accent else colors.panel).toDrawable()
            foreground = context.homeRipple(colors.selection)
            setTextColor(ink)
        }
    }
    return dialog
}
