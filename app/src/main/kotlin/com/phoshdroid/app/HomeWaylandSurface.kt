package com.phoshdroid.app

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.input.InputManager
import android.os.PowerManager
import android.os.SystemClock
import android.text.InputType
import android.view.Display
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.ViewConfiguration
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.phoshdroid.app.ime.HardwareKeyboardUse
import com.phoshdroid.app.ime.ImeAction
import com.phoshdroid.app.ime.ImeFocusRule
import com.phoshdroid.app.ime.TextFocus
import com.phoshdroid.app.settings.PhoshdroidPreferences
import com.termux.x11.utils.HardwareKeyWatch
import dev.omalauncher.wayland.AXIS_SOURCE_FINGER
import dev.omalauncher.wayland.AXIS_SOURCE_WHEEL
import dev.omalauncher.wayland.BTN_LEFT
import dev.omalauncher.wayland.BTN_MIDDLE
import dev.omalauncher.wayland.BTN_RIGHT
import dev.omalauncher.wayland.Keys
import dev.omalauncher.wayland.OutputInfo
import dev.omalauncher.wayland.SurfaceHit
import dev.omalauncher.wayland.WindowRenderer
import dev.omalauncher.wayland.XdgToplevel
import kotlin.math.hypot
import kotlin.math.roundToInt

// A controller belongs to the active game window even if Android moved child
// focus. Only the focused surface can accept ordinary keyboard input.
internal inline fun routeWindowKey(
    windowActive: Boolean,
    surfaceFocused: Boolean,
    focusedKey: () -> Boolean,
    controllerOnly: () -> Boolean,
): Boolean = windowActive && if (surfaceFocused) focusedKey() else controllerOnly()

