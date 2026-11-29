package com.termux.x11.utils

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Pure JVM tests for [ImeResizePolicy]: resizing the X surface at the start of an IME animation,
 * failing open to settled-inset and legacy visible-frame fallbacks when animation callbacks do not
 * fire, and halving the resized surface on the software half-resolution path.
 */
class ImeResizePolicyTest {

    // Tablet geometry from the launch contract (3200x1971, odd height normal).
    private val tabletW = 3200
    private val tabletH = 1971
    private val keyboardH = 700

    private fun applyInsets(
        tracker: ImeResizePolicy.Tracker,
        resizeAllowed: Boolean = true,
        imeVisible: Boolean = true,
        dispatchedImeBottom: Int = keyboardH,
        rootImeBottom: Int = dispatchedImeBottom,
        containerHeight: Int = tabletH,
    ) = tracker.onApplyWindowInsets(
        resizeAllowed,
        imeVisible,
        dispatchedImeBottom,
        rootImeBottom,
        containerHeight,
    )

    private fun animStart(
        tracker: ImeResizePolicy.Tracker,
        resizeAllowed: Boolean = true,
        boundsLowerBottom: Int = 0,
        boundsUpperBottom: Int = keyboardH,
        hasRootInsets: Boolean = true,
        rootImeVisible: Boolean = true,
        rootImeBottom: Int = if (rootImeVisible) boundsUpperBottom else 0,
        layoutAncestorBottomInset: Int = 0,
        containerHeight: Int = tabletH,
    ) = tracker.onAnimationStart(
        resizeAllowed,
        boundsLowerBottom,
        boundsUpperBottom,
        hasRootInsets,
        rootImeVisible,
        rootImeBottom,
        layoutAncestorBottomInset,
        containerHeight,
    )

    private fun animEnd(
        tracker: ImeResizePolicy.Tracker,
        resizeAllowed: Boolean = true,
        hasSettledInsets: Boolean = true,
        settledImeVisible: Boolean = true,
        settledRootImeBottom: Int = if (settledImeVisible) keyboardH else 0,
        layoutAncestorBottomInset: Int = 0,
        containerHeight: Int = tabletH,
    ) = tracker.onAnimationEnd(
        resizeAllowed,
        hasSettledInsets,
        settledImeVisible,
        settledRootImeBottom,
        layoutAncestorBottomInset,
        containerHeight,
    )

    private fun legacyLayout(
        tracker: ImeResizePolicy.Tracker,
        resizeAllowed: Boolean = true,
        legacyConditionsMet: Boolean = true,
        rootHeight: Int = tabletH,
        usableHeightNow: Int = tabletH - keyboardH,
        containerHeight: Int = tabletH,
    ) = tracker.onLegacyGlobalLayout(
        resizeAllowed,
        legacyConditionsMet,
        rootHeight,
        usableHeightNow,
        containerHeight,
    )

    private fun resizedScreen(
        surfaceWidth: Int = tabletW,
        containerHeight: Int = tabletH,
        bottomInset: Int = keyboardH,
        resolutionMode: String = "native",
        displayScale: Int = 100,
        exactResolution: String = "1280x1024",
        customResolution: String = "1280x1024",
        adjustResolution: Boolean = true,
    ) = ImeResizePolicy.resolveResizedScreenSize(
        surfaceWidth,
        containerHeight,
        bottomInset,
        resolutionMode,
        displayScale,
        exactResolution,
        customResolution,
        adjustResolution,
    )

    @Test
    fun `resizes to final keyboard target at animation start before progress frames run`() {
        val tracker = ImeResizePolicy.Tracker()

        tracker.onAnimationPrepare()
        assertTrue(tracker.isAnimating())

        // Android 11+ dispatches end-state insets between onPrepare and onStart (frame 0).
        val atPrepareInsets = applyInsets(tracker, imeVisible = true, dispatchedImeBottom = keyboardH)
        assertEquals(keyboardH, atPrepareInsets)
        assertEquals(ImeResizePolicy.Source.ANIMATION_START, tracker.lastSource())
        assertEquals(1271, ImeResizePolicy.targetSurfaceHeight(tabletH, atPrepareInsets))

        // onStart confirms the same target without moving it again.
        assertEquals(keyboardH, animStart(tracker, rootImeVisible = true))

        // Intermediate animation ticks never change the target.
        assertEquals(keyboardH, tracker.onAnimationProgress())
        assertEquals(keyboardH, tracker.onAnimationProgress())

        // onEnd reconciles to the exact same settled height (no-op).
        assertEquals(keyboardH, animEnd(tracker, settledImeVisible = true))
        assertFalse(tracker.isAnimating())
    }

