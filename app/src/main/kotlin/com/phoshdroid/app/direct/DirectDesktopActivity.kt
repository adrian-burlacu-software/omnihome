package com.phoshdroid.app.direct

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageView
import com.phoshdroid.app.input.GuestTyping
import com.phoshdroid.app.settings.PhoshdroidPreferences
import java.io.File

/**
 * Omnihome: the desktop on direct display (Settings > Direct display). A fullscreen SurfaceView
 * whose surface the native side puts Hyprland's frames on ([DirectDisplay]); its touches and keys
 * go to Hyprland over the same socket. Android's Back is the desktop's Back, as on the X11 path
 * (the guest helper, [GuestTyping]); text from Android's keyboard is typed by that helper too, so
 * every character arrives through the desktop's own keyboard layout. The keyboard button in the
 * corner (the X11 screen's own) brings Android's keyboard up and down.
 *
 * With Settings > Android status and navigation bars on, the desktop goes under Android's
 * transparent bars, as on X11 (DesktopUnderBars): the space they, a cutout and Android's keyboard
 * cover goes to the guest, whose watcher keeps Hyprland's windows out of it. Off, the bars hide.
 */
class DirectDesktopActivity : Activity(), SurfaceHolder.Callback {
    private lateinit var surface: SurfaceView
    private lateinit var input: TextSink
    private lateinit var typing: GuestTyping
    private lateinit var keyboardButton: View
    private var keyBar: DirectKeyBar? = null
    private var underBars = true
    private var lastReserved: List<Int>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        typing = GuestTyping(File(filesDir, "usr/" + GuestTyping.FIFO))
        if (PhoshdroidPreferences(this).keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }
        underBars = PhoshdroidPreferences(this).androidSystemBars
        // Without this flag Android paints its own black behind the bars, whatever colour is asked
        // for (the plain theme here does not set it; the X11 screen's AppCompat theme does).
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.setDecorFitsSystemWindows(false)
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.TRANSPARENT
        window.isNavigationBarContrastEnforced = false
        window.isStatusBarContrastEnforced = false
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        surface =
            SurfaceView(this).apply {
                holder.addCallback(this@DirectDesktopActivity)
                setOnTouchListener { _, event -> forwardTouch(event) }
            }
        root.addView(surface, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // Settings > Input > special keys bar: above Android's keyboard while it is up, as on X11.
        if (PhoshdroidPreferences(this).specialKeysBar) {
            keyBar =
                DirectKeyBar(this).also {
                    it.visibility = View.GONE
                    root.addView(it, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
                }
        }
        input = TextSink(this, typing) { keyBar }
        root.addView(input, FrameLayout.LayoutParams(1, 1))
        val density = resources.displayMetrics.density
        // The X11 screen's keyboard button, as it looks there (termux-x11's main_activity.xml).
        keyboardButton =
            ImageView(this).apply {
                setImageResource(com.termux.x11.R.drawable.ic_extra_keys)
                setBackgroundResource(com.termux.x11.R.drawable.extra_keys_button_bg)
                val pad = (6 * density).toInt()
                setPadding(pad, pad, pad, pad)
                contentDescription = "Keyboard"
                setOnClickListener { toggleKeyboard() }
            }
        val size = (36 * density).toInt()
        root.addView(keyboardButton, FrameLayout.LayoutParams(size, size, Gravity.BOTTOM or Gravity.END))
        root.setOnApplyWindowInsetsListener { view, insets ->
            onInsets(view, insets)
            insets
        }
        // A new size (the screen turned) comes after the insets: report again with it.
        root.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ -> view.rootWindowInsets?.let { onInsets(view, it) } }
        setContentView(root)
        window.insetsController?.let {
            if (underBars) {
                it.show(WindowInsets.Type.systemBars())
            } else {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
    }

    /**
     * What Android's bars, a cutout and the keyboard cover: to the guest (reserved on Hyprland's
     * monitor, in surface pixels, through the same channel as on X11), and the button above it.
     */
    private fun onInsets(
        view: View,
        insets: WindowInsets,
    ) {
        val bars =
            if (underBars) {
                insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            } else {
                android.graphics.Insets.NONE
            }
        val ime = insets.getInsets(WindowInsets.Type.ime()).bottom
        val imeUp = insets.isVisible(WindowInsets.Type.ime())
        var bottom = maxOf(bars.bottom, ime)
        keyBar?.let { bar ->
            val show = imeUp
            // Only real changes: this runs from the layout listener too, and setting the same
            // layout params again asked for another layout pass, every frame (120 a second).
            if (show) {
                val lp = bar.layoutParams as FrameLayout.LayoutParams
                if (lp.bottomMargin != bottom || lp.leftMargin != bars.left || lp.rightMargin != bars.right) {
                    lp.bottomMargin = bottom
                    lp.leftMargin = bars.left
                    lp.rightMargin = bars.right
                    bar.layoutParams = lp
                }
                if (bar.height == 0) bar.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
                bottom += if (bar.height > 0) bar.height else bar.measuredHeight
            } else if (bar.visibility == View.VISIBLE) {
                bar.consumeModifiers()
            }
            val visibility = if (show) View.VISIBLE else View.GONE
            if (bar.visibility != visibility) bar.visibility = visibility
        }
        val margin = (4 * resources.displayMetrics.density).toInt()
        (keyboardButton.layoutParams as FrameLayout.LayoutParams).let {
            if (it.rightMargin != bars.right + margin || it.bottomMargin != bottom + margin) {
                it.rightMargin = bars.right + margin
                it.bottomMargin = bottom + margin
                keyboardButton.layoutParams = it
            }
        }
        val w = view.width
        val h = view.height
        val reserved = listOf(bars.top, bars.right, bottom, bars.left, w, h)
        if (w <= 0 || h <= 0 || reserved == lastReserved) return
        lastReserved = reserved
        com.termux.x11.utils.DesktopUnderBars.listener?.reserved(bars.top, bars.right, bottom, bars.left, w, h)
    }

    override fun onDestroy() {
        typing.close()
        super.onDestroy()
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        DirectDisplay.attach(holder.surface)
    }

    // The screen turned (or the surface first got its size): buffers of the new shape, then show.
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (width <= 0 || height <= 0 || DirectDisplay.size == (width to height)) return
        DirectDisplay.resize(width, height)?.let { android.util.Log.w("Phoshdroid", "direct display: no resize: $it") }
        DirectDisplay.attach(holder.surface)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        DirectDisplay.detach(holder.surface)
    }

    /** Pointers the desktop has been told about (down and not yet up or cancelled). */
    private val activePointers = mutableSetOf<Int>()

    /**
     * Android's own gesture strip (the home swipe along the bottom edge): a touch that starts
     * there belongs to Android. Forwarded, its first moves dragged the desktop's drawer up before
     * Android took the gesture and cancelled it, leaving the drawer half open.
     */
    private fun inSystemGestureStrip(x: Float, y: Float): Boolean {
        val strip = window.decorView.rootWindowInsets?.getInsets(WindowInsets.Type.mandatorySystemGestures()) ?: return false
        val v = surface
        return (strip.bottom > 0 && y >= v.height - strip.bottom) || (strip.top > 0 && y < strip.top) ||
            (strip.left > 0 && x < strip.left) || (strip.right > 0 && x >= v.width - strip.right)
    }

    private fun forwardTouch(event: MotionEvent): Boolean {
        val w = surface.width.toFloat().coerceAtLeast(1f)
        val h = surface.height.toFloat().coerceAtLeast(1f)
        // Direct display needs Android 16 (DirectDisplayMode.begin); the check is for lint.
        val exact = android.os.Build.VERSION.SDK_INT >= 34
        val now = if (exact) event.eventTimeNanos else event.eventTime * 1_000_000
        fun send(index: Int, action: Int, t: Long = now) =
            DirectDisplay.touch(event.getPointerId(index), action, event.getX(index) / w, event.getY(index) / h, t)
        var sent = false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = event.actionIndex
                if (!inSystemGestureStrip(event.getX(i), event.getY(i))) {
                    activePointers += event.getPointerId(i)
                    send(i, DOWN)
                    sent = true
                }
            }
            MotionEvent.ACTION_MOVE -> {
                // Android batches the finger's positions between two frames into one event; each
                // goes on with its own time, so a drag follows the finger's real path and speed.
                for (k in 0 until event.historySize) {
                    val t = if (exact) event.getHistoricalEventTimeNanos(k) else event.getHistoricalEventTime(k) * 1_000_000
                    var any = false
                    for (i in 0 until event.pointerCount) {
                        if (event.getPointerId(i) !in activePointers) continue
                        DirectDisplay.touch(event.getPointerId(i), MOVE, event.getHistoricalX(i, k) / w, event.getHistoricalY(i, k) / h, t)
                        any = true
                    }
                    if (any) DirectDisplay.touch(0, FRAME, 0f, 0f, t)
                }
                for (i in 0 until event.pointerCount) {
                    if (event.getPointerId(i) in activePointers) {
                        send(i, MOVE)
                        sent = true
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val i = event.actionIndex
                if (activePointers.remove(event.getPointerId(i))) {
                    send(i, UP)
                    sent = true
                }
            }
            MotionEvent.ACTION_CANCEL -> sent = cancelTouches(now)
            else -> return false
        }
        if (sent) DirectDisplay.touch(0, FRAME, 0f, 0f, now)
        return true
    }

    /**
     * Ends every touch the desktop holds (Android took the gesture, or the screen is leaving), as
     * a lift: Hyprland 0.57 keeps a cancel to itself (CInputManager::onTouchCancel never sends
     * wl_touch.cancel), so the shell kept the finger down. The next touch, with the same id, then
     * lifted that old press as a tap: the Omarchy menu button opened and closed the menu by
     * itself, and a drawer stayed half open.
     */
    private fun cancelTouches(timeNs: Long = 0): Boolean {
        if (activePointers.isEmpty()) return false
        for (id in activePointers) DirectDisplay.touch(id, UP, 0f, 0f, timeNs)
        activePointers.clear()
        return true
    }

    override fun onPause() {
        if (cancelTouches()) DirectDisplay.touch(0, FRAME, 0f, 0f)
        super.onPause()
    }

    // Android lets the app read its clipboard only while one of its windows has focus: what was
    // copied in another app reaches the desktop when the desktop comes back.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) DirectClipboard.fromAndroid()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE, KeyEvent.KEYCODE_HOME,
            KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_APP_SWITCH,
            -> return super.dispatchKeyEvent(event)
            KeyEvent.KEYCODE_BACK -> {
                // The desktop's Back (its shell goes one step back), else Escape.
                if (event.action == KeyEvent.ACTION_UP && !typing.back()) {
                    DirectDisplay.key(KEY_ESC, true)
                    DirectDisplay.key(KEY_ESC, false)
                }
                return true
            }
        }
        val code = LinuxKeys.code(event)
        if (code == 0) return super.dispatchKeyEvent(event)
        when (event.action) {
            KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) DirectDisplay.key(code, true)
            KeyEvent.ACTION_UP -> DirectDisplay.key(code, false)
        }
        return true
    }

    private fun toggleKeyboard() {
        val imm = getSystemService(InputMethodManager::class.java)
        if (input.hasFocus() && window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true) {
            imm.hideSoftInputFromWindow(input.windowToken, 0)
            input.clearFocus()
        } else {
            input.requestFocus()
            imm.showSoftInput(input, 0)
        }
    }

    /** Takes Android's keyboard: text through the guest helper, editing keys as key presses. */
    private class TextSink(
        context: Context,
        private val typing: GuestTyping,
        private val keyBar: () -> DirectKeyBar?,
    ) : View(context) {
        init {
            isFocusable = true
            isFocusableInTouchMode = true
        }

        override fun onCheckIsTextEditor() = true

        override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
            outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
            return object : BaseInputConnection(this, false) {
                override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
                    if (!shortcut(text.toString())) type(text.toString())
                    return true
                }

                override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                    repeat(beforeLength.coerceAtMost(64)) { typing.key("BackSpace") }
                    repeat(afterLength.coerceAtMost(64)) { typing.key("Delete") }
                    return true
                }

                override fun sendKeyEvent(event: KeyEvent): Boolean {
                    if (event.action != KeyEvent.ACTION_DOWN) return true
                    KEY_NAMES[event.keyCode]?.let { typing.key(it) }
                    return true
                }
            }
        }

        /**
         * With the bar's CTRL, ALT or SUPER latched, one character from Android's keyboard is a
         * shortcut: its key, pressed with them (and shift when the character needs it).
         */
        private fun shortcut(text: String): Boolean {
            val bar = keyBar() ?: return false
            if (bar.modifiers.isEmpty() || text.codePointCount(0, text.length) != 1) return false
            val events = android.view.KeyCharacterMap.load(android.view.KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray())
            val down = events?.firstOrNull { it.action == KeyEvent.ACTION_DOWN && LinuxKeys.code(it.keyCode, 0) != 0 } ?: return false
            val shift = down.isShiftPressed
            if (shift) DirectDisplay.key(KEY_LEFTSHIFT, true)
            bar.pressWithModifiers(LinuxKeys.code(down.keyCode, 0))
            if (shift) DirectDisplay.key(KEY_LEFTSHIFT, false)
            return true
        }

        // Everything from Android's keyboard goes through the one helper, in order: text and the
        // editing keys never overtake each other (the helper presses Return for a newline).
        private fun type(text: String) {
            if (text.isNotEmpty() && !typing.text(text)) {
                android.util.Log.w("Phoshdroid", "direct display: the desktop's typing helper is not running")
            }
        }
    }

    private companion object {
        const val DOWN = 0
        const val MOVE = 1
        const val UP = 2
        const val FRAME = 4
        const val KEY_ESC = 1
        const val KEY_LEFTSHIFT = 42
        val KEY_NAMES =
            mapOf(
                KeyEvent.KEYCODE_DEL to "BackSpace",
                KeyEvent.KEYCODE_FORWARD_DEL to "Delete",
                KeyEvent.KEYCODE_ENTER to "Return",
                KeyEvent.KEYCODE_TAB to "Tab",
                KeyEvent.KEYCODE_DPAD_LEFT to "Left",
                KeyEvent.KEYCODE_DPAD_RIGHT to "Right",
                KeyEvent.KEYCODE_DPAD_UP to "Up",
                KeyEvent.KEYCODE_DPAD_DOWN to "Down",
                KeyEvent.KEYCODE_ESCAPE to "Escape",
            )
    }
}
