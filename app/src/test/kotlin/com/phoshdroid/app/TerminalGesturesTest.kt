package com.phoshdroid.app

import android.view.KeyEvent
import com.termux.terminal.KeyHandler
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TerminalGesturesTest {
    private fun machine() = TerminalTouchStateMachine(
        touchSlopPx = 10f,
        doubleTapSlopPx = 40f,
        arrowStepPx = 30f,
        pinchSlopPx = 25f,
        doubleTapTimeoutMs = 300L,
        twoFingerTapTimeoutMs = 280L,
    )

    @Test fun `horizontal swipe scrubs left and right arrows and reverses cleanly mid-drag`() {
        val m = machine()
        assertFalse(m.onDown(100f, 200f, 0L, selectingText = false, doubleTapEnabled = true).claimed)

        val step1 = m.onMoveSingle(135f, 204f, TerminalSwipeMode.ARROWS, invertVertical = false, topRow = 0, selectingText = false)
        assertTrue(step1.claimed)
        assertTrue(step1.cancelTerminal)
        assertEquals(listOf(TerminalGestureEvent.Arrow(TerminalArrow.RIGHT)), step1.events)

        val step2 = m.onMoveSingle(195f, 206f, TerminalSwipeMode.ARROWS, invertVertical = false, topRow = 0, selectingText = false)
        assertTrue(step2.claimed)
        assertFalse(step2.cancelTerminal)
        assertEquals(
            listOf(TerminalGestureEvent.Arrow(TerminalArrow.RIGHT), TerminalGestureEvent.Arrow(TerminalArrow.RIGHT)),
            step2.events,
        )

        val reverse = m.onMoveSingle(155f, 206f, TerminalSwipeMode.ARROWS, invertVertical = false, topRow = 0, selectingText = false)
        assertEquals(listOf(TerminalGestureEvent.Arrow(TerminalArrow.LEFT)), reverse.events)

        val up = m.onUp(155f, 206f, 120L, invertVertical = false, selectingText = false)
        assertTrue(up.claimed)
        assertEquals(listOf(TerminalGestureEvent.GestureEnded), up.events)
    }

    @Test fun `short horizontal flick past touch slop still emits one arrow on lift`() {
        val m = machine()
        m.onDown(100f, 200f, 0L, selectingText = false, doubleTapEnabled = true)
        val move = m.onMoveSingle(84f, 201f, TerminalSwipeMode.SCROLL, invertVertical = false, topRow = 0, selectingText = false)
        assertTrue(move.claimed)
        assertTrue(move.cancelTerminal)
        assertTrue(move.events.isEmpty())

        val up = m.onUp(84f, 201f, 60L, invertVertical = false, selectingText = false)
        assertTrue(up.claimed)
        assertEquals(
            listOf(TerminalGestureEvent.Arrow(TerminalArrow.LEFT), TerminalGestureEvent.GestureEnded),
            up.events,
        )
    }

    @Test fun `vertical swipe emits up and down arrows in ARROWS mode and respects inversion`() {
        val m = machine()
        m.onDown(100f, 300f, 0L, selectingText = false, doubleTapEnabled = true)
        val upSwipe = m.onMoveSingle(102f, 235f, TerminalSwipeMode.ARROWS, invertVertical = false, topRow = 0, selectingText = false)
        assertTrue(upSwipe.claimed)
        assertEquals(
            listOf(TerminalGestureEvent.Arrow(TerminalArrow.UP), TerminalGestureEvent.Arrow(TerminalArrow.UP)),
            upSwipe.events,
        )
        m.onUp(102f, 235f, 100L, invertVertical = false, selectingText = false)

        m.onDown(100f, 300f, 500L, selectingText = false, doubleTapEnabled = true)
        val inverted = m.onMoveSingle(100f, 265f, TerminalSwipeMode.ARROWS, invertVertical = true, topRow = 0, selectingText = false)
        assertEquals(listOf(TerminalGestureEvent.Arrow(TerminalArrow.DOWN)), inverted.events)
        m.onUp(100f, 265f, 560L, invertVertical = true, selectingText = false)
    }

    @Test fun `vertical swipe delegates to scrollback in SCROLL mode or when already scrolled up`() {
        val m = machine()
        m.onDown(100f, 200f, 0L, selectingText = false, doubleTapEnabled = true)
        val scrollMode = m.onMoveSingle(102f, 260f, TerminalSwipeMode.SCROLL, invertVertical = false, topRow = 0, selectingText = false)
        assertFalse(scrollMode.claimed)
        assertTrue(scrollMode.events.isEmpty())
        assertFalse(m.onUp(102f, 260f, 80L, invertVertical = false, selectingText = false).claimed)

        // When scrolled up into transcript history (topRow < 0), even ARROWS mode delegates to scrollback.
        m.onDown(100f, 200f, 500L, selectingText = false, doubleTapEnabled = true)
        val historyDrag = m.onMoveSingle(150f, 210f, TerminalSwipeMode.ARROWS, invertVertical = false, topRow = -15, selectingText = false)
        assertFalse(historyDrag.claimed)
        assertTrue(historyDrag.events.isEmpty())
    }

    @Test fun `double tap emits DoubleTap and resets cleanly for repeated double taps`() {
        val m = machine()
        // First tap
        assertFalse(m.onDown(120f, 180f, 100L, selectingText = false, doubleTapEnabled = true).claimed)
        assertFalse(m.onUp(121f, 180f, 150L, invertVertical = false, selectingText = false).claimed)

        // Second tap within timeout and slop
        assertFalse(m.onDown(125f, 184f, 260L, selectingText = false, doubleTapEnabled = true).claimed)
        val secondUp = m.onUp(126f, 184f, 310L, invertVertical = false, selectingText = false)
        assertTrue(secondUp.claimed)
        assertTrue(secondUp.cancelTerminal)
        assertEquals(listOf(TerminalGestureEvent.DoubleTap), secondUp.events)

        // A third tap immediately after starts a fresh pair (no accidental triple-tap fire)
        assertFalse(m.onDown(126f, 184f, 400L, selectingText = false, doubleTapEnabled = true).claimed)
        assertFalse(m.onUp(126f, 184f, 440L, invertVertical = false, selectingText = false).claimed)

        // Fourth tap completes the second double-tap (bash double-Tab completion)
        assertFalse(m.onDown(126f, 184f, 520L, selectingText = false, doubleTapEnabled = true).claimed)
        val fourthUp = m.onUp(126f, 184f, 560L, invertVertical = false, selectingText = false)
        assertEquals(listOf(TerminalGestureEvent.DoubleTap), fourthUp.events)
    }

    @Test fun `double tap ignores taps that are too slow, too far apart, or disabled`() {
        val m = machine()
        m.onDown(100f, 100f, 0L, selectingText = false, doubleTapEnabled = true)
        m.onUp(100f, 100f, 40L, invertVertical = false, selectingText = false)

        // Too slow (> 300ms)
        m.onDown(100f, 100f, 400L, selectingText = false, doubleTapEnabled = true)
        assertFalse(m.onUp(100f, 100f, 450L, invertVertical = false, selectingText = false).claimed)

        // Too far apart (> 40px)
        m.onDown(200f, 200f, 520L, selectingText = false, doubleTapEnabled = true)
        assertFalse(m.onUp(200f, 200f, 560L, invertVertical = false, selectingText = false).claimed)

        // Disabled
        m.onDown(200f, 200f, 620L, selectingText = false, doubleTapEnabled = false)
        assertFalse(m.onUp(200f, 200f, 660L, invertVertical = false, selectingText = false).claimed)
    }

    @Test fun `two-finger vertical drag scrolls history in ARROWS mode and sends arrows in SCROLL mode`() {
        val m = machine()
        m.onDown(100f, 300f, 0L, selectingText = false, doubleTapEnabled = true)
        val secondDown = m.onPointerDown(100f, 300f, 200f, 300f, 20L, selectingText = false)
        assertTrue(secondDown.claimed)
        assertTrue(secondDown.cancelTerminal)

        // Drag both fingers down by 60px (lineHeight = 20px) -> scroll up 3 rows (-3)
        val drag = m.onMoveTwo(100f, 360f, 200f, 360f, TerminalSwipeMode.ARROWS, invertVertical = false, lineHeightPx = 20f)
        assertEquals(listOf(TerminalGestureEvent.ScrollRows(-3)), drag.events)

        // Lifting fingers ignores remaining single finger until final up
        val pointerUp = m.onPointerUp(100L, TerminalSwipeMode.ARROWS, invertVertical = false, twoFingerTapEnabled = true)
        assertTrue(pointerUp.claimed)
        assertTrue(pointerUp.events.isEmpty())
        val strayMove = m.onMoveSingle(150f, 360f, TerminalSwipeMode.ARROWS, invertVertical = false, topRow = 0, selectingText = false)
        assertTrue(strayMove.claimed)
        assertTrue(strayMove.events.isEmpty())
        assertTrue(m.onUp(150f, 360f, 140L, invertVertical = false, selectingText = false).claimed)

        // In SCROLL mode, two-finger vertical drag emits Up/Down arrows instead
        m.onDown(100f, 300f, 500L, selectingText = false, doubleTapEnabled = true)
        m.onPointerDown(100f, 300f, 200f, 300f, 520L, selectingText = false)
        val twoArrow = m.onMoveTwo(100f, 235f, 200f, 235f, TerminalSwipeMode.SCROLL, invertVertical = false, lineHeightPx = 20f)
        assertEquals(
            listOf(TerminalGestureEvent.Arrow(TerminalArrow.UP), TerminalGestureEvent.Arrow(TerminalArrow.UP)),
            twoArrow.events,
        )
        val twoEnd = m.onPointerUp(600L, TerminalSwipeMode.SCROLL, invertVertical = false, twoFingerTapEnabled = true)
        assertEquals(listOf(TerminalGestureEvent.GestureEnded), twoEnd.events)
    }

    @Test fun `two-finger pinch zooms font and two-finger tap fires TwoFingerTap`() {
        val m = machine()
        m.onDown(100f, 300f, 0L, selectingText = false, doubleTapEnabled = true)
        m.onPointerDown(100f, 300f, 200f, 300f, 10L, selectingText = false)
        val zoom = m.onMoveTwo(70f, 300f, 230f, 300f, TerminalSwipeMode.ARROWS, invertVertical = false, lineHeightPx = 20f)
        assertEquals(1, zoom.events.size)
        val scale = (zoom.events.single() as TerminalGestureEvent.ZoomFont).scaleFactor
        assertEquals(1.6f, scale, 0.01f)
        m.onPointerUp(80L, TerminalSwipeMode.ARROWS, invertVertical = false, twoFingerTapEnabled = true)
        m.onUp(70f, 300f, 100L, invertVertical = false, selectingText = false)

        // Two-finger quick tap -> TwoFingerTap
        m.onDown(100f, 300f, 400L, selectingText = false, doubleTapEnabled = true)
        m.onPointerDown(100f, 300f, 200f, 300f, 415L, selectingText = false)
        val tap = m.onPointerUp(480L, TerminalSwipeMode.ARROWS, invertVertical = false, twoFingerTapEnabled = true)
        assertEquals(listOf(TerminalGestureEvent.TwoFingerTap), tap.events)
        assertTrue(m.onUp(100f, 300f, 495L, invertVertical = false, selectingText = false).claimed)
    }

    @Test fun `text selection mode is never intercepted`() {
        val m = machine()
        assertFalse(m.onDown(100f, 100f, 0L, selectingText = true, doubleTapEnabled = true).claimed)
        assertFalse(m.onMoveSingle(200f, 100f, TerminalSwipeMode.ARROWS, invertVertical = false, topRow = 0, selectingText = true).claimed)
        assertFalse(m.onUp(200f, 100f, 50L, invertVertical = false, selectingText = true).claimed)
    }

    @Test fun `thumb trackpad taps to toggle and drags continuously in all four directions`() {
        val pad = ThumbTrackpadStateMachine(touchSlopPx = 8f, stepPx = 20f)
        pad.onDown(50f, 50f)
        assertTrue(pad.onMove(53f, 52f).isEmpty())
        assertEquals(ThumbTrackpadStateMachine.UpResult(wasTap = true), pad.onUp(53f, 52f))

        pad.onDown(50f, 50f)
        assertEquals(listOf(TerminalArrow.RIGHT, TerminalArrow.RIGHT), pad.onMove(95f, 52f))
        assertEquals(listOf(TerminalArrow.UP), pad.onMove(95f, 28f))
        assertEquals(ThumbTrackpadStateMachine.UpResult(wasTap = false, finalArrow = null), pad.onUp(95f, 28f))

        // Short flick emits single final arrow on lift
        pad.onDown(50f, 50f)
        assertTrue(pad.onMove(50f, 62f).isEmpty())
        assertEquals(ThumbTrackpadStateMachine.UpResult(wasTap = false, finalArrow = TerminalArrow.DOWN), pad.onUp(50f, 62f))
    }

    @Test fun `modifier state handles sticky arming, double-tap lock, long-press lock, and consumption`() {
        val mods = TerminalModifierState(doubleTapLockMs = 350L)
        assertEquals(ModifierLatch.ARMED, mods.tap(ModifierKey.CTRL, 100L))
        assertEquals(KeyHandler.KEYMOD_CTRL, mods.snapshotModifiers())
        assertTrue(mods.consume(ModifierKey.CTRL))
        assertEquals(ModifierLatch.OFF, mods.state(ModifierKey.CTRL))
        assertFalse(mods.consume(ModifierKey.CTRL))

        // Double-tap locks
        assertEquals(ModifierLatch.ARMED, mods.tap(ModifierKey.ALT, 1000L))
        assertEquals(ModifierLatch.LOCKED, mods.tap(ModifierKey.ALT, 1200L))
        assertTrue(mods.consume(ModifierKey.ALT))
        assertEquals(ModifierLatch.LOCKED, mods.state(ModifierKey.ALT))
        assertEquals(ModifierLatch.OFF, mods.tap(ModifierKey.ALT, 1500L))

        // Slow second tap turns ARMED back OFF
        assertEquals(ModifierLatch.ARMED, mods.tap(ModifierKey.SHIFT, 2000L))
        assertEquals(ModifierLatch.OFF, mods.tap(ModifierKey.SHIFT, 2600L))

        // Long-press locks; consumeArmedAll clears armed while preserving locked
        assertEquals(ModifierLatch.LOCKED, mods.longPress(ModifierKey.CTRL))
        assertEquals(ModifierLatch.ARMED, mods.tap(ModifierKey.SHIFT, 3000L))
        assertEquals(
            "Ctrl+Shift+←",
            TerminalModifierState.formatHud(mods.snapshotModifiers(), "←"),
        )
        assertTrue(mods.consumeArmedAll())
        assertEquals(ModifierLatch.LOCKED, mods.state(ModifierKey.CTRL))
        assertEquals(ModifierLatch.OFF, mods.state(ModifierKey.SHIFT))
    }

    @Test fun `terminal preferences round-trip and clamp font size safely`() {
        val defaults = TerminalPrefs.read(emptyMap<String, Any>())
        assertEquals(TerminalPrefs.DEFAULT_FONT_SP, defaults.fontSizeSp)
        assertEquals(TerminalSwipeMode.ARROWS, defaults.swipeMode)
        assertEquals(TerminalTapAction.TAB, defaults.doubleTap)
        assertEquals(TerminalTapAction.ESC, defaults.twoFingerTap)
        assertEquals(TerminalBarRows.TWO, defaults.barRows)

        val custom = TerminalPrefs(
            fontSizeSp = 15.5f,
            swipeMode = TerminalSwipeMode.SCROLL,
            invertVerticalArrows = true,
            doubleTap = TerminalTapAction.PASTE,
            twoFingerTap = TerminalTapAction.OFF,
            barRows = TerminalBarRows.ONE,
            haptics = false,
        )
        assertEquals(custom, TerminalPrefs.read(custom.values()))

        val clamped = TerminalPrefs.read(mapOf("fontSizeSp" to 99f, "swipeMode" to "BOGUS"))
        assertEquals(TerminalPrefs.MAX_FONT_SP, clamped.fontSizeSp)
        assertEquals(TerminalSwipeMode.ARROWS, clamped.swipeMode)
    }

    @Test fun `extra keys spec exposes expected rows, alternates, and control code points`() {
        assertEquals(2, TerminalExtraKeysSpec.rows(TerminalBarRows.TWO).size)
        assertEquals(1, TerminalExtraKeysSpec.rows(TerminalBarRows.ONE).size)
        assertEquals(0, TerminalExtraKeysSpec.rows(TerminalBarRows.HIDDEN).size)
        assertEquals(8, TerminalExtraKeysSpec.primaryRow.size)
        assertEquals(8, TerminalExtraKeysSpec.secondaryRow.size)
        assertEquals(3, TerminalKeyAction.ControlChar('c').codePoint)
        assertEquals(18, TerminalKeyAction.ControlChar('r').codePoint)
        assertEquals(12, TerminalKeyAction.ControlChar('l').codePoint)
        val tabKey = TerminalExtraKeysSpec.primaryRow.first { it.label == "Tab" }
        assertEquals(TerminalKeyAction.Code(KeyEvent.KEYCODE_TAB, shift = true), tabKey.altAction)
        val trackpad = TerminalExtraKeysSpec.secondaryRow.last()
        assertEquals(TerminalKeyAction.Trackpad, trackpad.action)
        assertNull(trackpad.altAction)
    }
}
