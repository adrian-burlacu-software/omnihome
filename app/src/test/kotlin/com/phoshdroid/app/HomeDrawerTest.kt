package com.phoshdroid.app

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class HomeDrawerTest {
    private val pull = DrawerPull(slop = 8f, density = 1f)

    @Test fun `the handle clears the system swipe zone without counting bars or a cutout twice`() {
        assertEquals(22, drawerTopMargin(contentTop = 128, gestureTop = 150))
        assertEquals(0, drawerTopMargin(contentTop = 150, gestureTop = 150))
        assertEquals(0, drawerTopMargin(contentTop = 180, gestureTop = 150))
        assertEquals(36, drawerTopMargin(contentTop = 0, gestureTop = 36))
    }

    @Test fun `a scroll that began below the top is never converted to dismissal`() {
        pull.start(30f, 20f, atTop = false)
        assertNull(pull.move(30f, 100f, held = false))
        assertNull(pull.move(30f, 400f, held = false))
        assertFalse(pull.shouldDismiss(380f, 650, 1500f))
        pull.start(30f, 20f, atTop = true)
        assertEquals(72f, pull.move(30f, 100f, held = false))
    }

    @Test fun `tap jitter and a long press stay with the app`() {
        pull.start(100f, 100f, atTop = true)
        assertNull(pull.move(105f, 108f, held = false))
        assertNull(pull.move(100f, 200f, held = true))
        assertFalse(pull.dragging)
    }

    @Test fun `upward and horizontal gestures keep their original owner on reversal`() {
        for ((x, y) in listOf(0f to -20f, -20f to 10f, 20f to 4f)) {
            pull.start(0f, 0f, atTop = true)
            assertNull(pull.move(x, y, held = false))
            assertNull(pull.move(0f, 240f, held = false))
        }
    }

    @Test fun `a measured pull follows the finger and clamps on reversal`() {
        pull.start(20f, 50f, atTop = true)
        assertEquals(2f, pull.move(21f, 60f, held = false))
        assertEquals(150f, pull.move(30f, 208f, held = true))
        assertTrue(pull.shouldDismiss(150f, 800, 0f))
        assertFalse(pull.shouldDismiss(150f, 800, -1000f))
        assertEquals(0f, pull.move(40f, 25f, held = true))
        assertFalse(pull.shouldDismiss(0f, 800, 0f))
    }

    @Test fun `short pulls spring back unless flung beyond the minimum travel`() {
        pull.start(0f, 0f, atTop = true)
        pull.move(0f, 40f, held = false)
        assertFalse(pull.shouldDismiss(32f, 720, 100f))
        assertFalse(pull.shouldDismiss(12f, 720, 1500f))
        assertTrue(pull.shouldDismiss(32f, 720, 1500f))
        pull.cancel()
        assertFalse(pull.shouldDismiss(32f, 720, 1500f))
        assertNull(pull.move(0f, 260f, held = false))
    }

    @Test fun `distance and fling thresholds adapt to drawer height and screen density`() {
        for (scale in 1..4) {
            val scaled = DrawerPull(8f * scale, scale.toFloat())
            scaled.start(0f, 0f, atTop = true)
            scaled.move(0f, 100f * scale, held = false)
            assertTrue(scaled.shouldDismiss(92f * scale, 400 * scale, 0f))
            assertFalse(scaled.shouldDismiss(92f * scale, 900 * scale, 0f))
            assertTrue(scaled.shouldDismiss(92f * scale, 900 * scale, 1000f * scale))
        }
    }
}
