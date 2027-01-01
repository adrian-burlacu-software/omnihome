package dev.omalauncher.wayland

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GameViewportTest {
    @Test fun `tablet centres 720p and rejects input in black bars`() {
        val v = GameViewport.fit(1280, 720, 3200, 2136)
        assertEquals(GameViewport(0, 168, 3200, 1800, 2.5f), v)
        assertFalse(v.contains(127f, 167.99f))
        assertTrue(v.contains(0f, 168f))
        assertTrue(v.contains(3199.99f, 1967f))
        assertFalse(v.contains(3200f, 172f))
        assertFalse(v.contains(450f, 1968f))
        assertEquals(640f, (1600f - v.x) / v.scale)
        assertEquals(360f, (1068f - v.y) / v.scale)
    }

    @Test fun `phone split screen can shrink or pillarbox a game without stretching`() {
        assertEquals(GameViewport(0, 851, 640, 360, 0.5f), GameViewport.fit(1280, 720, 640, 2063))
        val v = GameViewport.fit(1280, 720, 2401, 1080)
        assertEquals(GameViewport(240, 0, 1920, 1080, 1.5f), v)
        assertFalse(v.contains(239.9f, 1079f))
        assertFalse(v.contains(2160f, 1079f))
        assertTrue(v.contains(240f, 0f))
    }

    @Test fun `waiting for a buffer does not stretch regular app windows`() {
        assertEquals(GameViewport(0, 0, 3200, 2136, 1f), GameViewport.fit(0, 0, 3200, 2136))
        assertEquals(1f, fitScale(1280, 720, 3200, 2136))
    }
}
