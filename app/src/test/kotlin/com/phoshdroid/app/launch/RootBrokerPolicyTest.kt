package com.phoshdroid.app.launch

import android.content.ComponentCallbacks2
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RootBrokerPolicyTest {

    @Test
    fun `low-memory desktop sessions defer root broker start until sudo wakes it`() {
        assertFalse(RootBrokerPolicy.startEagerly(SessionKind.DESKTOP, lowMemory = true))
        assertEquals(
            RootBrokerPolicy.LOW_MEM_IDLE_TIMEOUT_S,
            RootBrokerPolicy.idleTimeoutSeconds(SessionKind.DESKTOP, lowMemory = true),
        )
    }

    @Test
    fun `normal-memory desktop sessions and AI sessions keep eager start`() {
        assertTrue(RootBrokerPolicy.startEagerly(SessionKind.DESKTOP, lowMemory = false))
        assertTrue(RootBrokerPolicy.startEagerly(SessionKind.AI, lowMemory = true))
        assertTrue(RootBrokerPolicy.startEagerly(SessionKind.AI, lowMemory = false))
        assertEquals(0, RootBrokerPolicy.idleTimeoutSeconds(SessionKind.DESKTOP, lowMemory = false))
        assertEquals(0, RootBrokerPolicy.idleTimeoutSeconds(SessionKind.AI, lowMemory = true))
    }

    @Test
    @Suppress("DEPRECATION")
    fun `onTrimMemory reclaims idle desktop broker only at RUNNING_LOW or higher`() {
        assertFalse(
            RootBrokerPolicy.shouldReclaimOnTrim(
                ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE,
                SessionKind.DESKTOP,
                brokerRunning = true,
            ),
        )
        assertTrue(
            RootBrokerPolicy.shouldReclaimOnTrim(
                ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
                SessionKind.DESKTOP,
                brokerRunning = true,
            ),
        )
        assertTrue(
            RootBrokerPolicy.shouldReclaimOnTrim(
                ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN,
                SessionKind.DESKTOP,
                brokerRunning = true,
            ),
        )
        assertFalse(
            RootBrokerPolicy.shouldReclaimOnTrim(
                ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
                SessionKind.DESKTOP,
                brokerRunning = false,
            ),
        )
        assertFalse(
            RootBrokerPolicy.shouldReclaimOnTrim(
                ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
                SessionKind.AI,
                brokerRunning = true,
            ),
        )
    }
}
