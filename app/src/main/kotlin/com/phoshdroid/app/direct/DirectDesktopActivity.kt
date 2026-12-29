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
import android.widget.TextView
import com.phoshdroid.app.input.GuestTyping
import com.phoshdroid.app.settings.PhoshdroidPreferences
import java.io.File

/**
 * Omnihome: the desktop on direct display (Settings > Direct display). A fullscreen SurfaceView
 * whose surface the native side puts Hyprland's frames on ([DirectDisplay]); its touches and keys
 * go to Hyprland over the same socket. Android's Back is the desktop's Back, as on the X11 path
 * (the guest helper, [GuestTyping]); text from Android's keyboard is typed by that helper too, so
 * every character arrives through the desktop's own keyboard layout. The keyboard button in the
 * corner brings Android's keyboard up and down.
 */
class DirectDesktopActivity : Activity(), SurfaceHolder.Callback {
    private lateinit var surface: SurfaceView
    private lateinit var input: TextSink
    private lateinit var typing: GuestTyping

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        typing = GuestTyping(File(filesDir, "usr/" + GuestTyping.FIFO))
        if (PhoshdroidPreferences(this).keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        surface =
            SurfaceView(this).apply {
                holder.addCallback(this@DirectDesktopActivity)
                setOnTouchListener { _, event -> forwardTouch(event) }
            }
        root.addView(surface, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        input = TextSink(this, typing)
        root.addView(input, FrameLayout.LayoutParams(1, 1))
        val density = resources.displayMetrics.density
        val button =
            TextView(this).apply {
                text = "\u2328"
                textSize = 22f
                setTextColor(0xCCFFFFFF.toInt())
                setBackgroundColor(0x66000000)
                gravity = Gravity.CENTER
                contentDescription = "Keyboard"
                setOnClickListener { toggleKeyboard() }
            }
        val size = (44 * density).toInt()
        root.addView(
            button,
            FrameLayout.LayoutParams(size, size, Gravity.BOTTOM or Gravity.END).apply {
                rightMargin = (8 * density).toInt()
                bottomMargin = (8 * density).toInt()
            },
        )
        setContentView(root)
        window.insetsController?.let {
            it.hide(WindowInsets.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onDestroy() {
        typing.close()
        super.onDestroy()
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        DirectDisplay.attach(holder.surface)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        DirectDisplay.detach(holder.surface)
    }

    private fun forwardTouch(event: MotionEvent): Boolean {
        val w = surface.width.toFloat().coerceAtLeast(1f)
        val h = surface.height.toFloat().coerceAtLeast(1f)
        fun send(index: Int, action: Int) = DirectDisplay.touch(event.getPointerId(index), action, event.getX(index) / w, event.getY(index) / h)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> send(event.actionIndex, DOWN)
            MotionEvent.ACTION_MOVE -> for (i in 0 until event.pointerCount) send(i, MOVE)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> send(event.actionIndex, UP)
            MotionEvent.ACTION_CANCEL -> for (i in 0 until event.pointerCount) send(i, CANCEL)
            else -> return false
        }
        DirectDisplay.touch(0, FRAME, 0f, 0f)
        return true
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
                    type(text.toString())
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
        const val CANCEL = 3
        const val FRAME = 4
        const val KEY_ESC = 1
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