    @Test
    fun `restores full height at the start of a close animation`() {
        val tracker = ImeResizePolicy.Tracker()
        applyInsets(tracker, imeVisible = true, dispatchedImeBottom = keyboardH)
        assertEquals(keyboardH, tracker.appliedBottom())

        tracker.onAnimationPrepare()
        val atPrepareInsets = applyInsets(tracker, imeVisible = false, dispatchedImeBottom = 0)
        assertEquals(0, atPrepareInsets)
        assertEquals(tabletH, ImeResizePolicy.targetSurfaceHeight(tabletH, atPrepareInsets))

        // bounds still carry upperBound = keyboardH even while closing; target stays 0.
        assertEquals(0, animStart(tracker, rootImeVisible = false, rootImeBottom = 0))
        assertEquals(0, tracker.onAnimationProgress())

        assertEquals(0, animEnd(tracker, settledImeVisible = false, settledRootImeBottom = 0))
        assertFalse(tracker.isAnimating())
    }

    @Test
    fun `uses animation bounds on start when an OEM skips onApplyWindowInsets during prepare`() {
        val tracker = ImeResizePolicy.Tracker()

        tracker.onAnimationPrepare()
        assertEquals(keyboardH, animStart(tracker, rootImeVisible = true))
        assertEquals(ImeResizePolicy.Source.ANIMATION_START, tracker.lastSource())
        assertEquals(keyboardH, animEnd(tracker, settledImeVisible = true))

        // Close without intermediate onApplyWindowInsets, even when rootInsets has not flipped yet.
        tracker.onAnimationPrepare()
        assertEquals(0, animStart(tracker, rootImeVisible = true, rootImeBottom = keyboardH))
        assertEquals(0, animEnd(tracker, settledImeVisible = false, settledRootImeBottom = 0))
    }

    @Test
    fun `unrelated insets during prepare do not mask animation bounds on start`() {
        val tracker = ImeResizePolicy.Tracker()

        tracker.onAnimationPrepare()
        // E.g. status bar insets dispatched before IME state flipped: IME still reports 0/false.
        applyInsets(tracker, imeVisible = false, dispatchedImeBottom = 0, rootImeBottom = 0)

        assertEquals(keyboardH, animStart(tracker, rootImeVisible = true))
    }

    @Test
    fun `never double subtracts when an ancestor already consumed the IME inset`() {
        val tracker = ImeResizePolicy.Tracker()
        val shrunkContainer = tabletH - keyboardH

        tracker.onAnimationPrepare()
        // DecorView consumed all 700 px: rootImeBottom is 700, dispatchedImeBottom is 0.
        assertEquals(
            0,
            applyInsets(
                tracker,
                imeVisible = true,
                dispatchedImeBottom = 0,
                rootImeBottom = keyboardH,
                containerHeight = shrunkContainer,
            ),
        )
        assertEquals(
            0,
            animStart(
                tracker,
                rootImeVisible = true,
                rootImeBottom = keyboardH,
                layoutAncestorBottomInset = keyboardH,
                containerHeight = shrunkContainer,
            ),
        )
        assertEquals(
            0,
            animEnd(
                tracker,
                settledImeVisible = true,
                settledRootImeBottom = keyboardH,
                layoutAncestorBottomInset = keyboardH,
                containerHeight = shrunkContainer,
            ),
        )
    }

    @Test
    fun `reconciles back to settled height when an open animation is cancelled mid flight`() {
        val tracker = ImeResizePolicy.Tracker()

        tracker.onAnimationPrepare()
        assertEquals(keyboardH, applyInsets(tracker, imeVisible = true, dispatchedImeBottom = keyboardH))
        assertEquals(keyboardH, animStart(tracker, rootImeVisible = true))

        // Animation cancelled before completion: IME ended up hidden.
        assertEquals(0, animEnd(tracker, settledImeVisible = false, settledRootImeBottom = 0))
        assertFalse(tracker.isAnimating())
    }

    @Test
    fun `handles animation cancelled during prepare without onStart`() {
        val tracker = ImeResizePolicy.Tracker()

        tracker.onAnimationPrepare()
        assertTrue(tracker.isAnimating())
        assertEquals(0, animEnd(tracker, settledImeVisible = false, settledRootImeBottom = 0))
        assertFalse(tracker.isAnimating())
    }

