package com.phoshdroid.app.settings

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WifiNetworkModelTest {
    @Test fun `scan rows reject stale future hidden and oversized names and merge repeated bands`() {
        val rows = WifiNetworkModel.rows(listOf(
            WifiAccessPoint("Cafe", "wpa2", 30, 199_000),
            WifiAccessPoint("Cafe", "wpa2", 80, 199_000),
            WifiAccessPoint("Old", "open", 99, 1_000),
            WifiAccessPoint("Future", "open", 99, 201_000),
            WifiAccessPoint("", "open", 99, 199_000),
            WifiAccessPoint("界".repeat(11), "open", 99, 199_000),
            WifiAccessPoint("bad\nname", "open", 99, 199_000),
        ), 200_000)
        assertEquals(listOf(WifiAccessPoint("Cafe", "wpa2", 80, 199_000)), rows)
    }

    @Test fun `security modes use Android supported credentials and preserve unknown protections`() {
        assertEquals("wpa2", WifiNetworkModel.security("[WPA2-PSK-CCMP][RSN-SAE-CCMP][ESS]"))
        assertEquals("wpa3", WifiNetworkModel.security("[RSN-SAE-CCMP][ESS]"))
        assertEquals("owe", WifiNetworkModel.security("[RSN-OWE-CCMP][ESS]"))
        assertEquals("open", WifiNetworkModel.security("[ESS]"))
        for (caps in listOf("[WEP]", "[WPA2-EAP-CCMP]", "[RSN-UNKNOWN]"))
            assertEquals("unsupported", WifiNetworkModel.security(caps))
    }

    @Test fun `join validates byte limits and credentials without altering literal SSIDs`() {
        assertTrue(WifiNetworkModel.validCredentials("<b>Cafe</b>", "wpa2", "eight123"))
        assertTrue(WifiNetworkModel.validCredentials("界".repeat(10), "open", ""))
        assertFalse(WifiNetworkModel.validCredentials("界".repeat(11), "open", ""))
        assertFalse(WifiNetworkModel.validCredentials("Cafe", "wpa2", "short"))
        assertFalse(WifiNetworkModel.validCredentials("Cafe", "wpa2", "a".repeat(64)))
        assertFalse(WifiNetworkModel.validCredentials("Cafe", "wpa2", "password\n"))
        assertFalse(WifiNetworkModel.validCredentials("Cafe", "unsupported", "password"))
        assertFalse(WifiNetworkModel.validCredentials("Cafe", "open", "password"))
    }

    @Test fun `busy neighbourhoods remain bounded`() {
        assertEquals(32, WifiNetworkModel.rows((0..99).map {
            WifiAccessPoint("Network $it", "open", it, 1_000)
        }, 1_001).size)
    }
}
