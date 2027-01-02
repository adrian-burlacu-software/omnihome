package com.phoshdroid.app

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class SteamPadTest {
    private val id = SteamWindow.key("292030")
    private val frames = mutableListOf<SteamPadFrame>()
    private val pad = SteamPadInput { frames.add(it) }

    private fun key(
        code: Int, down: Boolean = true, device: Int = 5, source: Int = InputDevice.SOURCE_GAMEPAD,
        physical: Boolean = true, repeat: Int = 0, analog: Boolean = false,
    ) = pad.button(device, source, physical, code, down, repeat, analog)

    @Test fun `only an opted in Steam launch creates a stream and live toggles expose the fallback`() {
        assertNull(SteamPad.forLaunch(id, enabled = false))
        assertNull(SteamPad.forLaunch("steam:../123", enabled = true))
        assertNull(SteamPad.forLaunch("foo.desktop", enabled = true))
        assertNull(SteamPad.forLaunch(SteamWindow.POWDER, enabled = true))
        val fallback = ControllerLayout.WASD
        assertEquals("WASD", SteamPad.label(SteamWindow.POWDER, true, null, fallback))
        assertEquals("WASD", SteamPad.label(id, false, null, fallback))
        assertEquals("WASD · Relaunch for Steam Input", SteamPad.label(id, true, null, fallback))
    }

    @Test fun `each Android gamepad button sets and releases its XInput bit`() {
        val codes = listOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_SELECT,
            KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR, KeyEvent.KEYCODE_BUTTON_L1,
            KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_MODE, null, KeyEvent.KEYCODE_BUTTON_A,
            KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y)
        for ((index, code) in codes.withIndex()) {
            if (code == null) continue
            assertTrue(key(code))
            assertEquals(SteamPadFrame(buttons = 1 shl index), frames.last())
            assertTrue(key(code, down = false))
            assertEquals(SteamPadFrame(), frames.last())
        }
    }

    @Test fun `composite pads accept dedicated keys but never steal keyboard arrows or remote input`() {
        assertFalse(key(KeyEvent.KEYCODE_DPAD_UP, source = InputDevice.SOURCE_KEYBOARD))
        assertFalse(key(KeyEvent.KEYCODE_BUTTON_Y, source = InputDevice.SOURCE_MOUSE))
        assertFalse(key(KeyEvent.KEYCODE_BUTTON_A, physical = false))
        assertFalse(key(KeyEvent.KEYCODE_DPAD_RIGHT, physical = false, source = InputDevice.SOURCE_DPAD))
        assertFalse(key(KeyEvent.KEYCODE_BACK))
        assertTrue(frames.isEmpty())
        assertTrue(key(KeyEvent.KEYCODE_BUTTON_A, source = InputDevice.SOURCE_KEYBOARD))
        assertTrue(key(KeyEvent.KEYCODE_DPAD_CENTER, source = InputDevice.SOURCE_DPAD))
        key(KeyEvent.KEYCODE_BUTTON_A, down = false)
        assertEquals(listOf(SteamPadFrame(0x1000)), frames)
        key(KeyEvent.KEYCODE_DPAD_CENTER, down = false)
        assertEquals(SteamPadFrame(), frames.last())
    }

    @Test fun `hat and dpad combine without releasing each other or disturbing both sticks`() {
        key(KeyEvent.KEYCODE_DPAD_UP, source = InputDevice.SOURCE_DPAD)
        pad.motion(5, standardRightStick = false) {
            when (it) {
                MotionEvent.AXIS_X -> -2f
                MotionEvent.AXIS_Y -> .25f
                MotionEvent.AXIS_RX -> -.5f
                MotionEvent.AXIS_RY -> 1f
                MotionEvent.AXIS_HAT_X -> 1f
                MotionEvent.AXIS_HAT_Y -> -1f
                else -> 0f
            }
        }
        key(KeyEvent.KEYCODE_DPAD_UP, down = false)
        assertEquals(SteamPadFrame(9, -32767, 8192, -16383, 32767), frames.last())
        pad.motion(5, true) { Float.NaN }
        assertEquals(SteamPadFrame(), frames.last())
    }

    @Test fun `trigger aliases keep partial pressure while digital only pads can still pull fully`() {
        key(KeyEvent.KEYCODE_BUTTON_R2, analog = true)
        assertTrue(frames.isEmpty())
        pad.motion(5, true) {
            when (it) {
                MotionEvent.AXIS_GAS -> .6f
                MotionEvent.AXIS_RTRIGGER -> .25f
                MotionEvent.AXIS_BRAKE -> .5f
                else -> 0f
            }
        }
        key(KeyEvent.KEYCODE_BUTTON_R2, down = false, analog = true)
        assertEquals(listOf(SteamPadFrame(lt = 128, rt = 153)), frames)
        pad.release()
        key(KeyEvent.KEYCODE_BUTTON_L2)
        key(KeyEvent.KEYCODE_BUTTON_R2)
        assertEquals(SteamPadFrame(lt = 255, rt = 255), frames.last())
        key(KeyEvent.KEYCODE_BUTTON_L2, down = false)
        assertEquals(SteamPadFrame(rt = 255), frames.last())
    }

    @Test fun `disconnect releases one owner and reconnect acquires a fresh slot without stale repeats`() {
        key(KeyEvent.KEYCODE_BUTTON_B)
        key(KeyEvent.KEYCODE_BUTTON_A, device = 7)
        pad.motion(7, true) { 1f }
        pad.release(7)
        assertEquals(listOf(SteamPadFrame(0x2000)), frames)
        pad.release(5)
        pad.release()
        key(KeyEvent.KEYCODE_BUTTON_B, repeat = 4)
        assertEquals(listOf(SteamPadFrame(0x2000), SteamPadFrame(reset = true)), frames)
        key(KeyEvent.KEYCODE_BUTTON_Y, device = 8)
        assertEquals(SteamPadFrame(0x8000), frames.last())
        // Releasing a button while still focused emits an active neutral frame;
        // focus loss afterwards still emits a reset frame so Wine drops any pending short tap.
        key(KeyEvent.KEYCODE_BUTTON_Y, down = false, device = 8)
        assertEquals(SteamPadFrame(), frames.last())
        pad.release()
        assertEquals(SteamPadFrame(reset = true), frames.last())
    }

    private fun bytes(hex: String) = hex.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun `guest sees a fresh little endian snapshot before launch and a neutral pad on cancellation`(
        @TempDir runtime: File,
    ) = runBlocking {
        val stream = checkNotNull(SteamPad.forLaunch(id, true))
        val file = File(runtime, "steam-pad")
        val worker = stream.prepare(runtime, this)
        try {
            assertTrue(stream.ready)
            assertEquals("Waiting for Steam pad", SteamPad.label(id, true, stream, ControllerLayout.OFF))
            assertEquals("WASD", SteamPad.label(id, false, stream, ControllerLayout.WASD))
            assertArrayEquals(bytes("4f504431 02000000 00000000 00000000 00000000 00000000 00000000 02000000"),
                file.readBytes())
            stream.input.motion(3, true) {
                when (it) {
                    MotionEvent.AXIS_X -> 1f
                    MotionEvent.AXIS_Y, MotionEvent.AXIS_HAT_X, MotionEvent.AXIS_HAT_Y -> -1f
                    MotionEvent.AXIS_Z -> .5f
                    MotionEvent.AXIS_RZ -> -.25f
                    MotionEvent.AXIS_LTRIGGER -> .25f
                    MotionEvent.AXIS_RTRIGGER -> .75f
                    else -> 0f
                }
            }
            withTimeout(5_000) {
                while (file.readBytes()[4] != 4.toByte()) delay(5)
            }
            assertArrayEquals(bytes("4f504431 04000000 05000000 ff7f0180 004000e0 4000bf00 00000000 04000000"),
                file.readBytes())
        } finally {
            worker.cancelAndJoin()
        }
        assertFalse(stream.ready)
        assertArrayEquals(bytes("4f504431 06000000 00000000 00000000 00000000 00000000 01000000 06000000"),
            file.readBytes())
    }

    @Test fun `the menu reports only empty attachment markers from this runtime`(@TempDir runtime: File) =
        runBlocking {
            val stream = checkNotNull(SteamPad.forLaunch(id, true))
            val worker = stream.prepare(runtime, this)
            fun label(): String {
                stream.refresh(runtime)
                return SteamPad.label(id, true, stream, ControllerLayout.ARROWS)
            }
            try {
                val steam = File(runtime, "steam-pad-ready")
                val wine = File(runtime, "steam-pad-wine")
                steam.writeText("untrusted text")
                wine.mkdir()
                assertEquals("Waiting for Steam pad", label())
                steam.writeText("")
                wine.delete()
                Files.createSymbolicLink(wine.toPath(), steam.toPath())
                assertEquals("Steam pad attached", label())
                wine.delete()
                wine.createNewFile()
                assertEquals("Steam + Wine attached", label())
                steam.delete()
                assertEquals("Wine pad attached", label())
                steam.createNewFile()
                val input = File(runtime, "steam-pad-input")
                Files.createSymbolicLink(input.toPath(), wine.toPath())
                assertEquals("Steam + Wine attached", label())
                input.delete()
                input.createNewFile()
                assertEquals("Steam read input · Wine idle", label())
                File(runtime, "steam-pad-direct").createNewFile()
                assertEquals("Steam read input · Wine direct", label())
                File(runtime, "steam-pad-mapped").createNewFile()
                assertEquals("Wine received Steam output", label())
            } finally {
                stream.close()
                worker.join()
            }
        }

    @Test fun `writer refuses old or redirected runtime files and the menu reports fallback`(@TempDir root: File) =
        runBlocking {
            val old = File(root, "steam-pad").apply { writeText("keep") }
            val redirected = File(root, "link").apply { mkdir() }
            Files.createSymbolicLink(File(redirected, "steam-pad").toPath(), old.toPath())
            val target = File(root, "unused").apply { mkdir() }
            val alias = File(root, "alias")
            Files.createSymbolicLink(alias.toPath(), target.toPath())
            for (dir in listOf(root, redirected, alias)) {
                val stream = checkNotNull(SteamPad.forLaunch(id, true))
                val worker = stream.prepare(dir, this)
                try {
                    assertFalse(stream.ready)
                    assertEquals("WASD · Steam Input unavailable",
                        SteamPad.label(id, true, stream, ControllerLayout.WASD))
                } finally {
                    stream.close()
                    worker.join()
                }
            }
            assertEquals("keep", old.readText())
            assertFalse(File(target, "steam-pad").exists())
        }
}
