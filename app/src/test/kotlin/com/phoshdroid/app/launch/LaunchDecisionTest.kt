package com.phoshdroid.app.launch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LaunchDecisionTest {

    @Test
    fun `waits while a bootstrap is in progress`() {
        for (completed in listOf(false, true)) {
            for (running in listOf(false, true)) {
                assertEquals(
                    LaunchAction.WAIT,
                    LaunchDecision.decide(
                        bootstrapInProgress = true,
                        bootstrapCompleted = completed,
                        desktopRunning = running,
                    ),
                    "expected WAIT when completed=$completed running=$running",
                )
            }
        }
    }

    @Test
    fun `forwards when the bootstrap completed and the desktop is live`() {
        assertEquals(
            LaunchAction.FORWARD,
            LaunchDecision.decide(bootstrapInProgress = false, bootstrapCompleted = true, desktopRunning = true),
        )
    }

    @Test
    fun `starts after a completed bootstrap when no session is live`() {
        assertEquals(
            LaunchAction.START,
            LaunchDecision.decide(bootstrapInProgress = false, bootstrapCompleted = true, desktopRunning = false),
        )
    }

    @Test
    fun `starts when the desktop is flagged live but this process never bootstrapped`() {
        assertEquals(
            LaunchAction.START,
            LaunchDecision.decide(bootstrapInProgress = false, bootstrapCompleted = false, desktopRunning = true),
        )
    }

    @Test
    fun `starts in a fresh process or after a failed bootstrap`() {
        // bootstrapCompleted stays false when bootstrap() returns false, so the
        // error screen's Start again button and a later icon tap both START.
        assertEquals(
            LaunchAction.START,
            LaunchDecision.decide(bootstrapInProgress = false, bootstrapCompleted = false, desktopRunning = false),
        )
    }
}
