package com.phoshdroid.app

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import com.termux.x11.input.InputStub
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files

class DesktopControllerTest {
    private val events = mutableListOf<Pair<Int, Boolean>>()
    private val keys = ControllerKeys { key, state -> events.add(key to state) }

    @Test fun `Desktop starts with a neutral pad only after opt in and detaches at shutdown`(@TempDir dir: File) {
        val enabled = DesktopController.steamInput
        try {
            val raw = File(dir, "steam-pad")
            val marker = File(dir, "steam-pad-ready").apply { createNewFile() }
            DesktopController.steamInput = false
            assertNull(DesktopController.startSteamPad(dir))
            assertFalse(raw.exists())
            DesktopController.steamInput = true
            val session = checkNotNull(DesktopController.startSteamPad(dir))
            session.use {
                assertEquals(32L, raw.length())
                assertTrue(raw.readBytes().slice(8..27).all { it == 0.toByte() })
                assertTrue(DesktopController.steamAttached)
                marker.delete()
                session.refresh(removed = true)
                assertFalse(DesktopController.steamAttached)
                marker.createNewFile()
                session.refresh()
                assertTrue(DesktopController.steamAttached)
            }
            session.refresh()
            assertFalse(DesktopController.steamAttached)
        } finally {
            DesktopController.steamInput = enabled
        }
    }

    @Test fun `only a fresh empty Steam marker routes Desktop input and a restart keeps the writer`(@TempDir dir: File) {
        var routed: SteamPad? = null
        File(dir, "steam-pad-wine").createNewFile()
        DesktopSteamPad(dir) { routed = it }.use { session ->
            assertNull(routed)
            val marker = File(dir, "steam-pad-ready")
            marker.writeText("invalid")
            session.refresh()
            assertNull(routed)
            marker.delete()
            Files.createSymbolicLink(marker.toPath(), File(dir, "steam-pad-wine").toPath())
            session.refresh()
            assertNull(routed)
            marker.delete()
            marker.createNewFile()
            session.refresh()
            val first = checkNotNull(routed)
            // A second Steam client can replace the first marker before the main thread handles DELETE.
            session.refresh(removed = true)
            assertNull(routed)
            session.refresh()
            assertSame(first, routed)
        }
        assertNull(routed)
    }

    @Test fun `stick ignores drift and releases on reversal before pressing the opposite key`() {
        for (value in listOf(-0.22f, -0.61f, -0.48f, 0.91f, 0.50f, 0.0f)) keys.axis(4, 0, value, 21, 22)
        assertEquals(listOf(21 to true, 21 to false, 22 to true, 22 to false), events)
    }

    @Test fun `hat and button do not release each other even across devices`() {
        keys.button(1, 21, 21, true)
        keys.button(1, 21, 21, true)
        keys.axis(2, 15, -1f, 21, 22)
        keys.release(1)
        assertEquals(listOf(21 to true), events)
        keys.release(2)
        assertEquals(listOf(21 to true, 21 to false), events)
    }

    @Test fun `focus loss clears exactly the pressed keys`() {
        keys.button(5, 96, 66, true)
        keys.axis(5, 1, .8f, 19, 20)
        keys.release()
        keys.release()
        keys.button(5, 96, 66, false)
        assertEquals(listOf(66 to true, 20 to true, 66 to false, 20 to false), events)
    }

    @Test fun `mapping stays off by default and never captures keyboards or remote controls`() {
        assertNull(ControllerLayout.OFF.button(InputDevice.SOURCE_GAMEPAD, true, KeyEvent.KEYCODE_BUTTON_A))
        ControllerLayout.OFF.axes(keys, 1) { 1f }
        assertTrue(events.isEmpty())
        for (layout in ControllerLayout.entries) {
            assertNull(layout.button(InputDevice.SOURCE_KEYBOARD, false, KeyEvent.KEYCODE_DPAD_LEFT))
            assertNull(layout.button(InputDevice.SOURCE_KEYBOARD, true, KeyEvent.KEYCODE_DPAD_UP))
            assertNull(layout.button(InputDevice.SOURCE_DPAD, false, KeyEvent.KEYCODE_DPAD_CENTER))
            assertNull(layout.button(InputDevice.SOURCE_GAMEPAD, true, KeyEvent.KEYCODE_BACK))
        }
    }

