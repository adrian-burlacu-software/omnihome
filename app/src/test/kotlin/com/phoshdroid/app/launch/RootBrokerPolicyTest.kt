package com.phoshdroid.app.launch

import android.content.ComponentCallbacks2
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RootBrokerPolicyTest {

    @Test
    @Suppress("DEPRECATION")
    fun `onTrimMemory reclaims an idle broker only at RUNNING_LOW or higher`() {
        assertFalse(RootBrokerPolicy.shouldReclaimOnTrim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE, brokerRunning = true))
        assertTrue(RootBrokerPolicy.shouldReclaimOnTrim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW, brokerRunning = true))
        assertTrue(RootBrokerPolicy.shouldReclaimOnTrim(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN, brokerRunning = true))
        assertFalse(RootBrokerPolicy.shouldReclaimOnTrim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL, brokerRunning = false))
    }

    @Test
    fun `onLowMemory reclaims only a running broker`() {
        assertTrue(RootBrokerPolicy.shouldReclaimOnLowMemory(brokerRunning = true))
        assertFalse(RootBrokerPolicy.shouldReclaimOnLowMemory(brokerRunning = false))
    }
}
