package com.phoshdroid.app

import android.hardware.input.InputManager
import android.view.Choreographer
import android.view.KeyEvent
import android.view.MotionEvent
import com.termux.x11.input.InputStub
import dev.omalauncher.wayland.BTN_LEFT
import dev.omalauncher.wayland.BTN_RIGHT
import dev.omalauncher.wayland.Keys
import dev.omalauncher.wayland.OutputInfo
import dev.omalauncher.wayland.XdgToplevel

/** The nested compositor sees one fixed output, independent of Android density and rotation. */
internal val gameOutput = OutputInfo(SteamWindow.WIDTH, SteamWindow.HEIGHT, 1, 280, 158)

/** The game and Steam share the same Android surface. Revoke the text connection on handoff. */
internal enum class GameInputMode(val editor: Boolean = false) {
    HIDDEN, PROMPT(true), PLAY, REQUESTED(true), TYPING(true);

    // With a hardware keyboard attached Android may never show the requested IME.
    val rawKeys get() = this == PLAY || this == REQUESTED

    fun display(visible: Boolean, playing: Boolean) = when {
        !visible -> HIDDEN
        !playing -> PROMPT
        this == REQUESTED || this == TYPING -> this
        else -> PLAY
    }

    // Insets can still report hidden between the explicit request and the IME animation.
    fun keyboard(visible: Boolean) = when {
        this == REQUESTED && visible -> TYPING
        this == TYPING && !visible -> PLAY
        else -> this
    }
}

/** Android repeats must neither release a held key nor start a new press after focus loss. */
internal fun ControllerKeys.gameKey(device: Int, key: Int, down: Boolean, repeatCount: Int) {
    if (!down || repeatCount == 0) button(device, key, key, down)
}

/** The three input methods share a pointer in guest pixels, including button ownership. */
internal class GamePointer(
    private val move: (Float, Float) -> Unit,
    button: (Int, Boolean) -> Unit,
) {
    // Physical mice keep their device IDs. ControllerKeys has already
    // combined the triggers from all pads before they reach this pointer.
    private companion object {
        const val PAD = Int.MIN_VALUE
        const val TOUCH = Int.MIN_VALUE + 1
    }

    private val buttons = ControllerKeys(button)
    private var x = gameOutput.widthPx / 2f
    private var y = gameOutput.heightPx / 2f
    private var pending = false

    fun position(px: Float, py: Float) {
        if (!px.isFinite() || !py.isFinite()) return
        x = px.coerceIn(0f, gameOutput.widthPx - 1f)
        y = py.coerceIn(0f, gameOutput.heightPx - 1f)
        move(x, y)
    }

    fun aim(dx: Float, dy: Float) = position(x + dx, y + dy)

    fun pad(code: Int, down: Boolean) {
        if (down) move(x, y) // A trigger can be the first pointer event after focus.
        buttons.button(PAD, code, code, down)
    }

    fun mouse(id: Int, code: Int, down: Boolean) = buttons.button(id, code, code, down)

    // Wait briefly for a second finger to request controls. Start a drag at
    // the original point as soon as the finger moves past the touch slop.
    fun touchStart(px: Float, py: Float) {
        pending = true
        position(px, py)
    }

    fun touchPress() {
        if (!pending) return
        pending = false
        buttons.button(TOUCH, BTN_LEFT, BTN_LEFT, true)
    }

    fun touchMove(px: Float, py: Float) {
        touchPress()
        position(px, py)
    }

    fun touchEnd() {
        touchPress()
        buttons.release(TOUCH)
    }

    fun release(device: Int? = null) {
        if (device == null) pending = false
        buttons.release(device)
    }
}