    @Test fun `joystick only and gamepad only devices can send separate hat and button reports`() {
        for (source in listOf(InputDevice.SOURCE_JOYSTICK, InputDevice.SOURCE_GAMEPAD)) {
            val connected = isPhysicalController(source, isVirtual = false)
            assertTrue(connected)
            assertTrue(source.isControllerSource())
            val layout = ControllerLayout.WASD
            assertEquals(KeyEvent.KEYCODE_SPACE, layout.button(source, connected, KeyEvent.KEYCODE_BUTTON_A))
            assertEquals(KeyEvent.KEYCODE_SPACE,
                layout.button(InputDevice.SOURCE_KEYBOARD, connected, KeyEvent.KEYCODE_BUTTON_A))
            assertEquals(KeyEvent.KEYCODE_DPAD_UP,
                layout.button(InputDevice.SOURCE_DPAD, connected, KeyEvent.KEYCODE_DPAD_UP))
            assertNull(layout.button(InputDevice.SOURCE_KEYBOARD, connected, KeyEvent.KEYCODE_DPAD_UP))
        }
    }

    @Test fun `only physical controllers count and a combined device counts once`() {
        val combined = InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_JOYSTICK or InputDevice.SOURCE_DPAD
        val devices = listOf(combined, InputDevice.SOURCE_JOYSTICK, InputDevice.SOURCE_GAMEPAD,
            InputDevice.SOURCE_DPAD, InputDevice.SOURCE_KEYBOARD, InputDevice.SOURCE_MOUSE)
        assertEquals(3, devices.count { isPhysicalController(it, isVirtual = false) })
        assertFalse((null as InputDevice?).isPhysicalController())
        for (source in devices) {
            val virtual = isPhysicalController(source, isVirtual = true)
            assertFalse(virtual)
            assertNull(ControllerLayout.WASD.button(source, virtual, KeyEvent.KEYCODE_BUTTON_A))
        }
    }

    @Test fun `remote and pointer motion cannot steer the game even on a composite device`() {
        for (source in listOf(InputDevice.SOURCE_DPAD, InputDevice.SOURCE_KEYBOARD,
                InputDevice.SOURCE_MOUSE, InputDevice.SOURCE_TOUCHPAD, InputDevice.SOURCE_TOUCHSCREEN)) {
            assertFalse(source.isControllerSource())
            assertFalse(isPhysicalController(source, isVirtual = false))
        }
        assertNull(ControllerLayout.WASD.button(InputDevice.SOURCE_MOUSE, true, KeyEvent.KEYCODE_BUTTON_A))
    }

    @Test fun `controller key sources share the same actions with a separate arrows layout`() {
        val game = ControllerLayout.WASD
        val legacy = ControllerLayout.ARROWS
        for (source in listOf(InputDevice.SOURCE_GAMEPAD, InputDevice.SOURCE_JOYSTICK, InputDevice.SOURCE_KEYBOARD)) {
            assertEquals(KeyEvent.KEYCODE_SPACE, game.button(source, true, KeyEvent.KEYCODE_BUTTON_A))
            assertEquals(KeyEvent.KEYCODE_ENTER, legacy.button(source, true, KeyEvent.KEYCODE_BUTTON_A))
            assertEquals(KeyEvent.KEYCODE_ENTER, game.button(source, true, KeyEvent.KEYCODE_BUTTON_START))
            assertEquals(KeyEvent.KEYCODE_P, legacy.button(source, true, KeyEvent.KEYCODE_BUTTON_START))
        }
        assertEquals(KeyEvent.KEYCODE_DPAD_UP, game.button(InputDevice.SOURCE_DPAD, true, KeyEvent.KEYCODE_DPAD_UP))
        assertNull(legacy.button(InputDevice.SOURCE_GAMEPAD, true, KeyEvent.KEYCODE_BUTTON_R2))
    }

    @Test fun `movement and dpad stay independent and stop on disconnect`() {
        ControllerLayout.WASD.axes(keys, 3) {
            when (it) {
                MotionEvent.AXIS_HAT_Y -> 1f
                MotionEvent.AXIS_X -> .8f
                MotionEvent.AXIS_Y -> -.8f
                else -> 0f
            }
        }
        val held = listOf(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_D, KeyEvent.KEYCODE_W)
        assertEquals(held.map { it to true }, events)
        keys.release(3)
        assertEquals(held.map { it to true } + held.map { it to false }, events)
    }

