package com.phoshdroid.app.settings

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WifiNetworkNameTest {
    @Test fun `unknown and empty names stay unavailable`() {
        for (raw in listOf(null, "", "<unknown ssid>", "\"\"", "x".repeat(131)))
            assertNull(WifiNetworkName.display(raw))
    }

    @Test fun `Android wrapper quotes are removed without changing the name`() {
        assertEquals(" Home Wi-Fi ", WifiNetworkName.display("\" Home Wi-Fi \""))
        assertEquals("家里的 Wi-Fi", WifiNetworkName.display("\"家里的 Wi-Fi\""))
        assertEquals("a\"b", WifiNetworkName.display("\"a\"b\""))
        assertEquals("ff0102", WifiNetworkName.display("ff0102"))
    }

    @Test fun `network text is literal and hidden control characters cannot rewrite the row`() {
        assertEquals("<b>Wi-Fi</b>", WifiNetworkName.display("\"<b>Wi-Fi</b>\""))
        assertEquals("a\uFFFDb\uFFFDc\uFFFD", WifiNetworkName.display("\"a\nb\u202ec\u0000\""))
        assertEquals(" ", WifiNetworkName.display("\" \""))
    }
}
