package com.phoshdroid.app

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import kotlin.math.roundToInt

internal fun InputDevice?.hasStandardRightStick() =
    this != null && getMotionRange(MotionEvent.AXIS_Z) != null && getMotionRange(MotionEvent.AXIS_RZ) != null

/** XInput button bits, Android stick signs (positive Y points down), unsigned trigger travel. */
internal data class SteamPadFrame(
    val buttons: Int = 0,
    val lx: Int = 0,
    val ly: Int = 0,
    val rx: Int = 0,
    val ry: Int = 0,
    val lt: Int = 0,
    val rt: Int = 0,
    val reset: Boolean = false,
) {
    val engaged: Boolean
        get() = buttons != 0 || lx != 0 || ly != 0 || rx != 0 || ry != 0 || lt != 0 || rt != 0
}

/** A single physical controller owns the slot until removal or loss of focus. */
internal class SteamPadInput(private val send: (SteamPadFrame) -> Unit) {
    private var owner: Int? = null
    private val held = mutableMapOf<Int, Int>()
    private var axes = SteamPadFrame()
    private var last = SteamPadFrame()

    fun button(event: KeyEvent): Boolean {
        val device = event.device
        val analog = when (event.keyCode) {
            KeyEvent.KEYCODE_BUTTON_L2 -> device?.getMotionRange(MotionEvent.AXIS_LTRIGGER) != null ||
                device?.getMotionRange(MotionEvent.AXIS_BRAKE) != null
            KeyEvent.KEYCODE_BUTTON_R2 -> device?.getMotionRange(MotionEvent.AXIS_RTRIGGER) != null ||
                device?.getMotionRange(MotionEvent.AXIS_GAS) != null
            else -> false
        }
        return button(event.deviceId, event.source, device.isPhysicalController(), event.keyCode,
            event.action == KeyEvent.ACTION_DOWN && !event.isCanceled, event.repeatCount, analog)
    }

    fun button(
        device: Int, source: Int, physical: Boolean, key: Int, down: Boolean, repeat: Int,
        analogTrigger: Boolean,
    ): Boolean {
        if (!physical || !source.isControllerKeySource(key)) return false
        val bit = when (key) {
            KeyEvent.KEYCODE_DPAD_UP -> UP
            KeyEvent.KEYCODE_DPAD_DOWN -> DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> RIGHT
            KeyEvent.KEYCODE_BUTTON_START -> 0x0010
            KeyEvent.KEYCODE_BUTTON_SELECT -> 0x0020
            KeyEvent.KEYCODE_BUTTON_THUMBL -> 0x0040
            KeyEvent.KEYCODE_BUTTON_THUMBR -> 0x0080
            KeyEvent.KEYCODE_BUTTON_L1 -> 0x0100
            KeyEvent.KEYCODE_BUTTON_R1 -> 0x0200
            KeyEvent.KEYCODE_BUTTON_MODE -> 0x0400
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER -> 0x1000
            KeyEvent.KEYCODE_BUTTON_B -> 0x2000
            KeyEvent.KEYCODE_BUTTON_X -> 0x4000
            KeyEvent.KEYCODE_BUTTON_Y -> 0x8000
            // Some pads emit a digital key at a threshold during the same analogue press.
            KeyEvent.KEYCODE_BUTTON_L2 -> if (analogTrigger) return true else DIGITAL_LT
            KeyEvent.KEYCODE_BUTTON_R2 -> if (analogTrigger) return true else DIGITAL_RT
            else -> return false
        }
        if (owner != null && device != owner || down && repeat > 0) return true
        if (down) held[key] = bit else held.remove(key)
        update(device)
        return true
    }

    fun motion(device: Int, standardRightStick: Boolean, read: (Int) -> Float) {
        if (owner != null && device != owner) return
        fun axis(code: Int) = read(code).takeIf { it.isFinite() } ?: 0f
        fun stick(code: Int) = (axis(code).coerceIn(-1f, 1f) * 32767f).roundToInt()
        fun trigger(code: Int, alias: Int) = (maxOf(axis(code), axis(alias)).coerceIn(0f, 1f) * 255f).roundToInt()
        val x = axis(MotionEvent.AXIS_HAT_X)
        val y = axis(MotionEvent.AXIS_HAT_Y)
        var hat = 0
        if (x < -.5f) hat = hat or LEFT
        if (x > .5f) hat = hat or RIGHT
        if (y < -.5f) hat = hat or UP
        if (y > .5f) hat = hat or DOWN
        axes = SteamPadFrame(
            hat, stick(MotionEvent.AXIS_X), stick(MotionEvent.AXIS_Y),
            stick(if (standardRightStick) MotionEvent.AXIS_Z else MotionEvent.AXIS_RX),
            stick(if (standardRightStick) MotionEvent.AXIS_RZ else MotionEvent.AXIS_RY),
            trigger(MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE),
            trigger(MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS),
        )
        update(device)
    }

    private fun update(device: Int) {
        val bits = held.values.fold(0) { a, b -> a or b }
        val next = axes.copy(
            buttons = axes.buttons or (bits and 0xffff),
            lt = if (bits and DIGITAL_LT != 0) 255 else axes.lt,
            rt = if (bits and DIGITAL_RT != 0) 255 else axes.rt,
        )
        if (last == next) return
        owner = device
        last = next
        send(next)
    }

    fun release(device: Int? = null) {
        if (owner == null || device != null && device != owner) return
        owner = null
        held.clear()
        axes = SteamPadFrame()
        val cleared = SteamPadFrame(reset = true)
        if (last != cleared) send(cleared)
        last = cleared
    }

    private companion object {
        const val UP = 1
        const val DOWN = 2
        const val LEFT = 4
        const val RIGHT = 8
        const val DIGITAL_LT = 0x10000
        const val DIGITAL_RT = 0x20000
    }
}