    @Test
    fun `overlapping open and close animations keep the newer animation target`() {
        val tracker = ImeResizePolicy.Tracker()

        // Open animation starts.
        tracker.onAnimationPrepare()
        assertEquals(keyboardH, applyInsets(tracker, imeVisible = true, dispatchedImeBottom = keyboardH))
        assertEquals(keyboardH, animStart(tracker, rootImeVisible = true))

        // Close animation starts before open animation ends.
        tracker.onAnimationPrepare()
        assertEquals(0, applyInsets(tracker, imeVisible = false, dispatchedImeBottom = 0))
        assertEquals(0, animStart(tracker, rootImeVisible = false, rootImeBottom = 0))

        // First animation ends while the close animation is still running: target stays 0.
        assertEquals(0, animEnd(tracker, settledImeVisible = false, settledRootImeBottom = 0))
        assertTrue(tracker.isAnimating())

        // Close animation ends.
        assertEquals(0, animEnd(tracker, settledImeVisible = false, settledRootImeBottom = 0))
        assertFalse(tracker.isAnimating())
    }

    @Test
    fun `non IME animations are filtered out by type mask`() {
        val imeMask = 1 shl 3
        val statusBarsMask = 1 shl 0
        val navBarsMask = 1 shl 1

        assertFalse(ImeResizePolicy.isImeAnimation(statusBarsMask or navBarsMask, imeMask))
        assertTrue(ImeResizePolicy.isImeAnimation(imeMask, imeMask))
        assertTrue(ImeResizePolicy.isImeAnimation(imeMask or navBarsMask, imeMask))
    }

    @Test
    fun `falls back to settled WindowInsets when no animation callback runs`() {
        val tracker = ImeResizePolicy.Tracker()

        // No onPrepare/onStart ever arrives (e.g. animator_duration_scale = 0 or non-animating OEM).
        assertEquals(keyboardH, applyInsets(tracker, imeVisible = true, dispatchedImeBottom = keyboardH))
        assertEquals(ImeResizePolicy.Source.WINDOW_INSETS, tracker.lastSource())
        assertEquals(1271, ImeResizePolicy.targetSurfaceHeight(tabletH, tracker.appliedBottom()))

        // Keyboard height changes while open (e.g. emoji picker).
        assertEquals(920, applyInsets(tracker, imeVisible = true, dispatchedImeBottom = 920))

        // Keyboard closes.
        assertEquals(0, applyInsets(tracker, imeVisible = false, dispatchedImeBottom = 0))
    }

    @Test
    fun `falls back to legacy visible display frame when neither animation nor IME insets fire`() {
        val tracker = ImeResizePolicy.Tracker()

        // Initial attach delivered zero IME insets (never observed an IME via WindowInsets).
        assertEquals(0, applyInsets(tracker, imeVisible = false, dispatchedImeBottom = 0))
        assertFalse(tracker.hasObservedImeInsets())

        // Legacy GlobalLayout sees the keyboard after it settles (> rootHeight / 4).
        val openBottom = legacyLayout(tracker, usableHeightNow = tabletH - keyboardH)
        assertEquals(keyboardH, openBottom)
        assertEquals(ImeResizePolicy.Source.LEGACY_FALLBACK, tracker.lastSource())
        assertEquals(1271, ImeResizePolicy.targetSurfaceHeight(tabletH, openBottom))

        // Small bar peek (<= rootHeight / 4) is ignored and restores full height.
        val closedBottom = legacyLayout(tracker, usableHeightNow = tabletH - 80)
        assertEquals(0, closedBottom)
    }

    @Test
    fun `legacy fallback does not double subtract a top cutout outside the content container`() {
        // 2400 px display with 90 px top cutout outside content (containerHeight = 2310) and 780 px IME.
        val bottom = ImeResizePolicy.computeLegacyFallbackBottom(2400, 1530, 2310)
        assertEquals(780, bottom)
        assertEquals(1530, ImeResizePolicy.targetSurfaceHeight(2310, bottom))
    }

