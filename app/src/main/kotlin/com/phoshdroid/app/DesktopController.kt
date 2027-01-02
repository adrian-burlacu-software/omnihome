package com.phoshdroid.app

import android.content.SharedPreferences
import android.hardware.input.InputManager
import android.view.Choreographer
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Window
import androidx.core.content.edit
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.termux.x11.MainActivity
import com.termux.x11.input.InputStub
import java.io.File
import kotlin.math.hypot

private fun Int.hasSource(mask: Int) = this and mask == mask

internal fun Int.isControllerSource() =
    hasSource(InputDevice.SOURCE_GAMEPAD) || hasSource(InputDevice.SOURCE_JOYSTICK)

// Android may send dedicated buttons as keyboard input on a composite pad.
internal fun Int.isControllerKeySource(code: Int) =
    isControllerSource() || hasSource(InputDevice.SOURCE_DPAD) ||
        (hasSource(InputDevice.SOURCE_KEYBOARD) && code in KeyEvent.KEYCODE_BUTTON_A..KeyEvent.KEYCODE_BUTTON_MODE)

internal fun isPhysicalController(
    sources: Int,
    isVirtual: Boolean,
    hasControllerHardware: Boolean = true,
): Boolean =
    !isVirtual &&
        sources.isControllerSource() &&
        !sources.hasSource(InputDevice.SOURCE_TOUCHSCREEN) &&
        !sources.hasSource(InputDevice.SOURCE_STYLUS) &&
        hasControllerHardware

internal fun hasControllerHardwareCapabilities(
    controllerNumber: Int,
    isExternal: Boolean,
    hasGamepadButtons: Boolean,
    hasJoystickAxes: Boolean,
): Boolean =
    controllerNumber > 0 ||
        (isExternal && (hasGamepadButtons || hasJoystickAxes)) ||
        (!isExternal && hasGamepadButtons && hasJoystickAxes)

private val GAMEPAD_PROBE_KEYS = intArrayOf(
    KeyEvent.KEYCODE_BUTTON_A,
    KeyEvent.KEYCODE_BUTTON_B,
    KeyEvent.KEYCODE_BUTTON_X,
    KeyEvent.KEYCODE_BUTTON_Y,
    KeyEvent.KEYCODE_BUTTON_L1,
    KeyEvent.KEYCODE_BUTTON_R1,
    KeyEvent.KEYCODE_BUTTON_START,
    KeyEvent.KEYCODE_BUTTON_1,
)

