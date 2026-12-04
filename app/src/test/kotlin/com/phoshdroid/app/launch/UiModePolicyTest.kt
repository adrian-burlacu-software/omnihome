package com.phoshdroid.app.launch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UiModePolicyTest {

    private fun display(
        id: Int,
        width: Int = 0,
        height: Int = 0,
        densityDpi: Int = 0,
        xdpi: Float = 0f,
        ydpi: Float = 0f,
        isDefault: Boolean = false,
    ) = DisplayInfo(
        id = id,
        isDefault = isDefault,
        isPrivate = false,
        isPresentation = false,
        width = width,
        height = height,
        densityDpi = densityDpi,
        xdpi = xdpi,
        ydpi = ydpi,
    )

    @Test
    fun `the fold cover with a keyboard stays mobile`() {
        assertFalse(UiModePolicy.desktop(keyboard = true, diagonalInches = 6.3, thresholdInches = 6.5))
        assertEquals(
            UiMode.MOBILE,
            UiModePolicy.mode(keyboard = true, diagonalInches = 6.3, thresholdInches = 6.5),
        )
    }

    @Test
    fun `the fold inner panel with a keyboard is desktop`() {
        assertTrue(UiModePolicy.desktop(keyboard = true, diagonalInches = 7.8, thresholdInches = 6.5))
        assertEquals(
            UiMode.DESKTOP,
            UiModePolicy.mode(keyboard = true, diagonalInches = 7.8, thresholdInches = 6.5),
        )
    }

    @Test
    fun `the fold inner panel without a keyboard stays mobile`() {
        assertFalse(UiModePolicy.desktop(keyboard = false, diagonalInches = 7.8, thresholdInches = 6.5))
    }

    @Test
    fun `an external monitor without a keyboard stays mobile`() {
        // The behaviour change the owner asked for: docking used to mean desktop.
        val status =
            DockState.decide(
                listOf(
                    display(0, 1968, 2184, 374, xdpi = 374f, ydpi = 374f, isDefault = true),
                    display(2, 1920, 1080, 213),
                ),
            )

        assertTrue(status.docked)
        assertFalse(UiModePolicy.desktop(status.keyboard, status.builtinDiagonalInches, 6.5))
        assertEquals(UiMode.MOBILE, UiModePolicy.mode(status.keyboard, status.builtinDiagonalInches, 6.5))
    }

    @Test
    fun `an unknown diagonal keeps mobile`() {
        assertFalse(UiModePolicy.desktop(keyboard = true, diagonalInches = null, thresholdInches = 6.5))
        assertEquals(
            UiMode.MOBILE,
            UiModePolicy.mode(keyboard = true, diagonalInches = null, thresholdInches = 6.5),
        )
    }

    @Test
    fun `a diagonal exactly at the threshold is desktop`() {
        assertTrue(UiModePolicy.desktop(keyboard = true, diagonalInches = 6.5, thresholdInches = 6.5))
    }

    @Test
    fun `a higher threshold turns the same panel back to mobile`() {
        assertTrue(UiModePolicy.desktop(keyboard = true, diagonalInches = 7.8, thresholdInches = 7.5))
        assertFalse(UiModePolicy.desktop(keyboard = true, diagonalInches = 7.8, thresholdInches = 8.0))
    }

    @Test
    fun `a pin of mobile wins over a keyboard on the inner panel`() {
        assertNull(
            UiModePolicy.target(
                pin = "mobile",
                current = "desktop",
                keyboard = true,
                diagonalInches = 7.8,
                thresholdInches = 6.5,
            ),
        )
    }

    @Test
    fun `a pin of desktop wins over no keyboard on the cover`() {
        assertNull(
            UiModePolicy.target(
                pin = "desktop",
                current = "mobile",
                keyboard = false,
                diagonalInches = 6.3,
                thresholdInches = 6.5,
            ),
        )
    }

    @Test
    fun `a file already holding the target is not rewritten`() {
        assertNull(
            UiModePolicy.target(
                pin = null,
                current = "desktop\n",
                keyboard = true,
                diagonalInches = 7.8,
                thresholdInches = 6.5,
            ),
        )
        assertNull(
            UiModePolicy.target(
                pin = null,
                current = "mobile",
                keyboard = false,
                diagonalInches = 7.8,
                thresholdInches = 6.5,
            ),
        )
    }

    @Test
    fun `an auto pin and an unknown file writes the rule's answer`() {
        assertEquals(
            UiMode.DESKTOP,
            UiModePolicy.target(
                pin = "auto",
                current = "fancy",
                keyboard = true,
                diagonalInches = 7.8,
                thresholdInches = 6.5,
            ),
        )
    }

    @Test
    fun `the threshold defaults when unset or nonsense`() {
        assertEquals(6.5, UiModePolicy.normaliseThreshold(null as String?))
        assertEquals(6.5, UiModePolicy.normaliseThreshold(""))
        assertEquals(6.5, UiModePolicy.normaliseThreshold("not a number"))
        assertEquals(6.5, UiModePolicy.normaliseThreshold("0"))
        assertEquals(6.5, UiModePolicy.normaliseThreshold("99"))
        assertEquals(7.0, UiModePolicy.normaliseThreshold("7.0"))
        assertEquals(6.0, UiModePolicy.normaliseThreshold(" 6.0 "))
        assertEquals(6.5, UiModePolicy.normaliseThreshold(Double.NaN))
        assertEquals(6.5, UiModePolicy.normaliseThreshold(Double.POSITIVE_INFINITY))
    }

    @Test
    fun `inches are logged with one decimal or a question mark`() {
        assertEquals("7.8", UiModePolicy.formatInches(7.75))
        assertEquals("6.3", UiModePolicy.formatInches(6.3))
        assertEquals("?", UiModePolicy.formatInches(null))
        assertEquals("?", UiModePolicy.formatInches(Double.NaN))
    }

    @Test
    fun `a panel is measured from its own xdpi and ydpi`() {
        // A 3-4-5 triangle in pixels at 100 dpi: 6" by 8" by 10".
        val measured = DockState.diagonalInches(display(0, 600, 800, 200, xdpi = 100f, ydpi = 100f))

        assertEquals(10.0, measured!!, 0.0001)
    }

    @Test
    fun `zero or nonsense physical dpi falls back to densityDpi`() {
        val zero = DockState.diagonalInches(display(0, 600, 800, 100, xdpi = 0f, ydpi = 0f))
        val nonsense = DockState.diagonalInches(display(0, 600, 800, 100, xdpi = 1f, ydpi = 99999f))

        assertEquals(10.0, zero!!, 0.0001)
        assertEquals(10.0, nonsense!!, 0.0001)
    }

    @Test
    fun `an unusable density leaves the size unknown`() {
        assertNull(DockState.diagonalInches(display(0, 600, 800, 0, xdpi = 0f, ydpi = 0f)))
        assertNull(DockState.diagonalInches(display(0, 600, 800, -1, xdpi = Float.NaN, ydpi = 1f)))
    }

    @Test
    fun `no display or a zero dimension leaves the size unknown`() {
        assertNull(DockState.diagonalInches(null))
        assertNull(DockState.diagonalInches(display(0, 0, 800, 100, xdpi = 100f, ydpi = 100f)))
        assertNull(DockState.diagonalInches(display(0, 600, 0, 100, xdpi = 100f, ydpi = 100f)))
    }

    @Test
    fun `the fold cover and inner panels measure on opposite sides of the default`() {
        val cover = DockState.diagonalInches(display(0, 968, 2376, 420, xdpi = 420f, ydpi = 420f))
        val inner = DockState.diagonalInches(display(0, 1968, 2184, 374, xdpi = 374f, ydpi = 374f))

        assertEquals(6.109, cover!!, 0.001)
        assertEquals(7.861, inner!!, 0.001)
        assertFalse(UiModePolicy.desktop(keyboard = true, diagonalInches = cover, thresholdInches = 6.5))
        assertTrue(UiModePolicy.desktop(keyboard = true, diagonalInches = inner, thresholdInches = 6.5))
    }
}
