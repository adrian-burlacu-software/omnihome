package com.phoshdroid.app

import dev.omalauncher.wayland.BTN_LEFT
import dev.omalauncher.wayland.BTN_RIGHT
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GameWindowInputTest {
    private val events = mutableListOf<String>()
    private val pointer = GamePointer(
        move = { x, y -> events += "at $x,$y" },
        button = { code, down -> events += "$code $down" },
    )

    @Test fun `the first pad click aims at the centre of a single scale 720p screen`() {
        assertEquals(1280, gameOutput.widthPx)
        assertEquals(720, gameOutput.heightPx)
        assertEquals(1, gameOutput.scale)
        pointer.pad(BTN_RIGHT, true)
        pointer.pad(BTN_RIGHT, false)
        assertEquals(listOf("at 640.0,360.0", "$BTN_RIGHT true", "$BTN_RIGHT false"), events)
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
