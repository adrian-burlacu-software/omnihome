package com.phoshdroid.app

import android.app.GameManager
import com.phoshdroid.app.GamePlayerHandoff.Decision
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GamePresentationTest {
    private fun decide(
        handoff: GamePlayerHandoff,
        phase: SteamWindow.Phase?,
        presenting: Boolean,
        nowMs: Long,
        available: Boolean = true,
        closing: Boolean = false,
        previewing: Boolean = false,
        autoEnabled: Boolean = true,
        hasFocus: Boolean = true,
        menuOpen: Boolean = false,
    ) = handoff.decide(available, closing, previewing, phase, presenting, autoEnabled, hasFocus, menuOpen, nowMs)

    @Test fun `window replacement holds the companion without dropping game mode`() {
        val handoff = GamePlayerHandoff(transitionGraceMs = 15_000L)
        assertEquals(Decision.NONE, decide(handoff, SteamWindow.Phase.WAITING, presenting = false, nowMs = 1_000L))
        assertEquals(Decision.PRESENT, decide(handoff, SteamWindow.Phase.RUNNING, presenting = false, nowMs = 2_000L))
        handoff.onLaunchStarted()
        // Startup window replaced by main game window (same session, brief TRANSITION phase).
        assertEquals(Decision.HOLD, decide(handoff, SteamWindow.Phase.TRANSITION, presenting = true, nowMs = 11_700L))
        assertEquals(26_700L, handoff.transitionDeadlineMs)
        assertEquals(Decision.HOLD, decide(handoff, SteamWindow.Phase.TRANSITION, presenting = true, nowMs = 13_200L))
        // Main window settles back to RUNNING inside the same PlayerActivity.
        assertEquals(Decision.NONE, decide(handoff, SteamWindow.Phase.RUNNING, presenting = true, nowMs = 13_500L))
        assertNull(handoff.transitionDeadlineMs)
        assertFalse(handoff.pausedByUser)
    }

    @Test fun `long transition dismisses cleanly and automatically re-presents when running returns`() {
        val handoff = GamePlayerHandoff(transitionGraceMs = 15_000L)
        assertEquals(Decision.PRESENT, decide(handoff, SteamWindow.Phase.RUNNING, presenting = false, nowMs = 1_000L))
        handoff.onLaunchStarted()
        assertEquals(Decision.HOLD, decide(handoff, SteamWindow.Phase.TRANSITION, presenting = true, nowMs = 5_000L))
        assertEquals(Decision.HOLD, decide(handoff, SteamWindow.Phase.TRANSITION, presenting = true, nowMs = 19_999L))
        // Transition grace expires: Home shows loading UI, without marking user-paused.
        assertEquals(Decision.DISMISS, decide(handoff, SteamWindow.Phase.TRANSITION, presenting = true, nowMs = 20_000L))
        handoff.onHostDismissed()
        // While ActivityResult is still in flight, RUNNING must wait rather than double-launch.
        assertEquals(Decision.NONE, decide(handoff, SteamWindow.Phase.RUNNING, presenting = false, nowMs = 20_005L))
        handoff.onPlayerResult(requestedControls = false, wasPresenting = false)
        assertFalse(handoff.pausedByUser)
        assertFalse(handoff.awaitingResult)
        // Once old PlayerActivity has finished and Home has focus, auto-handoff resumes.
        assertEquals(Decision.PRESENT, decide(handoff, SteamWindow.Phase.RUNNING, presenting = false, nowMs = 20_020L))
    }

    @Test fun `prompt dismisses immediately for Home input and returns to companion after play resumes`() {
        val handoff = GamePlayerHandoff()
        assertEquals(Decision.PRESENT, decide(handoff, SteamWindow.Phase.RUNNING, presenting = false, nowMs = 1_000L))
        handoff.onLaunchStarted()
        assertEquals(Decision.DISMISS, decide(handoff, SteamWindow.Phase.PROMPT, presenting = true, nowMs = 3_000L))
        handoff.onHostDismissed()
        handoff.onPlayerResult(requestedControls = false, wasPresenting = false)
        assertFalse(handoff.pausedByUser)
        assertEquals(Decision.NONE, decide(handoff, SteamWindow.Phase.PROMPT, presenting = false, nowMs = 4_000L))
        assertEquals(Decision.PRESENT, decide(handoff, SteamWindow.Phase.RUNNING, presenting = false, nowMs = 8_000L))
    }

    @Test fun `two-finger return keeps the game in Home until manually sent back`() {
        val handoff = GamePlayerHandoff()
        assertEquals(Decision.PRESENT, decide(handoff, SteamWindow.Phase.RUNNING, presenting = false, nowMs = 1_000L))
        handoff.onLaunchStarted()
        // PlayerActivity returned RESULT_OK while still active.
        handoff.onPlayerResult(requestedControls = true, wasPresenting = true)
        assertTrue(handoff.pausedByUser)
        assertEquals(Decision.NONE, decide(handoff, SteamWindow.Phase.RUNNING, presenting = false, nowMs = 2_000L))
        // Explicit "Play in Omdroid Games" clears the pause and restores automatic transitions.
        handoff.onManualPresent()
        assertFalse(handoff.pausedByUser)
        handoff.onLaunchStarted()
        assertEquals(Decision.HOLD, decide(handoff, SteamWindow.Phase.TRANSITION, presenting = true, nowMs = 3_000L))
    }

    @Test fun `unexpected companion exit or launch failure does not spin-relaunch`() {
        val handoff = GamePlayerHandoff()
        assertEquals(Decision.PRESENT, decide(handoff, SteamWindow.Phase.RUNNING, presenting = false, nowMs = 1_000L))
        handoff.onLaunchStarted()
        handoff.onPlayerResult(requestedControls = false, wasPresenting = true)
        assertTrue(handoff.pausedByUser)
        assertEquals(Decision.NONE, decide(handoff, SteamWindow.Phase.RUNNING, presenting = false, nowMs = 2_000L))

        handoff.resetForRetry()
        assertEquals(Decision.PRESENT, decide(handoff, SteamWindow.Phase.RUNNING, presenting = false, nowMs = 3_000L))
        handoff.onLaunchStarted()
        handoff.onLaunchFailed()
        assertTrue(handoff.pausedByUser)
        assertFalse(handoff.awaitingResult)
        assertEquals(Decision.NONE, decide(handoff, SteamWindow.Phase.RUNNING, presenting = false, nowMs = 4_000L))
    }

    @Test fun `closing, preview, missing focus, open menu, and disabled pref are respected`() {
        val handoff = GamePlayerHandoff()
        assertEquals(Decision.NONE, decide(handoff, SteamWindow.Phase.RUNNING, presenting = false, nowMs = 1_000L, autoEnabled = false))
        assertEquals(Decision.NONE, decide(handoff, SteamWindow.Phase.RUNNING, presenting = false, nowMs = 1_000L, hasFocus = false))
        assertEquals(Decision.NONE, decide(handoff, SteamWindow.Phase.RUNNING, presenting = false, nowMs = 1_000L, menuOpen = true))
        assertEquals(Decision.DISMISS, decide(handoff, SteamWindow.Phase.RUNNING, presenting = true, nowMs = 1_000L, closing = true))
        assertEquals(Decision.DISMISS, decide(handoff, SteamWindow.Phase.RUNNING, presenting = true, nowMs = 1_000L, previewing = true))
        assertEquals(Decision.DISMISS, decide(handoff, SteamWindow.Phase.CLOSING, presenting = true, nowMs = 1_000L))
        assertEquals(Decision.DISMISS, decide(handoff, SteamWindow.Phase.TRANSITION, presenting = true, nowMs = 1_000L, available = false))
        handoff.restore(pausedByUser = true)
        assertEquals(Decision.NONE, decide(handoff, SteamWindow.Phase.RUNNING, presenting = false, nowMs = 2_000L))
    }

    @Test fun `game mode names cover all Android GameManager constants`() {
        assertEquals("Performance", GamePresentation.modeName(GameManager.GAME_MODE_PERFORMANCE))
        assertEquals("Battery", GamePresentation.modeName(GameManager.GAME_MODE_BATTERY))
        assertEquals("Standard", GamePresentation.modeName(GameManager.GAME_MODE_STANDARD))
        assertEquals("Unavailable", GamePresentation.modeName(GameManager.GAME_MODE_UNSUPPORTED))
        assertEquals("Custom", GamePresentation.modeName(GameManager.GAME_MODE_CUSTOM))
        assertNull(GamePresentation.modeName(null))
    }
}
