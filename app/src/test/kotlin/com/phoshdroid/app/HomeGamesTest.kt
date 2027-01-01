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

    @Test fun `Games uses Android and leaves local apps accessible without a streaming shortcut`() {
        val games = HomeLibrary.dock.last()
        assertEquals(HomeRoute.GAMES, games.route)
        assertTrue(games in HomeLibrary.filter(listOf(games), Shelf.PHONE, "games"))
        assertFalse(games in HomeLibrary.filter(listOf(games), Shelf.LINUX, "games"))
        assertFalse(HomeGames.androidGame("com.valvesoftware.steamlink", true))
        assertTrue(HomeGames.androidGame("com.android.example", true))
        assertFalse(HomeGames.androidGame("com.android.example", false))
        val android = HomeItem("android/0/arcade", "Arcade", "Android", game = true)
        val steam = HomeItem("app/title.desktop", "Local", "Steam", game = true, steam = true, steamId = "5")
        val entries = listOf(games, HomeGames.client, HomeGames.library, HomeGames.store, HomeGames.powder,
            HomeLibrary.vectorRun, android, steam)
        assertEquals(listOf(HomeGames.powder, HomeLibrary.vectorRun, android), entries.filter(HomeGames::otherGame))
        assertTrue(HomeLibrary.filter(entries, Shelf.ALL, "stream").isEmpty())
        assertEquals(HomeRoute.POWDER, HomeLibrary.pinned(entries, listOf(HomeGames.powder.key)).single().route)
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
