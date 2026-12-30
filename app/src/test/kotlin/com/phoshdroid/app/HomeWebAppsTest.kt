package com.phoshdroid.app

import java.io.File
import java.net.URI
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class HomeWebAppsTest {
    private val catalog = listOf(File("src/homePreview/assets"), File("app/src/homePreview/assets"))
        .first { it.isDirectory }.resolve("home-apps.json").readText()

    @Test fun `all bundled web shortcuts resolve to trusted titles and HTTPS origins`() {
        val names = Regex(""""id"\s*:\s*"([^"]+)"\s*,\s*"name"\s*:\s*"([^"]+) \(Web\)"""")
            .findAll(catalog).associate { it.groupValues[1] to it.groupValues[2] }
        val expected = mapOf(
            "Basecamp" to "https://launchpad.37signals.com",
            "Discord" to "https://discord.com/channels/@me",
            "Google Contacts" to "https://contacts.google.com/",
            "Google Maps" to "https://maps.google.com",
            "Google Messages" to "https://messages.google.com/web/conversations",
            "Google Photos" to "https://photos.google.com/",
            "HEY" to "https://app.hey.com",
            "WhatsApp" to "https://web.whatsapp.com/",
            "X" to "https://x.com/",
            "YouTube" to "https://youtube.com/",
            "Zoom" to "https://app.zoom.us/wc/home",
        )
        assertEquals(expected.keys, names.values.toSet())
        assertEquals(expected.size, names.size)
        names.forEach { (id, name) ->
            assertTrue(HomeWebApps.supports(id))
            assertEquals("$name (Web)", HomeWebApps.title(id))
            val url = checkNotNull(HomeWebApps.target(id)?.url)
            assertEquals(expected[name], url)
            val uri = URI(url)
            assertEquals("https", uri.scheme)
            assertNotNull(uri.host)
            assertNull(uri.userInfo)
        }
    }

    @Test fun `Android browser shortcut supplies no URL`() {
        val id = "chromium.desktop"
        assertTrue(HomeWebApps.supports(id))
        assertEquals("Android browser", HomeWebApps.title(id))
        assertNull(HomeWebApps.target(id)?.url)
    }

    @Test fun `unknown ids and links cannot manufacture a web target`() {
        for (id in listOf(
            "", "desktop", "x.desktop", "X.desktop\n", "chrome.desktop", "Calculator (Web)",
            "intent://x.com", "https://x.com/", "omdroid://web/X.desktop", "YouTube.desktop?link=evil",
            "app/HEY.desktop", "Google Maps.desktop", "omdroid-index-" + "a".repeat(64) + ".desktop",
        )) {
            assertFalse(HomeWebApps.supports(id))
            assertNull(HomeWebApps.target(id))
            assertNull(HomeWebApps.title(id))
        }
    }
}
