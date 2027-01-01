package com.phoshdroid.app.launch

import android.view.InputDevice
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DockStateTest {

    private fun display(
        id: Int,
        width: Int = 0,
        height: Int = 0,
        dpi: Int = 0,
        isDefault: Boolean = false,
        isPrivate: Boolean = false,
        isPresentation: Boolean = false,
        canHostTasks: Boolean = true,
    ) = DisplayInfo(
        id = id,
        isDefault = isDefault,
        isPrivate = isPrivate,
        isPresentation = isPresentation,
        width = width,
        height = height,
        densityDpi = dpi,
        canHostTasks = canHostTasks,
    )

    private fun input(
        sources: Int,
        keyboardType: Int = InputDevice.KEYBOARD_TYPE_NONE,
        isVirtual: Boolean = false,
    ) = InputDeviceInfo(
        isVirtual = isVirtual,
        sources = sources,
        keyboardType = keyboardType,
    )

    @Test
    fun `the phone alone is undocked`() {
        val status = DockState.decide(listOf(display(0, 1080, 2400, 420, isDefault = true)))

        assertFalse(status.docked)
        assertEquals(0, status.displayId)
        assertNull(status.display)
        assertNull(status.launchDisplayId)
        assertEquals("dock: undocked", DockState.logLine(status))
    }

    @Test
    fun `a 1080p monitor docks and is the target`() {
        val status =
            DockState.decide(
                listOf(
                    display(0, 1080, 2400, 420, isDefault = true),
                    display(2, 1920, 1080, 213),
                ),
            )

        assertTrue(status.docked)
        assertEquals(2, status.displayId)
        assertEquals(2, status.launchDisplayId)
        assertEquals(
            "dock: docked display=2 1920x1080@213 kbd=0 mouse=0",
            DockState.logLine(status),
        )
    }

    @Test
    fun `a 4K monitor keeps its own size and density`() {
        val status =
            DockState.decide(
                listOf(
                    display(0, 1080, 2400, 420, isDefault = true),
                    display(3, 3840, 2160, 320),
                ),
            )

        assertEquals(3, status.launchDisplayId)
        assertEquals(3840, status.display?.width)
        assertEquals(320, status.display?.densityDpi)
        assertEquals(
            "dock: docked display=3 3840x2160@320 kbd=1 mouse=1",
            DockState.logLine(status.copy(keyboard = true, mouse = true)),
        )
    }

    @Test
    fun `a private monitor still docks but is not ours to launch onto`() {
        val status =
            DockState.decide(
                listOf(
                    display(0, 1080, 2400, 420, isDefault = true),
                    display(4, 2560, 1440, 160, isPrivate = true),
                ),
            )

        assertTrue(status.docked)
        assertEquals(4, status.displayId)
        assertNull(status.launchDisplayId)
        assertEquals(
            "dock: docked display=4 2560x1440@160 private kbd=0 mouse=0",
            DockState.logLine(status),
        )
    }

    @Test
    fun `a public display wins over a private one`() {
        val status =
            DockState.decide(
                listOf(
                    display(0, 1080, 2400, 420, isDefault = true),
                    display(5, 1280, 720, 160, isPrivate = true),
                    display(6, 1920, 1080, 160, isPresentation = true),
                ),
            )

        assertEquals(6, status.launchDisplayId)
    }

    @Test
    fun `two public monitors resolve to the lowest id`() {
        val status =
            DockState.decide(
                listOf(
                    display(0, 1080, 2400, 420, isDefault = true),
                    display(7, 1920, 1080, 160),
                    display(3, 1920, 1200, 160),
                ),
            )

        assertEquals(3, status.displayId)
    }

    @Test
    fun `input presence is reported but never docks by itself`() {
        val status =
            DockState.decide(
                displays = listOf(display(0, 1080, 2400, 420, isDefault = true)),
                inputs = InputPresence(keyboard = true, mouse = true),
            )

        assertFalse(status.docked)
        assertTrue(status.keyboard)
        assertTrue(status.mouse)
    }

    @Test
    fun `desk mode without a display does not flip the phone`() {
        val status =
            DockState.decide(
                displays = listOf(display(0, 1080, 2400, 420, isDefault = true)),
                deskMode = true,
            )

        assertFalse(status.docked)
        assertTrue(status.deskMode)
    }

    @Test
    fun `desk mode with a monitor reports both`() {
        val status =
            DockState.decide(
                displays = listOf(display(0, 1080, 2400, 420, isDefault = true), display(2, 1920, 1080, 160)),
                deskMode = true,
            )

        assertTrue(status.docked)
        assertTrue(status.deskMode)
    }

    @Test
    fun `no displays at all is undocked`() {
        val status = DockState.decide(emptyList())

        assertFalse(status.docked)
        assertNull(status.builtin)
        assertNull(status.builtinDiagonalInches)
        assertEquals(DockState.DEFAULT_DISPLAY, status.displayId)
        assertEquals("dock: undocked", DockState.logLine(status))
    }

    @Test
    fun `keyboard and mouse are read as input presence without docking`() {
        val inputs =
            DockState.readInputs(
                listOf(
                    input(DockState.SOURCE_KEYBOARD, DockState.KEYBOARD_TYPE_ALPHABETIC),
                    input(DockState.SOURCE_MOUSE),
                ),
            )
        val status =
            DockState.decide(
                displays = listOf(display(0, 3200, 1970, 320, isDefault = true)),
                inputs = inputs,
            )

        assertFalse(status.docked)
        assertEquals(DockState.DEFAULT_DISPLAY, status.displayId)
        assertNull(status.launchDisplayId)
        assertTrue(status.keyboard)
        assertTrue(status.mouse)
    }

    @Test
    fun `keyboard and touchpad are read as input presence without docking`() {
        val inputs =
            DockState.readInputs(
                listOf(
                    input(DockState.SOURCE_KEYBOARD, DockState.KEYBOARD_TYPE_ALPHABETIC),
                    input(DockState.SOURCE_TOUCHPAD),
                ),
            )
        val status =
            DockState.decide(
                displays = listOf(display(0, 3200, 1970, 320, isDefault = true)),
                inputs = inputs,
            )

        assertFalse(status.docked)
        assertEquals(DockState.DEFAULT_DISPLAY, status.displayId)
        assertNull(status.launchDisplayId)
        assertTrue(status.keyboard)
        assertTrue(status.mouse)
    }

    @Test
    fun `a combined keyboard and touchpad device is one input`() {
        val inputs =
            DockState.readInputs(
                listOf(
                    input(
                        sources = DockState.SOURCE_KEYBOARD or DockState.SOURCE_TOUCHPAD,
                        keyboardType = DockState.KEYBOARD_TYPE_ALPHABETIC,
                    ),
                ),
            )
        val status =
            DockState.decide(
                displays = listOf(display(0, 3200, 1970, 320, isDefault = true)),
                inputs = inputs,
            )

        assertTrue(status.keyboard)
        assertTrue(status.mouse)
        assertFalse(status.docked)
    }

    @Test
    fun `keyboard only is read but does not dock`() {
        val inputs =
            DockState.readInputs(
                listOf(input(DockState.SOURCE_KEYBOARD, DockState.KEYBOARD_TYPE_ALPHABETIC)),
            )
        val status =
            DockState.decide(
                displays = listOf(display(0, 3200, 1970, 320, isDefault = true)),
                inputs = inputs,
            )

        assertFalse(status.docked)
        assertTrue(status.keyboard)
        assertFalse(status.mouse)
    }

    @Test
    fun `mouse only is read but does not dock`() {
        val inputs = DockState.readInputs(listOf(input(DockState.SOURCE_MOUSE)))
        val status =
            DockState.decide(
                displays = listOf(display(0, 3200, 1970, 320, isDefault = true)),
                inputs = inputs,
            )

        assertFalse(status.docked)
        assertFalse(status.keyboard)
        assertTrue(status.mouse)
    }

    @Test
    fun `touchpad only is read but does not dock`() {
        val inputs = DockState.readInputs(listOf(input(DockState.SOURCE_TOUCHPAD)))
        val status =
            DockState.decide(
                displays = listOf(display(0, 3200, 1970, 320, isDefault = true)),
                inputs = inputs,
            )

        assertFalse(status.docked)
        assertFalse(status.keyboard)
        assertTrue(status.mouse)
    }

    @Test
    fun `external display alone docks without inputs`() {
        val status =
            DockState.decide(
                displays =
                    listOf(
                        display(0, 1080, 2400, 420, isDefault = true),
                        display(2, 1920, 1080, 213),
                    ),
                inputs = InputPresence(),
            )

        assertTrue(status.docked)
        assertFalse(status.keyboard)
        assertEquals(2, status.displayId)
        assertEquals(2, status.launchDisplayId)
    }

    @Test
    fun `a virtual keyboard is never a keyboard`() {
        val inputs =
            DockState.readInputs(
                listOf(
                    input(
                        sources = DockState.SOURCE_KEYBOARD,
                        keyboardType = DockState.KEYBOARD_TYPE_ALPHABETIC,
                        isVirtual = true,
                    ),
                    input(DockState.SOURCE_MOUSE),
                ),
            )
        val status =
            DockState.decide(
                displays = listOf(display(0, 3200, 1970, 320, isDefault = true)),
                inputs = inputs,
            )

        assertFalse(status.keyboard)
        assertTrue(status.mouse)
        assertFalse(status.docked)
    }

    @Test
    fun `a virtual pointer is never a mouse`() {
        val inputs =
            DockState.readInputs(
                listOf(
                    input(DockState.SOURCE_KEYBOARD, DockState.KEYBOARD_TYPE_ALPHABETIC),
                    input(DockState.SOURCE_MOUSE, isVirtual = true),
                    input(DockState.SOURCE_TOUCHPAD, isVirtual = true),
                ),
            )
        val status =
            DockState.decide(
                displays = listOf(display(0, 3200, 1970, 320, isDefault = true)),
                inputs = inputs,
            )

        assertTrue(status.keyboard)
        assertFalse(status.mouse)
        assertFalse(status.docked)
    }

    @Test
    fun `an internal non-alphabetic key device is not a keyboard`() {
        // gpio-keys / pmic_pwrkey: SOURCE_KEYBOARD, KEYBOARD_TYPE_NON_ALPHABETIC (1)
        val inputs =
            DockState.readInputs(
                listOf(
                    input(DockState.SOURCE_KEYBOARD, InputDevice.KEYBOARD_TYPE_NON_ALPHABETIC),
                    input(DockState.SOURCE_MOUSE or DockState.SOURCE_TOUCHPAD),
                ),
            )
        val status =
            DockState.decide(
                displays = listOf(display(0, 3200, 1970, 320, isDefault = true)),
                inputs = inputs,
            )

        assertFalse(status.keyboard)
        assertTrue(status.mouse)
        assertFalse(status.docked)
    }

    @Test
    fun `an internal alphabetic keyboard and touchpad are read`() {
        // Tablet keyboard case: Xiaomi Keyboard (src=0x101, kbdType=2) +
        // Xiaomi Touch (src=0x10200a = MOUSE | TOUCHPAD), both non-virtual built-in.
        val inputs =
            DockState.readInputs(
                listOf(
                    input(
                        sources = DockState.SOURCE_KEYBOARD,
                        keyboardType = DockState.KEYBOARD_TYPE_ALPHABETIC,
                        isVirtual = false,
                    ),
                    input(
                        sources = DockState.SOURCE_MOUSE or DockState.SOURCE_TOUCHPAD,
                        isVirtual = false,
                    ),
                ),
            )
        val status =
            DockState.decide(
                displays = listOf(display(0, 3200, 1970, 320, isDefault = true)),
                inputs = inputs,
            )

        assertTrue(status.keyboard)
        assertTrue(status.mouse)
        assertFalse(status.docked)
        assertEquals(DockState.DEFAULT_DISPLAY, status.displayId)
        assertNull(status.launchDisplayId)
    }

    @Test
    fun `touchscreen and stylus do not count as a pointer`() {
        val inputs =
            DockState.readInputs(
                listOf(
                    input(DockState.SOURCE_KEYBOARD, DockState.KEYBOARD_TYPE_ALPHABETIC),
                    input(InputDevice.SOURCE_TOUCHSCREEN),
                    input(InputDevice.SOURCE_STYLUS or InputDevice.SOURCE_TOUCHSCREEN),
                ),
            )
        val status =
            DockState.decide(
                displays = listOf(display(0, 3200, 1970, 320, isDefault = true)),
                inputs = inputs,
            )

        assertTrue(status.keyboard)
        assertFalse(status.mouse)
        assertFalse(status.docked)
    }

    @Test
    fun `charging stand desk mode alone does not dock and is not desktop`() {
        val status =
            DockState.decide(
                displays = listOf(display(0, 1080, 2400, 420, isDefault = true)),
                inputs = InputPresence(),
                deskMode = true,
            )

        assertFalse(status.docked)
        assertTrue(status.deskMode)
        assertEquals(
            UiMode.MOBILE,
            UiModePolicy.mode(status.keyboard, status.builtinDiagonalInches, 6.5),
        )
    }

    @Test
    fun `mirrored input constants match Android InputDevice`() {
        assertEquals(InputDevice.SOURCE_KEYBOARD, DockState.SOURCE_KEYBOARD)
        assertEquals(InputDevice.SOURCE_MOUSE, DockState.SOURCE_MOUSE)
        assertEquals(InputDevice.SOURCE_TOUCHPAD, DockState.SOURCE_TOUCHPAD)
        assertEquals(InputDevice.KEYBOARD_TYPE_ALPHABETIC, DockState.KEYBOARD_TYPE_ALPHABETIC)
    }

    @Test
    fun `a mirroring display that cannot host tasks has no launchDisplayId and yields to a real monitor`() {
        val tablet = display(0, 3200, 1971, 320, isDefault = true)
        val mirror = display(2, 1920, 1080, 160, isPresentation = true, canHostTasks = false)
        val onlyMirror = DockState.decide(listOf(tablet, mirror))

        assertTrue(onlyMirror.docked)
        assertEquals(2, onlyMirror.displayId)
        assertNull(onlyMirror.launchDisplayId)
        assertEquals(
            "dock: docked display=2 1920x1080@160 mirror kbd=0 mouse=0",
            DockState.logLine(onlyMirror),
        )
        assertTrue(DockSummary.displayLine(onlyMirror).contains("Mirroring #2"))

        val realMonitor = display(4, 1920, 1080, 160, isPresentation = true, canHostTasks = true)
        val withBoth = DockState.decide(listOf(tablet, mirror, realMonitor))
        assertEquals(4, withBoth.launchDisplayId)
        assertEquals("Display: External #4 (1920×1080)", DockSummary.displayLine(withBoth))
    }

    @Test
    fun `dock summary describes DeX, inputs, private displays and built-in fallback`() {
        val fold = display(0, 2256, 2504, 420, isDefault = true)
        val monitor = display(2, 1920, 1080, 160, isPresentation = true)
        val dexDocked = DockState.decide(
            listOf(fold, monitor),
            InputPresence(keyboard = true, mouse = true),
            deskMode = true,
        )
        assertEquals("Display: External #2 (1920×1080) · DeX", DockSummary.displayLine(dexDocked))
        assertEquals("Input: Physical keyboard & pointer", DockSummary.inputLine(dexDocked))

        val privateDisplay = DockState.decide(
            listOf(fold, monitor.copy(id = 3, isPrivate = true)),
            InputPresence(keyboard = true, mouse = false),
        )
        assertEquals(
            "Display: Private external #3 — stays on built-in (2256×2504)",
            DockSummary.displayLine(privateDisplay),
        )
        assertEquals("Input: Physical keyboard", DockSummary.inputLine(privateDisplay))

        val builtIn = DockState.decide(listOf(fold), InputPresence())
        assertEquals("Display: Built-in screen (2256×2504)", DockSummary.displayLine(builtIn))
        assertEquals("Input: Touch only", DockSummary.inputLine(builtIn))
    }
}
