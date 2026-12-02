package com.phoshdroid.app.launch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LaunchDecisionTest {

    @Test
    fun `waits while a bootstrap is in progress`() {
        assertEquals(
            LaunchAction.WAIT,
            LaunchDecision.decide(
                bootstrapInProgress = true,
                bootstrapCompleted = false,
                activeKind = null,
            ),
        )
    }

    @Test
    fun `in progress wins over a completed bootstrap and any running session`() {
        for (kind in listOf(null, SessionKind.DESKTOP, SessionKind.AI)) {
            assertEquals(
                LaunchAction.WAIT,
                LaunchDecision.decide(
                    bootstrapInProgress = true,
                    bootstrapCompleted = true,
                    activeKind = kind,
                ),
                "expected WAIT when activeKind=$kind",
            )
        }
    }

    @Test
    fun `forwards when the bootstrap completed and a desktop session is live`() {
        assertEquals(
            LaunchAction.FORWARD,
            LaunchDecision.decide(
                bootstrapInProgress = false,
                bootstrapCompleted = true,
                activeKind = SessionKind.DESKTOP,
            ),
        )
    }

    @Test
    fun `starts instead of forwarding when an AI session is live`() {
        assertEquals(
            LaunchAction.START,
            LaunchDecision.decide(
                bootstrapInProgress = false,
                bootstrapCompleted = true,
                activeKind = SessionKind.AI,
            ),
        )
    }

    @Test
    fun `starts after a completed bootstrap when no session is live`() {
        assertEquals(
            LaunchAction.START,
            LaunchDecision.decide(
                bootstrapInProgress = false,
                bootstrapCompleted = true,
                activeKind = null,
            ),
        )
    }

    @Test
    fun `starts in a fresh process with nothing live`() {
        assertEquals(
            LaunchAction.START,
            LaunchDecision.decide(
                bootstrapInProgress = false,
                bootstrapCompleted = false,
                activeKind = null,
            ),
        )
    }

    @Test
    fun `starts when a desktop session is flagged live but this process never bootstrapped`() {
        assertEquals(
            LaunchAction.START,
            LaunchDecision.decide(
                bootstrapInProgress = false,
                bootstrapCompleted = false,
                activeKind = SessionKind.DESKTOP,
            ),
        )
    }

    @Test
    fun `starts when an AI session is live in a fresh process`() {
        assertEquals(
            LaunchAction.START,
            LaunchDecision.decide(
                bootstrapInProgress = false,
                bootstrapCompleted = false,
                activeKind = SessionKind.AI,
            ),
        )
    }

    @Test
    fun `starts after a failed bootstrap`() {
        // bootstrapCompleted stays false when bootstrap() returns false, so the
        // error screen's Start again button and a later icon tap both START.
        assertEquals(
            LaunchAction.START,
            LaunchDecision.decide(
                bootstrapInProgress = false,
                bootstrapCompleted = false,
                activeKind = null,
            ),
        )
    }
}
