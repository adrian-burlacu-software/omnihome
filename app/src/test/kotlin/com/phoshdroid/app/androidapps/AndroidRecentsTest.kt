package com.phoshdroid.app.androidapps

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AndroidRecentsTest {
    private val apps =
        mapOf(
            "org.mozilla.firefox" to ("org.mozilla.firefox-1" to "Firefox"),
            "com.whatsapp" to ("com.whatsapp-2" to "WhatsApp"),
            "com.spotify.music" to ("com.spotify.music-3" to "Spotify"),
        )

    @Test
    fun `newest first, one card per app, only exported apps, never Omnihome`() {
        val picked =
            AndroidRecents.pick(
                listOf(
                    UsageSighting("org.mozilla.firefox", 100),
                    UsageSighting("com.whatsapp", 300),
                    UsageSighting("org.mozilla.firefox", 500),
                    UsageSighting("com.android.systemui", 900),
                    UsageSighting("com.omnihome.app", 950),
                ),
                apps,
                emptyMap(),
                "com.omnihome.app",
            )
        assertEquals(listOf("org.mozilla.firefox-1" to 500L, "com.whatsapp-2" to 300L), picked.map { it.id to it.lastUsedMillis })
        assertEquals("Firefox", picked[0].name)
    }

    @Test
    fun `a forgotten app stays away until it is used again`() {
        val sightings = listOf(UsageSighting("com.whatsapp", 300), UsageSighting("com.spotify.music", 400))
        val forgotten = mapOf("com.whatsapp-2" to 350L, "com.spotify.music-3" to 350L)
        assertEquals(listOf("com.spotify.music-3"), AndroidRecents.pick(sightings, apps, forgotten, "x").map { it.id })
    }

    @Test
    fun `at most twelve`() {
        val many = (1..20).associate { "p$it" to ("p$it-id" to "P$it") }
        val sightings = (1..20).map { UsageSighting("p$it", it.toLong()) }
        val picked = AndroidRecents.pick(sightings, many, emptyMap(), "x")
        assertEquals(AndroidRecents.MAX_APPS, picked.size)
        assertEquals("p20-id", picked.first().id)
    }

    @Test
    fun `old forget marks are pruned`() {
        val now = AndroidRecents.LOOKBACK_MILLIS * 2
        val kept = AndroidRecents.pruneForgotten(mapOf("a" to now - 1, "b" to 1L), now)
        assertEquals(setOf("a"), kept.keys)
    }

    @Test
    fun `the guest file is JSON with icon paths and escaped names`() {
        val json =
            AndroidRecents.json(true, listOf(RecentAndroidApp("com.x-1", "Say \"hi\"\\\n", 42)), 7)
        assertEquals(
            "{\"version\":1,\"updated\":7,\"granted\":true,\"apps\":[{\"id\":\"com.x-1\",\"name\":\"Say \\\"hi\\\"\\\\\\u000a\"," +
                "\"icon\":\"${AndroidAppIndex.GUEST_ICONS}/com.x-1.png\",\"lastUsed\":42}]}\n",
            json,
        )
        assertTrue(AndroidRecents.json(false, emptyList(), 1).contains("\"granted\":false,\"apps\":[]"))
    }

    @Test
    fun `requests the switcher may send`() {
        val now = 1_000_000L
        assertEquals(AndroidAppIndex.Request.Open("com.x-1"), AndroidAppIndex.parseCommand("open com.x-1 $now", now))
        assertEquals(AndroidAppIndex.Request.Forget("com.x-1"), AndroidAppIndex.parseCommand("forget com.x-1 $now\n", now))
        assertEquals(AndroidAppIndex.Request.Recents, AndroidAppIndex.parseCommand("recents $now", now))
        assertEquals(AndroidAppIndex.Request.UsageAccess, AndroidAppIndex.parseCommand("usage-access $now", now))
        assertEquals(AndroidAppIndex.Request.FilesAccess, AndroidAppIndex.parseCommand("files-access $now", now))
        assertNull(AndroidAppIndex.parseCommand("files-access extra $now", now))
        assertNull(AndroidAppIndex.parseCommand("recents ${now - 1000}", now))
        assertNull(AndroidAppIndex.parseCommand("forget ../x $now", now))
        assertNull(AndroidAppIndex.parseCommand("recents extra $now", now))
        assertNull(AndroidAppIndex.parseCommand("kill com.x-1 $now", now))
        assertEquals("com.x-1", AndroidAppIndex.parseRequest("open com.x-1 $now", now))
        assertNull(AndroidAppIndex.parseRequest("forget com.x-1 $now", now))
    }
}