    @Test fun `trigger axes and button reports hold a single mouse click until all release`() {
        val layout = ControllerLayout.WASD
        val trigger = KeyEvent.KEYCODE_BUTTON_R2
        val click = checkNotNull(layout.button(InputDevice.SOURCE_GAMEPAD, true, trigger))
        assertEquals(-InputStub.BUTTON_LEFT, click)
        layout.axes(keys, 2) { if (it == MotionEvent.AXIS_RTRIGGER) .75f else 0f }
        keys.button(2, trigger, click, true)
        layout.axes(keys, 2) { if (it == MotionEvent.AXIS_GAS) .4f else 0f }
        keys.button(2, trigger, click, false)
        assertEquals(listOf(click to true), events)
        layout.axes(keys, 2) { if (it == MotionEvent.AXIS_BRAKE) 1f else 0f }
        keys.release()
        assertEquals(listOf(click to true, -InputStub.BUTTON_RIGHT to true, click to false,
            -InputStub.BUTTON_RIGHT to false), events)
    }

    @Test fun `right stick runs between reports ignores drift and stops only for its own device or focus loss`() {
        val pointer = StickPointer()
        pointer.aim(3, .09f, -.1f)
        assertFalse(pointer.moving)
        pointer.aim(3, 1f, 0f)
        pointer.aim(4, 0f, 0f)
        pointer.release(4)
        assertTrue(pointer.moving)
        var moved = 0f
        repeat(3) { pointer.advance(.01f) { dx, dy -> moved += dx; assertEquals(0f, dy) } }
        assertEquals(42f, moved, .001f)
        pointer.advance(1f) { dx, _ -> assertTrue(dx < 45f) }
        pointer.release(3)
        assertFalse(pointer.moving)
        pointer.aim(4, .75f, .75f)
        pointer.advance(.01f) { dx, dy ->
            assertEquals(dx, dy)
            assertTrue(dx in 9f..10f)
        }
        pointer.release()
        pointer.advance(.01f) { _, _ -> error("Pointer moved after focus loss") }
    }

    @Test fun `styluses touchscreens and internal OEM uinput pseudo-devices are not physical controllers`() {
        val stylusJoystick = InputDevice.SOURCE_KEYBOARD or InputDevice.SOURCE_TOUCHSCREEN or
            InputDevice.SOURCE_STYLUS or InputDevice.SOURCE_JOYSTICK
        assertFalse(isPhysicalController(stylusJoystick, isVirtual = false))
        val touchGamepad = InputDevice.SOURCE_TOUCHSCREEN or InputDevice.SOURCE_GAMEPAD
        assertFalse(isPhysicalController(touchGamepad, isVirtual = false))

        // Internal OEM devices (e.g. uinput-xiaomi, Xiaomi Consumer) report controllerNum=0 without real axes/buttons.
        assertFalse(hasControllerHardwareCapabilities(
            controllerNumber = 0, isExternal = false, hasGamepadButtons = false, hasJoystickAxes = false,
        ))
        assertFalse(hasControllerHardwareCapabilities(
            controllerNumber = 0, isExternal = false, hasGamepadButtons = true, hasJoystickAxes = false,
        ))
        // Real external Bluetooth/USB pads and built-in gaming handheld controllers pass cleanly.
        assertTrue(hasControllerHardwareCapabilities(
            controllerNumber = 1, isExternal = true, hasGamepadButtons = false, hasJoystickAxes = false,
        ))
        assertTrue(hasControllerHardwareCapabilities(
            controllerNumber = 1, isExternal = false, hasGamepadButtons = true, hasJoystickAxes = true,
        ))
        assertTrue(hasControllerHardwareCapabilities(
            controllerNumber = 0, isExternal = true, hasGamepadButtons = true, hasJoystickAxes = false,
        ))
        assertTrue(hasControllerHardwareCapabilities(
            controllerNumber = 0, isExternal = false, hasGamepadButtons = true, hasJoystickAxes = true,
        ))
    }

    @Test fun `games trigger is empty coalesces repeated taps and refuses redirected paths`(@TempDir root: File) {
        assertFalse(GameRequest.enqueue(root))
        val runtime = File(root, "usr/tmp/omarchy-runtime").apply { mkdirs() }
        val marker = File(runtime, "open-games")
        repeat(2) { assertTrue(GameRequest.enqueue(root)) }
        assertTrue(marker.isFile)
        assertEquals(0L, marker.length())
        marker.delete()
        val outside = File(root, "untouched").apply { writeText("user file") }
        Files.createSymbolicLink(marker.toPath(), outside.toPath())
        assertFalse(GameRequest.enqueue(root))
        assertEquals("user file", outside.readText())
        marker.delete()
        runtime.delete()
        Files.createSymbolicLink(runtime.toPath(), root.toPath())
        assertFalse(GameRequest.enqueue(root))
        assertFalse(File(root, "open-games").exists())
    }
}