/** One SurfaceView for the foreground toplevel, including its popup tree. */
internal class HomeWaylandSurface(
    context: Context,
    private val controls: () -> Unit,
    private val game: Boolean = false,
    private val autoShowTerminal: Boolean = false,
    private val onDrawn: () -> Unit,
) :
    SurfaceView(context), SurfaceHolder.Callback, GameDisplay {
    private var active: XdgToplevel? = null
    private val server get() = active?.client?.server
    private var renderer: WindowRenderer? = null
    private var bufferWidth = 0
    private var bufferHeight = 0
    private var gameDisplayInfo = gameOutput
    private var playerSurface: Surface? = null
    private var playerFocus = false
    var holdPresentation = false
    val presentationFps get() = renderer?.presentationFps
    val canPresent get() = game && mode == GameInputMode.PLAY && renderer != null
    private val canAttachCompanion get() = game && renderer != null && (mode == GameInputMode.PLAY || holdPresentation)
    private val gameInput = if (game) GameWindowInput(context.getSystemService(InputManager::class.java)) else null
    @Volatile private var editorGeneration = 0
    private var mode = if (game) GameInputMode.HIDDEN else GameInputMode.PROMPT
        set(value) {
            if (!game || field == value) return
            val old = field
            field = value
            releaseInput()
            // The requested keyboard has appeared. Keep its existing connection.
            if (old == GameInputMode.REQUESTED && value == GameInputMode.TYPING) return
            editorGeneration++
            manualToggle = false
            autoShown = false
            if (!value.editor && hasWindowFocus()) hideKeyboard()
            // A key pressed in a text field may be released only after the
            // game takes over. Clear the editor's held keys and modifiers.
            if (old.editor && value == GameInputMode.PLAY) active?.let { window ->
                val srv = window.client.server
                synchronized(srv) {
                    if (srv.input.keyboardFocus === window.surface) srv.input.setKeyboardFocus(null)
                }
            }
            layoutClient()
            if (gameInputEnabled) requestFocus()
            context.getSystemService(InputMethodManager::class.java)?.restartInput(this)
        }
    val gameInputEnabled get() = mode != GameInputMode.HIDDEN

    fun gameDisplay(visible: Boolean, playing: Boolean) {
        mode = mode.display(visible, playing)
    }

    fun keyboardVisibility(visible: Boolean) {
        mode = mode.keyboard(visible)
    }

    var apexEnabled = true
        set(value) {
            field = value
            renderer?.apexEnabled = value
        }
    var sharpness = 0.6f
        set(value) {
            field = if (value.isFinite()) value.coerceIn(0f, 1f) else 0.6f
            renderer?.sharpness = field
        }
    val apexActive get() = renderer?.apexActive == true

    init {
        // Android's focus highlight tints the entire game, including its black bars.
        // Keep input focus so the D-pad, sticks and keyboard still reach the guest.
        if (game) defaultFocusHighlightEnabled = false
        isFocusableInTouchMode = true
        holder.addCallback(this)
        contentDescription = if (game) "Steam game window" else "Linux application window"
    }

    fun show(next: XdgToplevel?, pad: SteamPad? = null, graphics: DirectGame.Graphics = DirectGame.Graphics()) {
        if (next === active) return
        detachGame()
        if (game) mode = GameInputMode.HIDDEN
        releaseInput()
        gameInput?.focus(null)
        gameInput?.steamPad = pad
        active?.let { previous ->
            val srv = previous.client.server
            synchronized(srv) {
                if (srv.input.keyboardFocus === previous.surface) srv.input.setKeyboardFocus(null)
            }
        }
        if (autoShown && hasWindowFocus()) hideKeyboard()
        autoShown = false
        manualToggle = false
        waitForTap = false
        val old = renderer
        active?.let { if (it.renderer === old) it.renderer = null }
        old?.release()
        active = next
        renderer = null
        if (next == null) return
        val output = WindowRenderer(next.client.server, next, game = game, display = ::getDisplay,
            powerManager = context.applicationContext.getSystemService(PowerManager::class.java),
            onFirstFrame = { post { if (next === active) onDrawn() } })
        if (game) {
            output.gameFps = graphics.fps
            gameDisplayInfo = graphics.outputInfo()
            gameInput?.pointer?.setOutput(gameDisplayInfo)
            output.apexEnabled = apexEnabled
            output.sharpness = sharpness
        }
        next.renderer = output
        renderer = output
        if (holder.surface.isValid && bufferWidth > 0) output.attach(holder.surface, bufferWidth, bufferHeight)
        layoutClient()
        if (gameInputEnabled) requestFocus()
        context.getSystemService(InputMethodManager::class.java)?.restartInput(this)
    }

    fun initialOutput(): OutputInfo {
        if (game) return gameDisplayInfo
        val metrics = resources.displayMetrics
        val w = bufferWidth.takeIf { it > 0 } ?: metrics.widthPixels
        val h = bufferHeight.takeIf { it > 0 } ?: metrics.heightPixels
        val scale = if (metrics.density >= 1.75f && w >= 720) 2 else 1
        val mm = 25.4f / metrics.densityDpi.coerceAtLeast(1)
        return OutputInfo(w, h, scale, (w * mm).roundToInt(), (h * mm).roundToInt())
    }

    private val windowActive get() = if (playerSurface != null) playerFocus && canPresent
        else hasWindowFocus() && isShown && gameInputEnabled && (!game || bufferWidth > 0)

    // Only one producer target is active. Android may destroy the local holder
    // before or after the companion attaches, including during display changes.
    override fun attachGame(target: Surface, width: Int, height: Int, gameMode: Int): Boolean {
        if (!canAttachCompanion) return false
        val output = renderer ?: return false
        releaseInput()
        if (!output.attach(target, width, height, switching = playerSurface == null)) return false
        output.gameMode = gameMode
        playerSurface?.release()
        playerSurface = target
        layoutClient()
        return true
    }

    override fun detachGame() {
        val old = playerSurface ?: return
        releaseInput()
        playerFocus = false
        playerSurface = null
        renderer?.gameMode = null
        renderer?.detach()
        old.release()
        if (holder.surface.isValid && bufferWidth > 0 && bufferHeight > 0) {
            renderer?.attach(holder.surface, bufferWidth, bufferHeight)
        }
        layoutClient()
    }

    override fun focusGame(focused: Boolean) {
        if (playerSurface == null) return
        playerFocus = focused
        if (!focused) releaseInput()
        layoutClient()
    }

    override fun gameKey(event: KeyEvent) {
        if (playerSurface != null && windowActive) forwardKey(event)
    }

    override fun gameMotion(event: MotionEvent, touch: Boolean) {
        if (playerSurface == null || !windowActive) return
        when {
            touch -> onTouchEvent(event)
            event.source.isControllerSource() -> gameInput?.motion(event)
            else -> mouse(event)
        }
    }

    private fun layoutClient() {
        val window = active ?: return
        val srv = window.client.server
        val output = initialOutput()
        val focused = windowActive
        gameInput?.focus(if (focused) window else null)
        synchronized(srv) {
            if (window.surface.destroyed) return
            srv.updateOutput(output)
            window.configure(output.widthPx / output.scale, output.heightPx / output.scale, focused)
            if (focused) {
                srv.input.setKeyboardFocus(window.surface) {
                    // The Wayland client commits under the server lock. Only the
                    // UI thread may act on it, after checking focus again.
                    removeCallbacks(updateIme)
                    postOnAnimation(updateIme)
                }
            } else if (srv.input.keyboardFocus === window.surface) srv.input.setKeyboardFocus(null)
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (playerSurface != null) return
        if (!hasWindowFocus) {
            releaseInput()
            // A dialog (including our two-finger menu) causes leave/enter.
            // Re-entering the same field must not undo a manual dismissal.
            waitForTap = true
        }
        layoutClient()
        if (hasWindowFocus && manualToggle) post { if (manualToggle) toggleKeyboard() }
    }

    override fun surfaceCreated(holder: SurfaceHolder) = Unit

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        bufferWidth = width
        bufferHeight = height
        if (playerSurface != null) return
        renderer?.attach(holder.surface, width, height)
        layoutClient()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        bufferWidth = 0
        bufferHeight = 0
        if (playerSurface != null) return
        if (game) {
            releaseInput()
            layoutClient()
        }
        renderer?.detach()
    }

    private val preferences = PhoshdroidPreferences(context)
    private var autoShown = false
    private var waitForTap = false
    private var manualToggle = false
    private var tap: SurfaceHit? = null
    private val updateIme = Runnable {
        val hit = tap
        tap = null
        val window = active ?: return@Runnable
        if (!hasWindowFocus() || !isShown || !isAttachedToWindow || mode != GameInputMode.PROMPT) return@Runnable
        val srv = window.client.server
        val field = synchronized(srv) {
            if (srv.input.keyboardFocus !== window.surface || window.surface.destroyed) return@Runnable
            srv.input.textField(window.surface)
        }
        if (field == null) {
            if (autoShown) hideKeyboard()
            autoShown = false
            return@Runnable
        }
        // Display-only Foot tools (like Disk Usage or btop) keep text input enabled
        // while showing output, so wait for a tap there. Interactive terminals open
        // the keyboard right away, and tapping anywhere inside a terminal reopens it.
        val tapY = if (hit != null && hit.surface === window.surface) hit.y else null
        if (!field.shouldShowKeyboard(
                waitForTap = waitForTap,
                pointerDown = downHit != null,
                autoShowTerminal = autoShowTerminal,
                tapped = hit != null,
                tapY = tapY,
            )
        ) return@Runnable
        if (keyboardVisible()) return@Runnable
        val action = ImeFocusRule.decide(
            TextFocus(field = true),
            keyboardFollowsFocus = preferences.keyboardFollowsFocus,
            hardwareKeyboard = HardwareKeyboardUse.inUse(
                resources.configuration.keyboard, HardwareKeyWatch.lastKeyDownUptime(), SystemClock.uptimeMillis(),
            ),
            docked = display?.displayId != Display.DEFAULT_DISPLAY,
        )
        if (action == ImeAction.SHOW) {
            showKeyboard()
            autoShown = true
        }
    }

    private fun keyboardVisible() =
        ViewCompat.getRootWindowInsets(this)?.isVisible(WindowInsetsCompat.Type.ime()) == true

    private fun showKeyboard() {
        requestFocus()
        val imm = context.getSystemService(InputMethodManager::class.java)
        if (imm?.showSoftInput(this, 0) != true) {
            windowInsetsController?.show(android.view.WindowInsets.Type.ime())
        }
    }

    private fun hideKeyboard() {
        windowInsetsController?.hide(android.view.WindowInsets.Type.ime())
    }

    fun toggleKeyboard() {
        if (active == null || !gameInputEnabled) return
        // The menu can still own Android window focus when its action runs.
        manualToggle = !hasWindowFocus()
        if (manualToggle) return
        autoShown = false
        waitForTap = true
        when (mode) {
            GameInputMode.PLAY -> {
                mode = GameInputMode.REQUESTED
                showKeyboard()
            }
            GameInputMode.TYPING, GameInputMode.REQUESTED -> mode = GameInputMode.PLAY
            else -> if (keyboardVisible()) hideKeyboard() else showKeyboard()
        }
    }

    override fun onCheckIsTextEditor() = active != null && mode.editor

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        if (!mode.editor) return null
        val target = active ?: return null
        val srv = target.client.server
        val generation = editorGeneration
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        return object : BaseInputConnection(this, false) {
            private var composing = ""
            private fun current() = active === target && generation == editorGeneration

            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                if (!current()) return false
                composing = text?.toString().orEmpty()
                return true
            }

            override fun finishComposingText() = commitText(composing, 1)

            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                composing = ""
                val committed = text?.toString().orEmpty()
                if (!current()) return false
                if (committed.isNotEmpty()) srv.postInput { if (generation == editorGeneration) type(committed) }
                return true
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                if (!current()) return false
                srv.postInput {
                    if (generation != editorGeneration) return@postInput
                    repeat(beforeLength.coerceIn(0, 1024)) { tapKey(Keys.KEY_BACKSPACE) }
                    repeat(afterLength.coerceIn(0, 1024)) { tapKey(111) }
                }
                return true
            }

            override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int) =
                deleteSurroundingText(beforeLength, afterLength)

            override fun performEditorAction(actionCode: Int): Boolean {
                if (!current()) return false
                srv.postInput { if (generation == editorGeneration) tapKey(Keys.KEY_ENTER) }
                return true
            }

            override fun sendKeyEvent(event: KeyEvent) = current() && forwardKey(event)
        }
    }

    // A keyboard IME can consume a plain letter before Activity.dispatchKeyEvent
    // and send committed text instead. Only intercept mapped keys during play.
    override fun onKeyPreIme(keyCode: Int, event: KeyEvent): Boolean {
        if (mode.rawKeys && hasWindowFocus() && hasFocus() &&
            event.isFromSource(InputDevice.SOURCE_KEYBOARD) &&
            (event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_UP) &&
            !(keyCode == KeyEvent.KEYCODE_SPACE && event.isCtrlPressed && event.isAltPressed) &&
            forwardKey(event)) return true
        return super.onKeyPreIme(keyCode, event)
    }

    fun forwardWindowKey(event: KeyEvent) = routeWindowKey(
        playerSurface == null && windowActive, hasFocus(), { forwardKey(event) }, { gameInput?.button(event) == true },
    )

    fun forwardControllerMotion(event: MotionEvent) =
        playerSurface == null && windowActive && gameInput?.motion(event) == true

    @Suppress("DEPRECATION")
    private fun forwardKey(event: KeyEvent): Boolean {
        val srv = server ?: return false
        if (!gameInputEnabled) return false
        if (gameInput != null) {
            if (gameInput.button(event)) return true
            // With the layout off, a pad's D-pad must not leak through
            // Keys.evdev as ordinary keyboard arrows.
            if (event.source.isControllerSource() ||
                event.isFromSource(InputDevice.SOURCE_DPAD) && event.device.isPhysicalController()) return false
        }
        if (event.action == KeyEvent.ACTION_MULTIPLE) {
            val text = event.characters ?: return false
            srv.postInput { type(text) }
            return true
        }
        val code = Keys.evdev(event) ?: return false
        HardwareKeyWatch.note(event)
        if (mode.rawKeys) return gameInput?.keyboard(event) == true
        val down = event.action == KeyEvent.ACTION_DOWN
        val repeat = event.repeatCount > 0 && down && !Keys.isModifier(code)
        srv.postInput {
            if (repeat) key(code, false)
            key(code, down)
        }
        return true
    }

    private var mouseButtons = 0
    private val mouseCodes = listOf(
        MotionEvent.BUTTON_PRIMARY to BTN_LEFT,
        MotionEvent.BUTTON_SECONDARY to BTN_RIGHT,
        MotionEvent.BUTTON_TERTIARY to BTN_MIDDLE,
    )

    private fun dismissedPopup(hit: SurfaceHit?): Boolean {
        val window = active ?: return false
        if (window.renderer?.hasPopups != true || hit?.inPopup == true) return false
        val srv = window.client.server
        synchronized(srv) {
            srv.popups.asReversed().filter { srv.toplevelOf(it.surface) === window }.forEach { it.dismiss() }
        }
        return true
    }

    private fun mouse(event: MotionEvent): Boolean {
        val srv = server ?: return false
        if (!gameInputEnabled) return false
        val hit = renderer?.hitTest(event.x, event.y)
        val old = mouseButtons
        val buttons = if (event.actionMasked == MotionEvent.ACTION_CANCEL) 0 else event.buttonState
        if (old == 0 && buttons != 0 && dismissedPopup(hit)) return true
        // A click starting on a letterbox bar has no target. Always release
        // held buttons even when the pointer ends the drag over a bar.
        mouseButtons = buttons
        val exit = event.actionMasked == MotionEvent.ACTION_HOVER_EXIT
        val dx = event.getAxisValue(MotionEvent.AXIS_HSCROLL)
        val dy = -event.getAxisValue(MotionEvent.AXIS_VSCROLL)
        if (gameInput != null) {
            if (hit != null) gameInput.pointer.position(hit.x, hit.y)
            for ((bit, code) in mouseCodes) {
                val down = buttons and bit != 0
                if ((old xor buttons) and bit != 0 && (!down || hit != null)) {
                    gameInput.pointer.mouse(event.deviceId, code, down)
                }
            }
            if (hit != null && (dx != 0f || dy != 0f)) srv.postInput {
                pointerAxis(dx * 15f, dy * 15f, AXIS_SOURCE_WHEEL, dy.roundToInt())
            }
            return true
        }
        srv.postInput {
            if (exit && old == 0) pointerMotion(null, 0f, 0f)
            else if (hit != null && (old == 0 || pointerFocus === hit.surface)) pointerMotion(hit.surface, hit.x, hit.y)
            for ((bit, code) in mouseCodes) {
                if (((old xor buttons) and bit) != 0) pointerButton(code, buttons and bit != 0)
            }
            if (dx != 0f || dy != 0f) pointerAxis(dx * 15f, dy * 15f, AXIS_SOURCE_WHEEL, dy.roundToInt())
        }
        return true
    }

    override fun onHoverEvent(event: MotionEvent) = mouse(event) || super.onHoverEvent(event)

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (!gameInputEnabled) return false
        if (event.actionMasked == MotionEvent.ACTION_SCROLL || event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE) {
            return mouse(event)
        }
        return super.onGenericMotionEvent(event)
    }

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downHit: SurfaceHit? = null
    private var startX = 0f
    private var startY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var direct = false
    private var moved = false
    private var held = false
    private val gamePress = Runnable { gameInput?.pointer?.touchPress() }
    private val contextClick = Runnable {
        val hit = downHit ?: return@Runnable
        held = true
        server?.postInput {
            pointerMotion(hit.surface, hit.x, hit.y)
            pointerButton(BTN_RIGHT, true)
            pointerButton(BTN_RIGHT, false)
        }
    }

    private fun releaseInput() {
        removeCallbacks(updateIme)
        tap = null
        removeCallbacks(contextClick)
        removeCallbacks(gamePress)
        gameInput?.release()
        val buttons = mouseButtons
        mouseButtons = 0
        val touch = downHit != null && direct
        val swipe = !game && downHit != null && !direct && moved
        downHit = null
        server?.postInput {
            if (touch) cancelTouches()
            if (swipe) pointerAxisStop()
            if (!game) for ((bit, code) in mouseCodes) if (buttons and bit != 0) pointerButton(code, false)
            pointerMotion(null, 0f, 0f)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val srv = server ?: return false
        if (!gameInputEnabled) return false
        if (event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE) return mouse(event)
        // Standalone clients only receive single-touch input. A second finger
        // opens controls without reserving a permanent title bar or covering app UI.
        if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            val show = event.pointerCount == 2 && !moved && !held &&
                event.eventTime - event.downTime < ViewConfiguration.getLongPressTimeout()
            releaseInput()
            if (show) controls()
            return true
        }
        val x = event.x
        val y = event.y
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            tap = null
            requestFocus()
            val hit = renderer?.hitTest(x, y)
            if (dismissedPopup(hit) || hit == null) return true
            downHit = hit
            startX = x
            startY = y
            lastX = x
            lastY = y
            moved = false
            held = false
            if (gameInput != null) {
                gameInput.pointer.touchStart(hit.x, hit.y)
                postDelayed(gamePress, ViewConfiguration.getTapTimeout().toLong())
                return true
            }
            direct = synchronized(srv) { srv.input.wantsTouch(hit.surface) }
            if (direct) srv.postInput { touchDown(hit.surface, 0, hit.x, hit.y) }
            else postDelayed(contextClick, ViewConfiguration.getLongPressTimeout().toLong())
            return true
        }
        val hit = downHit ?: return true
        val dx = x - startX
        val dy = y - startY
        if (!moved && hypot(dx, dy) > slop) {
            moved = true
            removeCallbacks(contextClick)
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (gameInput != null) {
                    if (moved) gameInput.pointer.touchMove(hit.x + dx / hit.scale, hit.y + dy / hit.scale)
                    return true
                }
                val scrollX = (lastX - x) / hit.scale
                val scrollY = (lastY - y) / hit.scale
                if (direct) srv.postInput { touchMotion(0, hit.x + dx / hit.scale, hit.y + dy / hit.scale) }
                else if (moved && !held) srv.postInput {
                    pointerMotion(hit.surface, hit.x, hit.y)
                    pointerAxis(scrollX, scrollY, AXIS_SOURCE_FINGER)
                }
                lastX = x
                lastY = y
            }
            MotionEvent.ACTION_CANCEL -> releaseInput()
            MotionEvent.ACTION_UP -> {
                removeCallbacks(contextClick)
                downHit = null
                when {
                    gameInput != null -> {
                        removeCallbacks(gamePress)
                        if (moved) gameInput.pointer.touchMove(hit.x + dx / hit.scale, hit.y + dy / hit.scale)
                        gameInput.pointer.touchEnd()
                    }
                    direct -> srv.postInput { touchUp(0) }
                    moved -> srv.postInput { pointerAxisStop() }
                    !held -> srv.postInput {
                        pointerMotion(hit.surface, hit.x, hit.y)
                        pointerButton(BTN_LEFT, true)
                        pointerButton(BTN_LEFT, false)
                    }
                }
                if (!held && !moved && !hit.inPopup &&
                    event.eventTime - event.downTime < ViewConfiguration.getLongPressTimeout()) {
                    // Tapping an already focused editor after Back may produce
                    // no new Wayland event. A later enable still arrives separately.
                    waitForTap = false
                    tap = hit
                    removeCallbacks(updateIme)
                    postOnAnimation(updateIme)
                }
            }
        }
        return true
    }
}