internal fun InputDevice?.isPhysicalController(): Boolean {
    if (this == null) return false
    if (!isPhysicalController(sources, isVirtual, hasControllerHardware = true)) return false
    val hasButtons = runCatching { hasKeys(*GAMEPAD_PROBE_KEYS).any { it } }.getOrDefault(false)
    val hasAxes = runCatching {
        motionRanges.any { (it.source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK }
    }.getOrDefault(false)
    return hasControllerHardwareCapabilities(
        controllerNumber = controllerNumber,
        isExternal = isExternal,
        hasGamepadButtons = hasButtons,
        hasJoystickAxes = hasAxes,
    )
}

/** Merge physical buttons, a digital hat and analogue stick without repeating key-downs. */
internal class ControllerKeys(private val emit: (Int, Boolean) -> Unit) {
    private val held = mutableMapOf<Pair<Int, Int>, Int>()

    fun button(device: Int, control: Int, key: Int, down: Boolean) {
        val source = device to control
        if (down) {
            if (source in held) return
            if (key !in held.values) emit(key, true)
            held[source] = key
        } else {
            val previous = held.remove(source) ?: return
            if (previous !in held.values) emit(previous, false)
        }
    }

    fun axis(device: Int, axis: Int, value: Float, negative: Int, positive: Int) {
        // Negative control IDs keep axes distinct from Android key codes.
        val low = -2 * axis - 1
        val high = low - 1
        val left = value <= if (device to low in held) -0.35f else -0.60f
        val right = value >= if (device to high in held) 0.35f else 0.60f
        if (!left) button(device, low, negative, false)
        if (!right) button(device, high, positive, false)
        if (left) button(device, low, negative, true)
        if (right) button(device, high, positive, true)
    }

    fun release(device: Int? = null) {
        for ((source, key) in held.toMap()) {
            if (device == null || device == source.first) button(source.first, source.second, key, false)
        }
    }
}

/** Negative destinations are X mouse buttons, positive ones Android key codes. */
internal enum class ControllerLayout(val label: String) {
    OFF("Off"), ARROWS("Arrows"), WASD("WASD");

    fun button(source: Int, controllerDevice: Boolean, code: Int): Int? {
        if (this == OFF || !controllerDevice || !source.isControllerKeySource(code)) return null
        return when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> code
            KeyEvent.KEYCODE_DPAD_CENTER -> KeyEvent.KEYCODE_ENTER
            KeyEvent.KEYCODE_BUTTON_B -> KeyEvent.KEYCODE_ESCAPE
            KeyEvent.KEYCODE_BUTTON_A -> if (this == WASD) KeyEvent.KEYCODE_SPACE else KeyEvent.KEYCODE_ENTER
            KeyEvent.KEYCODE_BUTTON_X -> if (this == WASD) KeyEvent.KEYCODE_R else KeyEvent.KEYCODE_SPACE
            KeyEvent.KEYCODE_BUTTON_START -> if (this == WASD) KeyEvent.KEYCODE_ENTER else KeyEvent.KEYCODE_P
            else -> if (this == WASD) when (code) {
                KeyEvent.KEYCODE_BUTTON_Y -> KeyEvent.KEYCODE_E
                KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_L2 -> -InputStub.BUTTON_RIGHT
                KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_R2 -> -InputStub.BUTTON_LEFT
                KeyEvent.KEYCODE_BUTTON_THUMBL -> KeyEvent.KEYCODE_SHIFT_LEFT
                KeyEvent.KEYCODE_BUTTON_THUMBR -> KeyEvent.KEYCODE_C
                KeyEvent.KEYCODE_BUTTON_SELECT -> KeyEvent.KEYCODE_TAB
                else -> null
            } else null
        }
    }

    fun axes(keys: ControllerKeys, id: Int, read: (Int) -> Float) {
        if (this == OFF) return
        keys.axis(id, MotionEvent.AXIS_HAT_X, read(MotionEvent.AXIS_HAT_X),
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT)
        keys.axis(id, MotionEvent.AXIS_HAT_Y, read(MotionEvent.AXIS_HAT_Y),
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN)
        if (this == ARROWS) {
            keys.axis(id, MotionEvent.AXIS_X, read(MotionEvent.AXIS_X), KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT)
            keys.axis(id, MotionEvent.AXIS_Y, read(MotionEvent.AXIS_Y), KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN)
            return
        }
        keys.axis(id, MotionEvent.AXIS_X, read(MotionEvent.AXIS_X), KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_D)
        keys.axis(id, MotionEvent.AXIS_Y, read(MotionEvent.AXIS_Y), KeyEvent.KEYCODE_W, KeyEvent.KEYCODE_S)
        // Some pads expose both aliases and a digital button for each trigger.
        fun trigger(axis: Int, alias: Int, button: Int) {
            val pressure = maxOf(read(axis), read(alias)).coerceIn(0f, 1f)
            keys.axis(id, axis, pressure, -button, -button)
        }
        trigger(MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE, InputStub.BUTTON_RIGHT)
        trigger(MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS, InputStub.BUTTON_LEFT)
    }
}

/** The right stick sends velocity. Keep moving even when Android stops reporting a steady axis. */
internal class StickPointer {
    private var owner: Int? = null
    private var vx = 0f
    private var vy = 0f
    val moving get() = owner != null

    fun aim(device: Int, x: Float, y: Float) {
        val distance = hypot(x, y)
        if (!distance.isFinite() || distance <= 0.20f) return release(device)
        val strength = (distance.coerceAtMost(1f) - 0.20f) / 0.80f
        val speed = strength * strength * 1400f / distance
        vx = x * speed
        vy = y * speed
        owner = device
    }

    fun advance(seconds: Float, move: (Float, Float) -> Unit) {
        if (!moving) return
        val dt = seconds.coerceIn(0f, 0.032f)
        move(vx * dt, vy * dt)
    }

    fun release(device: Int? = null) {
        if (device == null || owner == device) owner = null
    }
}

/** Only the Steam Input choice survives process death. Never capture outside the focused guest. */
internal object DesktopController {
    private const val STEAM_INPUT = "controller.steamInput"

    fun restoreSteamInput(settings: SharedPreferences) {
        steamInput = settings.getBoolean(STEAM_INPUT, false)
    }

    fun chooseSteamInput(settings: SharedPreferences, enabled: Boolean) {
        settings.edit { putBoolean(STEAM_INPUT, enabled) }
        steamInput = enabled
    }

    // An explicit Off is different from a first launch after updating from 11.17.
    fun offerSteamInput(id: String, settings: SharedPreferences, connected: () -> Boolean) =
        id != SteamWindow.POWDER && SteamWindow.appId(id) != null &&
            layout == ControllerLayout.OFF && !settings.contains(STEAM_INPUT) && connected()

    var steamInput = false
        set(value) {
            if (field != value) active?.release()
            field = value
        }

    private var steamPad: SteamPad? = null
        set(value) {
            if (field !== value) active?.release()
            field = value
        }
    val steamAttached get() = steamPad?.ready == true
    private val nativePad get() = steamPad?.takeIf { steamInput && it.ready }?.input

    fun startSteamPad(directory: File): DesktopSteamPad? =
        if (steamInput) DesktopSteamPad(directory) { steamPad = it } else null