    @Test
    fun `legacy fallback yields during an active open or close animation`() {
        val tracker = ImeResizePolicy.Tracker()

        // Open animation starts at t = 0: visible frame has NOT shrunk yet.
        tracker.onAnimationPrepare()
        assertEquals(keyboardH, applyInsets(tracker, imeVisible = true, dispatchedImeBottom = keyboardH))
        assertEquals(keyboardH, legacyLayout(tracker, usableHeightNow = tabletH))
        animEnd(tracker, settledImeVisible = true)

        // Close animation starts at t = 0: visible frame is STILL shrunk to tabletH - keyboardH.
        tracker.onAnimationPrepare()
        assertEquals(0, applyInsets(tracker, imeVisible = false, dispatchedImeBottom = 0))
        assertEquals(0, legacyLayout(tracker, usableHeightNow = tabletH - keyboardH))
        animEnd(tracker, settledImeVisible = false, settledRootImeBottom = 0)

        // Even right after onEnd before visible frame catches up, WindowInsets remains authoritative.
        assertEquals(0, legacyLayout(tracker, usableHeightNow = tabletH - keyboardH))
    }

    @Test
    fun `disabling resize or entering DeX clears any applied keyboard inset`() {
        assertFalse(ImeResizePolicy.shouldResizeForInsets(false, true, false))
        assertFalse(ImeResizePolicy.shouldResizeForInsets(true, false, false))
        assertFalse(ImeResizePolicy.shouldResizeForInsets(true, true, true))
        assertTrue(ImeResizePolicy.shouldResizeForInsets(true, true, false))

        val tracker = ImeResizePolicy.Tracker()
        assertEquals(keyboardH, applyInsets(tracker, imeVisible = true, dispatchedImeBottom = keyboardH))
        // Entering DeX resets appliedBottom to 0 instead of leaving the desktop shrunk.
        assertEquals(0, applyInsets(tracker, resizeAllowed = false, imeVisible = true, dispatchedImeBottom = keyboardH))
    }

    @Test
    fun `clamps oversized insets to preserve minimum usable surface height`() {
        val clamped = ImeResizePolicy.clampBottomInset(tabletH + 50, tabletH)
        assertEquals(tabletH - ImeResizePolicy.MIN_USABLE_HEIGHT_PX, clamped)
        assertEquals(ImeResizePolicy.MIN_USABLE_HEIGHT_PX, ImeResizePolicy.targetSurfaceHeight(tabletH, clamped))

        // Before first layout (containerHeight == 0), positive insets are not falsely zeroed.
        assertEquals(keyboardH, ImeResizePolicy.clampBottomInset(keyboardH, 0))
    }

    @Test
    fun `configuration change clears stale animation state so a dropped onEnd cannot wedge tracking`() {
        val tracker = ImeResizePolicy.Tracker()
        tracker.onAnimationPrepare()
        assertTrue(tracker.isAnimating())

        tracker.onConfigurationChanged()
        assertFalse(tracker.isAnimating())
        assertEquals(0, applyInsets(tracker, imeVisible = false, dispatchedImeBottom = 0))
    }

    @Test
    fun `half resolution halves the resized surface rather than the pre keyboard surface`() {
        // Native mode: 3200x1971 minus 700 px keyboard -> 3200x1271.
        assertEquals(
            ImeResizePolicy.ScreenSize(3200, 1271),
            resizedScreen(resolutionMode = "native", displayScale = 100),
        )

        // Half-resolution software path (scaled, displayScale=200): halves 3200x1271 -> 1600x635,
        // NOT the pre-keyboard 3200x1971 -> 1600x985.
        assertEquals(
            ImeResizePolicy.ScreenSize(1600, 635),
            resizedScreen(resolutionMode = "scaled", displayScale = 200),
        )

        // When keyboard closes (bottomInset = 0), half-resolution returns to 1600x985.
        assertEquals(
            ImeResizePolicy.ScreenSize(1600, 985),
            resizedScreen(bottomInset = 0, resolutionMode = "scaled", displayScale = 200),
        )
    }

    @Test
    fun `half resolution preserves orientation when keyboard makes a near square screen wider than tall`() {
        // Foldable unfolded 2076x2152 with a 900 px keyboard -> surface 2076x1252 -> half 1038x626.
        assertEquals(
            ImeResizePolicy.ScreenSize(1038, 626),
            resizedScreen(
                surfaceWidth = 2076,
                containerHeight = 2152,
                bottomInset = 900,
                resolutionMode = "scaled",
                displayScale = 200,
            ),
        )
    }

    @Test
    fun `invalid scale fails open to unscaled surface dimensions`() {
        val zeroScale =
            ImeResizePolicy.resolveScreenSize(3200, 1271, "scaled", 0, "1280x1024", "1280x1024", false)
        assertEquals(ImeResizePolicy.ScreenSize(3200, 1271), zeroScale)
    }
}
