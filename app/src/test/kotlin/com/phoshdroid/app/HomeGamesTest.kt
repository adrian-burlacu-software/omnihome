package com.phoshdroid.app

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class HomeGamesTest {
    @Test fun `Steam Client uses one private desktop ticket and never a store launch argument`() {
        val item = HomeGames.client
        assertEquals(HomeRoute.STEAM_CLIENT, item.route)
        assertEquals(listOf(item), HomeLibrary.filter(listOf(item), Shelf.GAMES, "Steam"))
        assertEquals(listOf(item), HomeLibrary.filter(listOf(item), Shelf.LINUX, "Steam"))
        assertTrue(SteamStore.local(listOf(item)).isEmpty())
        val ticket = HomeLibrary.request(item.desktopId)
        assertEquals("steam-arm64", HomeLibrary.consume(ticket)?.id)
        assertNull(HomeLibrary.consume(ticket))
        for (bad in listOf("steam-arm64\n", "steam-arm64 480", "steam-arm64;id", "steam://install/1")) {
            assertFalse(HomeLibrary.validId(bad))
        }
    }

    @Test fun `renderer overrides are a closed set and invalid preferences restore Auto`() {
        for (mode in GameRenderer.entries) {
            val token = HomeLibrary.request(mode.id)
            assertEquals(mode.id, HomeLibrary.consume(token)?.id)
            assertNull(HomeLibrary.consume(token))
            assertEquals(mode, GameRenderer.saved(mode.id))
        }
        for (id in listOf("steam-1-auto", "steam-1148350-auto\n", "steam-1148350-$(id)", "auto", "steam://run/1")) {
            assertFalse(HomeLibrary.validId(id))
            assertEquals(GameRenderer.AUTO, GameRenderer.saved(id))
        }
        assertEquals(GameRenderer.AUTO, GameRenderer.saved(null))
    }

    @Test fun `local and streamed games use different routes on every shelf`() {
        val entries = listOf(HomeGames.link, HomeGames.powder, HomeLibrary.vectorRun)
        assertEquals(HomeGames.link, HomeLibrary.filter(entries, Shelf.GAMES, "Steam").first())
        assertEquals(listOf(HomeGames.powder), HomeLibrary.filter(entries, Shelf.LINUX, "steam"))
        assertEquals(listOf(HomeGames.link), HomeLibrary.filter(entries, Shelf.ALL, "stream"))
        assertEquals(HomeRoute.POWDER, HomeLibrary.pinned(entries, listOf(HomeGames.powder.key)).single().route)
        assertEquals(HomeRoute.STREAM, HomeGames.link.route)
        assertTrue(HomeLibrary.filter(entries, Shelf.PHONE, "").isEmpty())
    }

    @Test fun `game report reads are bounded and never follow symlinks`(@TempDir dir: Path) {
        val runtime = Files.createDirectories(dir.resolve("usr/tmp/omarchy-runtime"))
        val path = runtime.resolve("steam-play.json")
        Files.writeString(path, "{}")
        assertEquals("{}", HomeLibrary.gameReport(dir.toFile()))
        Files.write(path, ByteArray(2049))
        assertNull(HomeLibrary.gameReport(dir.toFile()))
        Files.delete(path)
        Files.createSymbolicLink(path, Files.writeString(dir.resolve("other"), "{}"))
        assertNull(HomeLibrary.gameReport(dir.toFile()))
    }
}