    var layout = ControllerLayout.OFF
        set(value) {
            if (field != value) active?.release()
            field = value
        }

    private var active: Session? = null

    fun filteredKey(activity: MainActivity, event: KeyEvent): Boolean =
        active?.takeIf { it.activity === activity }?.button(event) == true

    fun install(activity: MainActivity) {
        val original = activity.window.callback ?: return
        val manager = activity.getSystemService(InputManager::class.java) ?: return
        val session = Session(activity, manager, original)
        activity.lifecycle.addObserver(session)
        activity.window.callback = session
    }

    private class Session(
        val activity: MainActivity,
        private val manager: InputManager,
        private val original: Window.Callback,
    ) : Window.Callback by original, DefaultLifecycleObserver, InputManager.InputDeviceListener, Choreographer.FrameCallback {
        private val view get() = activity.lorieView?.takeIf { it.connected() }
        private val keys = ControllerKeys { key, down ->
            if (key < 0) view?.sendMouseEvent(0f, 0f, -key, down, true)
            else view?.sendKeyEvent(0, key, down)
        }
        private val pointer = StickPointer()
        private val choreographer = Choreographer.getInstance()
        private var previousFrame = 0L
        private var resumed = false
        private val capturing get() = active === this && resumed && activity.hasWindowFocus() &&
            (nativePad != null || layout != ControllerLayout.OFF) && view != null

        override fun onInputDeviceAdded(id: Int) = Unit
        override fun onInputDeviceChanged(id: Int) = release(id)
        override fun onInputDeviceRemoved(id: Int) = release(id)

        fun release(id: Int? = null) {
            if (active === this) steamPad?.input?.release(id)
            keys.release(id)
            pointer.release(id)
            if (!pointer.moving) {
                choreographer.removeFrameCallback(this)
                previousFrame = 0L
            }
        }

        private fun focus(hasFocus: Boolean) {
            if (hasFocus && resumed) {
                if (active === this) return
                active?.focus(false)
                active = this
                manager.registerInputDeviceListener(this, null)
            } else if (active === this) {
                manager.unregisterInputDeviceListener(this)
                release()
                active = null
            }
        }

        override fun onResume(owner: LifecycleOwner) {
            resumed = true
            focus(activity.hasWindowFocus())
        }

        override fun onPause(owner: LifecycleOwner) {
            resumed = false
            focus(false)
        }

        override fun onWindowFocusChanged(hasFocus: Boolean) {
            focus(hasFocus)
            original.onWindowFocusChanged(hasFocus)
        }

        fun button(event: KeyEvent): Boolean {
            if (!capturing) return false
            nativePad?.let { return it.button(event) }
            val key = layout.button(event.source, event.device.isPhysicalController(), event.keyCode) ?: return false
            keys.button(event.deviceId, event.keyCode, key, event.action == KeyEvent.ACTION_DOWN && !event.isCanceled)
            return true
        }

        override fun dispatchKeyEvent(event: KeyEvent) = button(event) || original.dispatchKeyEvent(event)

        override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
            if (!event.source.isControllerSource() || !capturing)
                return original.dispatchGenericMotionEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
                // The device may already have disappeared by the time cancellation arrives.
                release(event.deviceId)
                return true
            }
            val device = event.device
            if (event.actionMasked != MotionEvent.ACTION_MOVE || !device.isPhysicalController())
                return original.dispatchGenericMotionEvent(event)
            nativePad?.let { pad ->
                pad.motion(event.deviceId, device.hasStandardRightStick()) { event.getAxisValue(it) }
                return true
            }
            for (i in 0 until event.historySize) {
                layout.axes(keys, event.deviceId) { event.getHistoricalAxisValue(it, i) }
            }
            layout.axes(keys, event.deviceId) { event.getAxisValue(it) }
            if (layout == ControllerLayout.WASD) {
                val standard = device.hasStandardRightStick()
                val moving = pointer.moving
                pointer.aim(event.deviceId,
                    event.getAxisValue(if (standard) MotionEvent.AXIS_Z else MotionEvent.AXIS_RX),
                    event.getAxisValue(if (standard) MotionEvent.AXIS_RZ else MotionEvent.AXIS_RY))
                if (!moving && pointer.moving) choreographer.postFrameCallback(this)
                if (moving && !pointer.moving) {
                    choreographer.removeFrameCallback(this)
                    previousFrame = 0L
                }
            }
            return true
        }

        override fun doFrame(frameTimeNanos: Long) {
            if (!capturing) return release()
            val dt = if (previousFrame == 0L) 1f / 60f else (frameTimeNanos - previousFrame) / 1e9f
            previousFrame = frameTimeNanos
            pointer.advance(dt) { dx, dy ->
                view?.sendMouseEvent(dx, dy, InputStub.BUTTON_UNDEFINED, false, true)
            }
            if (pointer.moving) choreographer.postFrameCallback(this)
        }
    }
}
