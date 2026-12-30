package com.phoshdroid.app

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class SteamShelfTest {
    private val revision = "af".repeat(16)
    private val checkpoint = """{"id":"20","name":"Sunset","phase":"downloading","done":3000000000,"total":12000000000}"""
    private val state = """{"version":1,"managed":true,"running":true,"profile":"Arcade","revision":"$revision","downloads":[$checkpoint]}"""
    private val names = """{"revision":"$revision","games":{"20":"Sunset","10":"Rally","30":"Orbit"}}"""
    private val local = HomeItem("app/simple.desktop", "Rally", "Steam", game = true, steam = true, steamId = "10")

    @Test fun `the pin launches the internal native library and has no guest command`() {
        val item = HomeGames.library
        assertEquals(HomeRoute.STORE, item.route)
        assertEquals(listOf(item), HomeLibrary.filter(listOf(item), Shelf.GAMES, "library"))
        assertEquals(item, HomeLibrary.pinned(listOf(item), listOf(item.key)).single())
        assertFalse(HomeLibrary.validId(item.key))
    }

    @Test fun `guest pages and installs require canonical tickets and no URLs`(@TempDir dir: Path) {
        val runtime = Files.createDirectories(dir.resolve("usr/tmp/omarchy-runtime"))
        for (id in listOf(SteamAction.LIBRARY, SteamAction.DOWNLOADS, SteamAction.install("4294967295"))) {
            val tag = HomeLibrary.request(id)
            val selection = checkNotNull(HomeLibrary.consume(tag))
            assertNull(HomeLibrary.consume(tag))
            assertNull(selection.game)
            assertTrue(HomeLibrary.enqueue(dir.toFile(), selection))
            assertEquals(id, Files.readString(runtime.resolve("open-home-app")))
            Files.delete(runtime.resolve("open-home-app"))
        }
        for (bad in listOf("steam-library ", "steam-downloads\n", "steam://install/1", "steam-install:01",
            "steam-install:0", "steam-install:1;id", "steam-install:4294967296", "steam-install:１")) {
            assertThrows(IllegalArgumentException::class.java) { HomeLibrary.request(bad) }
        }
    }

    @Test fun `local installs win over cached titles and progress suppresses stale play`() {
        val shelf = SteamShelf.parse(state) { names }
        val list = shelf.games(listOf(local, local.copy(key = "app/other.desktop", steamId = "20")), emptySet())
        assertEquals(listOf("20", "10", "30"), list.map { it.id })
        assertEquals("25%  ·  3.0 GB / 12.0 GB", list[0].transfer?.progress)
        assertNull(list[0].installed)
        assertEquals(local, list[1].installed)
        assertNull(list[2].installed)
        assertTrue(shelf.games(listOf(local), setOf(local.key, "app/omdroid-steam-30.desktop",
            "app/omdroid-steam-20.desktop")).isEmpty())
    }

    @Test fun `no other account or previous revision leaks into the current list`() {
        val first = SteamShelf.parse(state) { names }
        assertEquals("Arcade", first.profile)
        val changed = state.replace(revision, "0".repeat(32))
        assertTrue(SteamShelf.parse(changed, first) { names }.titles.isEmpty())
        assertTrue(SteamShelf.parse(state.replace("Arcade", "New"), first) { null }.titles.isEmpty())
        assertTrue(SteamShelf.parse(state.replace("Arcade", ""), first) { names }.titles.isEmpty())
        assertTrue(SteamShelf.parse(null, first) { names }.titles.isEmpty())
        val same = SteamShelf.parse(state.replace("downloading", "paused"), first) { error("should use cache") }
        assertSame(first.titles, same.titles)
        assertEquals("Paused", same.downloads["20"]?.phase)
    }

    @Test fun `malformed records and unknown phases cannot be actions`() {
        for (bad in listOf(state.replace("downloading", "running"), state.replace("20\"", "00\""),
                state.replace("3000000000", "-10"), state.replace("Sunset", "Sun\u202e set"))) {
            assertTrue(SteamShelf.parse(bad) { names }.downloads.isEmpty())
        }
        assertTrue(SteamShelf.parse(state.replace("\"managed\":true", "\"managed\":false")) { names }.titles.isEmpty())
        assertEquals(setOf("30"), SteamShelf.parse(state) {
            names.replace("\"10\"", "\"1/0\"").replace("Sunset", "Sun\u202e set")
        }.titles.keys)
        assertNull(SteamDownload("20", "Sunset", "Verifying", 0, 0).progress)
    }

    @Test fun `snapshots and signals remain confined to the regular runtime files`(@TempDir dir: Path) {
        val root = dir.toFile()
        assertFalse(HomeLibrary.requestSteam(root, true))
        val runtime = Files.createDirectories(dir.resolve("usr/tmp/omarchy-runtime"))
        assertTrue(HomeLibrary.requestSteam(root, true))
        assertTrue(HomeLibrary.steamPending(root))
        assertTrue(Files.isRegularFile(runtime.resolve("refresh-steam-titles")))
        val status = Files.writeString(runtime.resolve("steam-shelf.json"), state)
        val titles = Files.writeString(runtime.resolve("steam-titles.json"), names)
        assertEquals(3, SteamShelf.read(root).titles.size)
        Files.delete(titles)
        Files.createSymbolicLink(titles, Files.writeString(dir.resolve("outside"), names))
        assertTrue(SteamShelf.read(root).titles.isEmpty())
        Files.write(status, ByteArray(384 * 1024 + 1))
        assertFalse(SteamShelf.read(root).managed)
    }
}
