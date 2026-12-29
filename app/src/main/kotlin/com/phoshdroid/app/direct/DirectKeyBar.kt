package com.phoshdroid.app.direct

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.widget.GridLayout
import android.widget.TextView

/**
 * Omnihome: the special keys bar on direct display (Settings > Input > special keys bar), the X11
 * screen's keys and look (LauncherActivity.OMNIHOME_EXTRA_KEYS on Termux's bar), with the arrows
 * as a cluster: ↑ above ↓, ← and → beside it. The
 * keys go to Hyprland as real key presses of its keyboard ([DirectDisplay.key]); CTRL, ALT and
 * SUPER latch for the next key, there or on Android's keyboard ([modifiers], [consumeModifiers]).
 * Termux's own bar cannot be reused here: it looks up the X11 screen when it is made.
 */
@SuppressLint("ViewConstructor")
class DirectKeyBar(
    context: Context,
) : GridLayout(context) {
    private class Key(
        val label: String,
        val code: Int,
        val modifier: Boolean = false,
        val repeats: Boolean = false,
    )

    private val rows =
        listOf(
            // ↑ stands right above ↓, with ← and → beside it (the X11 bar's order has it one column off).
            listOf(Key("ESC", KEY_ESC), Key("/", 53), Key("-", 12), Key("HOME", 102), Key("END", 107),
                Key("↑", 103, repeats = true), Key("PGUP", 104, repeats = true), Key("PGDN", 109, repeats = true)),
            listOf(Key("TAB", 15), Key("CTRL", KEY_LEFTCTRL, modifier = true), Key("ALT", KEY_LEFTALT, modifier = true),
                Key("SUPER", KEY_LEFTMETA, modifier = true), Key("←", 105, repeats = true), Key("↓", 108, repeats = true),
                Key("→", 106, repeats = true)),
        )

    private val latched = linkedSetOf<Int>()
    private val labels = mutableMapOf<Int, TextView>()
    private val handler = Handler(Looper.getMainLooper())

    init {
        rowCount = rows.size
        columnCount = rows.maxOf { it.size }
        setBackgroundColor(0xE0000000.toInt())
        val height = (36 * resources.displayMetrics.density).toInt()
        rows.forEachIndexed { r, row ->
            row.forEachIndexed { c, key ->
                val view =
                    TextView(context).apply {
                        text = key.label
                        gravity = Gravity.CENTER
                        textSize = 13f
                        setTextColor(TEXT)
                        isClickable = true
                        isHapticFeedbackEnabled = true
                    }
                if (key.modifier) labels[key.code] = view
                view.setOnTouchListener { v, e -> onKeyTouch(v as TextView, key, e) }
                addView(
                    view,
                    LayoutParams(spec(r), spec(c, 1f)).apply {
                        width = 0
                        this.height = height
                    },
                )
            }
        }
    }

    /** Linux key codes of the modifiers latched now. */
    val modifiers: Set<Int> get() = latched

    /** Unlatches the modifiers after a key used them. */
    fun consumeModifiers() {
        latched.clear()
        labels.values.forEach { it.setTextColor(TEXT); it.setBackgroundColor(Color.TRANSPARENT) }
    }

    /** Presses [code] with the latched modifiers, then lets them go. */
    fun pressWithModifiers(code: Int) {
        val mods = latched.toList()
        mods.forEach { DirectDisplay.key(it, true) }
        DirectDisplay.key(code, true)
        DirectDisplay.key(code, false)
        mods.asReversed().forEach { DirectDisplay.key(it, false) }
        consumeModifiers()
    }

    private fun onKeyTouch(
        view: TextView,
        key: Key,
        e: MotionEvent,
    ): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                if (key.modifier) {
                    toggle(key.code, view)
                } else {
                    view.setBackgroundColor(ACTIVE_BG)
                    pressWithModifiers(key.code)
                    if (key.repeats) handler.postDelayed(repeat(key.code), REPEAT_DELAY_MS)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacksAndMessages(null)
                if (!key.modifier) view.setBackgroundColor(Color.TRANSPARENT)
            }
        }
        return true
    }

    private fun repeat(code: Int): Runnable =
        object : Runnable {
            override fun run() {
                DirectDisplay.key(code, true)
                DirectDisplay.key(code, false)
                handler.postDelayed(this, REPEAT_INTERVAL_MS)
            }
        }

    private fun toggle(
        code: Int,
        view: TextView,
    ) {
        if (!latched.remove(code)) latched += code
        val on = code in latched
        view.setTextColor(if (on) ACTIVE_TEXT else TEXT)
        view.setBackgroundColor(if (on) ACTIVE_BG else Color.TRANSPARENT)
    }

    companion object {
        // Termux's bar colours (ExtraKeysView's defaults).
        private const val TEXT = 0xFFFFFFFF.toInt()
        private const val ACTIVE_TEXT = 0xFF80DEEA.toInt()
        private const val ACTIVE_BG = 0xFF7F7F7F.toInt()
        private const val REPEAT_DELAY_MS = 400L
        private const val REPEAT_INTERVAL_MS = 60L
        const val KEY_ESC = 1
        const val KEY_LEFTCTRL = 29
        const val KEY_LEFTALT = 56
        const val KEY_LEFTMETA = 125
    }
}