/** Only a focused, visible game owns a device listener and a right-stick frame callback. */
internal class GameWindowInput(private val manager: InputManager?) :
    InputManager.InputDeviceListener, Choreographer.FrameCallback {
    var steamPad: SteamPad? = null
    private val nativePad get() = steamPad?.takeIf { DesktopController.steamInput && it.ready }?.input
    private var target: XdgToplevel? = null
    private val choreographer = Choreographer.getInstance()
    private var previousFrame = 0L
    private val stick = StickPointer()
    val pointer = GamePointer(
        move = { x, y ->
            target?.let { window -> window.client.server.postInput { pointerMotion(window.surface, x, y) } }
        },
        button = { code, down ->
            target?.client?.server?.postInput { pointerButton(code, down) }
        },
    )

    private val keys = ControllerKeys { code, down ->
        when (code) {
            -InputStub.BUTTON_LEFT -> pointer.pad(BTN_LEFT, down)
            -InputStub.BUTTON_RIGHT -> pointer.pad(BTN_RIGHT, down)
            else -> {
                val window = target
                val scan = Keys.evdev(KeyEvent(KeyEvent.ACTION_DOWN, code))
                if (window != null && scan != null) window.client.server.postInput {
                    if (keyboardFocus === window.surface) key(scan, down)
                }
            }
        }
    }

    fun focus(next: XdgToplevel?) {
        if (target === next) return
        if (target != null) {
            manager?.unregisterInputDeviceListener(this)
            release()
        }
        target = next
        if (next != null) manager?.registerInputDeviceListener(this, null)
    }

    override fun onInputDeviceAdded(id: Int) = Unit
    override fun onInputDeviceChanged(id: Int) = release(id)
    override fun onInputDeviceRemoved(id: Int) = release(id)

    fun release(device: Int? = null) {
        steamPad?.input?.release(device)
        keys.release(device)
        stick.release(device)
        pointer.release(device)
        if (!stick.moving) {
            choreographer.removeFrameCallback(this)
            previousFrame = 0L
        }
    }

    fun button(event: KeyEvent): Boolean {
        if (target == null) return false
        val device = event.device
        val down = event.action == KeyEvent.ACTION_DOWN && !event.isCanceled
        nativePad?.let { pad ->
            val analog = when (event.keyCode) {
                KeyEvent.KEYCODE_BUTTON_L2 -> device?.getMotionRange(MotionEvent.AXIS_LTRIGGER) != null ||
                    device?.getMotionRange(MotionEvent.AXIS_BRAKE) != null
                KeyEvent.KEYCODE_BUTTON_R2 -> device?.getMotionRange(MotionEvent.AXIS_RTRIGGER) != null ||
                    device?.getMotionRange(MotionEvent.AXIS_GAS) != null
                else -> false
            }
            return pad.button(event.deviceId, event.source, device.isPhysicalController(), event.keyCode,
                down, event.repeatCount, analog)
        }
        val code = DesktopController.layout.button(event.source, device.isPhysicalController(), event.keyCode)
            ?: return false
        keys.button(event.deviceId, event.keyCode, code, down)
        return true
    }

    fun keyboard(event: KeyEvent): Boolean {
        if (target == null) return false
        // Use the same held-key set as gamepad mappings. Releasing a controller's
        // left stick while holding W on a keyboard must not stop movement.
        keys.gameKey(event.deviceId, event.keyCode,
            event.action == KeyEvent.ACTION_DOWN && !event.isCanceled, event.repeatCount)
        return true
    }

    fun motion(event: MotionEvent): Boolean {
        val layout = DesktopController.layout
        val pad = nativePad
        if (target == null || !event.source.isControllerSource() || (pad == null && layout == ControllerLayout.OFF)) return false
        val id = event.deviceId
        if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
            release(id)
            return true
        }
        val device = event.device ?: return false
        if (!device.isPhysicalController() || event.actionMasked != MotionEvent.ACTION_MOVE) return false
        val standard = device.getMotionRange(MotionEvent.AXIS_Z) != null &&
            device.getMotionRange(MotionEvent.AXIS_RZ) != null
        if (pad != null) {
            pad.motion(id, standard) { event.getAxisValue(it) }
            return true
        }
        for (sample in 0 until event.historySize) {
            layout.axes(keys, id) { event.getHistoricalAxisValue(it, sample) }
        }
        layout.axes(keys, id) { event.getAxisValue(it) }
        if (layout == ControllerLayout.WASD) {
            val moving = stick.moving
            stick.aim(id, event.getAxisValue(if (standard) MotionEvent.AXIS_Z else MotionEvent.AXIS_RX),
                event.getAxisValue(if (standard) MotionEvent.AXIS_RZ else MotionEvent.AXIS_RY))
            if (!moving && stick.moving) choreographer.postFrameCallback(this)
            if (moving && !stick.moving) {
                choreographer.removeFrameCallback(this)
                previousFrame = 0L
            }
        }
        return true
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (target == null || DesktopController.layout != ControllerLayout.WASD) return release()
        if (!stick.moving) return
        val elapsed = if (previousFrame == 0L) 1f / 60 else (frameTimeNanos - previousFrame) / 1e9f
        previousFrame = frameTimeNanos
        stick.advance(elapsed, pointer::aim)
        choreographer.postFrameCallback(this)
    }
}
