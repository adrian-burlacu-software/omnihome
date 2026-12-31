package com.phoshdroid.app

import android.view.KeyEvent
import android.view.MotionEvent
import dev.omalauncher.wayland.BTN_LEFT
import dev.omalauncher.wayland.BTN_RIGHT
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GameWindowInputTest {
    private val events = mutableListOf<String>()
    private val pointer = GamePointer(
        move = { x, y -> events += "at $x,$y" },
        button = { code, down -> events += "$code $down" },
    )

    @Test fun `a Steam prompt accepts text and drops its editor as soon as the game takes over`() {
        val prompt = GameInputMode.HIDDEN.display(visible = true, playing = false)
        assertTrue(prompt.editor)
        assertFalse(prompt.rawKeys)
        assertEquals(prompt, prompt.keyboard(visible = false))
        val playing = prompt.display(visible = true, playing = true)
        assertEquals(GameInputMode.PLAY, playing)
        assertFalse(playing.editor)
        assertTrue(playing.rawKeys)
        assertEquals(playing, playing.keyboard(visible = true))
        assertEquals(prompt, playing.display(visible = true, playing = false))
    }

    @Test fun `manual keyboard survives opening animation and restores raw keys on dismissal`() {
        val request = GameInputMode.REQUESTED.keyboard(visible = false)
        assertTrue(request.editor)
        assertTrue(request.rawKeys)
        val typing = request.keyboard(visible = true)
        assertEquals(GameInputMode.TYPING, typing)
        assertFalse(typing.rawKeys)
        assertEquals(typing, typing.display(visible = true, playing = true))
        assertEquals(GameInputMode.PLAY, typing.keyboard(visible = false))
        for (mode in GameInputMode.entries) {
            val hidden = mode.display(visible = false, playing = false)
            assertFalse(hidden.editor)
            assertEquals(GameInputMode.PLAY, hidden.display(visible = true, playing = true))
        }
    }

    @Test fun `holding plain W produces one press and one release despite Android repeats`() {
        val keys = ControllerKeys { code, down -> events += "$code $down" }
        val w = KeyEvent.KEYCODE_W
        repeat(20) { keys.gameKey(3, w, down = true, repeatCount = it) }
        keys.gameKey(3, w, down = false, repeatCount = 20)
        keys.gameKey(3, w, down = false, repeatCount = 0)
        assertEquals(listOf("$w true", "$w false"), events)
    }

    @Test fun `disconnect and focus loss release held keyboard keys and ignore stale repeats`() {
        val keys = ControllerKeys { code, down -> events += "$code $down" }
        val w = KeyEvent.KEYCODE_W
        val d = KeyEvent.KEYCODE_D
        keys.gameKey(2, w, down = true, repeatCount = 0)
        keys.gameKey(5, d, down = true, repeatCount = 0)
        keys.release(2)
        keys.gameKey(2, w, down = true, repeatCount = 4)
        keys.release()
        keys.gameKey(5, d, down = true, repeatCount = 3)
        keys.gameKey(5, d, down = false, repeatCount = 0)
        assertEquals(listOf("$w true", "$d true", "$w false", "$d false"), events)
    }

    @Test fun `a controller and keyboard can hold W independently`() {
        val keys = ControllerKeys { code, down -> events += "$code $down" }
        val w = KeyEvent.KEYCODE_W
        keys.gameKey(1, w, down = true, repeatCount = 0)
        ControllerLayout.WASD.axes(keys, 2) { if (it == MotionEvent.AXIS_Y) -1f else 0f }
        keys.gameKey(1, w, down = false, repeatCount = 0)
        assertEquals(listOf("$w true"), events)
        keys.release(2)
        assertEquals(listOf("$w true", "$w false"), events)
    }

    @Test fun `the first pad click aims at the centre of a single scale 720p screen`() {
        assertEquals(1280, gameOutput.widthPx)
        assertEquals(720, gameOutput.heightPx)
        assertEquals(1, gameOutput.scale)
        pointer.pad(BTN_RIGHT, true)
        pointer.pad(BTN_RIGHT, false)
        assertEquals(listOf("at 640.0,360.0", "$BTN_RIGHT true", "$BTN_RIGHT false"), events)
    }

    @Test fun `performance mode centres and clamps game input without resetting between windows`() {
        val output = DirectGame.Graphics("40", resolution = DirectGame.Resolution.PERFORMANCE).outputInfo()
        pointer.setOutput(output)
        pointer.pad(BTN_RIGHT, true)
        pointer.pad(BTN_RIGHT, false)
        pointer.position(2000f, 2000f)
        pointer.setOutput(output)
        pointer.aim(-1f, -1f)
        pointer.setOutput(gameOutput)
        pointer.aim(0f, 0f)
        assertEquals(listOf("at 480.0,270.0", "$BTN_RIGHT true", "$BTN_RIGHT false",
            "at 959.0,539.0", "at 958.0,538.0", "at 640.0,360.0"), events)
    }

    @Test fun `stick movement starts at the last touch and stays within the guest output`() {
        pointer.touchStart(300f, 250f)
        pointer.touchEnd()
        pointer.aim(2f, -5f)
        pointer.aim(2000f, -2000f)
        pointer.aim(Float.NaN, 5f)
        pointer.aim(-2000f, 2000f)
        assertEquals(listOf("at 300.0,250.0", "$BTN_LEFT true", "$BTN_LEFT false", "at 302.0,245.0",
            "at 1279.0,0.0", "at 0.0,719.0"), events)
    }

    @Test fun `a second finger or focus loss during a pending tap cancels without a click`() {
        pointer.touchStart(50f, 20f)
        pointer.release()
        pointer.touchPress()
        pointer.touchEnd()
        assertEquals(listOf("at 50.0,20.0"), events)
    }

    @Test fun `drag starts at the original touch point and releases only once even on cancellation`() {
        pointer.touchStart(10f, 100f)
        pointer.touchMove(12f, 97f)
        pointer.touchPress()
        pointer.touchMove(26f, 94f)
        pointer.release()
        pointer.release()
        pointer.touchEnd()
        assertEquals(listOf("at 10.0,100.0", "$BTN_LEFT true", "at 12.0,97.0",
            "at 26.0,94.0", "$BTN_LEFT false"), events)
    }

    @Test fun `mouse disconnect releases only its own buttons`() {
        pointer.mouse(7, BTN_LEFT, true)
        pointer.mouse(8, BTN_RIGHT, true)
        pointer.release(7)
        assertEquals(listOf("$BTN_LEFT true", "$BTN_RIGHT true", "$BTN_LEFT false"), events)
        pointer.release()
        assertEquals("$BTN_RIGHT false", events.last())
    }

    @Test fun `touch and pad release cannot drop a held mouse button`() {
        pointer.mouse(7, BTN_LEFT, true)
        pointer.touchStart(30f, 70f)
        pointer.touchPress()
        pointer.pad(BTN_LEFT, true)
        pointer.touchEnd()
        pointer.pad(BTN_LEFT, false)
        assertTrue(events.none { it.endsWith("false") })
        pointer.mouse(7, BTN_LEFT, false)
        pointer.release()
        assertEquals(listOf("$BTN_LEFT true", "$BTN_LEFT false"), events.filterNot { it.startsWith("at") })
    }
}
