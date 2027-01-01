package com.phoshdroid.app

import org.json.JSONObject
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class SteamControlTest {
    private val revision = "ab".repeat(16)
    private val shelf = SteamShelf(true, true, "Demo", revision, mapOf("292030" to "Sample"), controlReady = true)
    private val row = """{"id":"292030","name":"Sample","phase":"downloading","done":846000000,
        "total":65360000000,"growthBps":21500000,"observedAt":300}"""
    private val status = """{"version":1,"managed":true,"running":true,
        "rateKbps":214000,"rateAt":250,"downloads":[$row]}"""

    @Test fun `growth and client speed leave a stale game checkpoint intact`() {
        val live = SteamShelf.parse(status) { null }
        val game = live.games(emptyList(), emptySet()).single()
        val sample = checkNotNull(game.transfer)
        assertEquals("1%  ·  846 MB / 65.4 GB", sample.progress)
        assertEquals("Files growing · 21 MB/s", sample.activity(true, 315))
        assertEquals("Steam · 214.0 Mbps · 65s ago", live.speed(true, 315))
        assertNull(game.installed)
        assertNull(sample.activity(false, 315))
        assertNull(live.speed(false, 315))
        assertNull(sample.activity(true, 321))
        assertNull(live.speed(true, 341))
        assertNull(sample.activity(true, 299))
        assertNull(live.speed(true, 249))
    }

    @Test fun `downloads are visible before paused games regardless of title`() {
        val model = SteamShelf.parse(status) { null }
        val paused = SteamDownload("1", "A", "Paused", 1000, 2000)
        val sorted = model.copy(downloads = model.downloads + ("1" to paused)).games(emptyList(), emptySet())
        assertEquals(listOf("292030", "1"), sorted.map { it.id })
    }

    @Test fun `old or malformed samples cannot imply a running transfer`() {
        for (bad in listOf("-1", "0", "\"214000\"", "true", "0.1", "{}", "null")) {
            val model = SteamShelf.parse(status.replace("214000", bad).replace("21500000", bad)) { null }
            assertNull(model.rate)
            assertNull(model.downloads.values.single().growth)
        }
        val closed = SteamShelf.parse(status.replace("\"running\":true", "\"running\":false")) { null }
        assertNull(closed.rate)
        assertNull(closed.downloads.values.single().growth)
        val paused = SteamShelf.parse(status.replace("downloading", "paused")) { null }
        assertNull(paused.downloads.values.single().growth)
    }

    @Test fun `native install only targets a current profile game`() {
        val request = checkNotNull(SteamControl.install(shelf, "292030"))
        assertTrue(request.wire.endsWith(" install:292030:$revision"))
        assertFalse(HomeLibrary.validId(request.wire))
        for (bad in listOf(shelf.copy(managed = false), shelf.copy(running = false),
            shelf.copy(titles = emptyMap()), shelf.copy(revision = null), shelf.copy(revision = revision + "x"),
            shelf.copy(setup = mapOf("292030" to SteamSetup(InstallStep.PREPARING))),
            shelf.copy(downloads = mapOf("292030" to SteamDownload("292030", "Test", "Paused", 0, 0))))) {
            assertNull(SteamControl.install(bad, "292030"))
        }
        for (bad in listOf("0", "4294967296", "292030 ", "01", "1\n", "1;id", "1/2"))
            assertNull(SteamControl.install(shelf.copy(titles = mapOf(bad to "Test")), bad))
    }

    @Test fun `exit for Play needs a managed ready client without transfers or pending setup`(@TempDir dir: Path) {
        val files = dir.toFile()
        val stamp = Files.createDirectories(dir.resolve("usr/tmp/omarchy-runtime")).resolve(".omdroid-steam-instance")
        assertNull(HomeLibrary.steamInstance(files))
        Files.writeString(stamp, revision)
        val action = checkNotNull(SteamControl.exitForPlay(HomeLibrary.steamInstance(files), shelf))
        assertTrue(action.wire.endsWith(" exit:$revision"))
        assertFalse(HomeLibrary.validId(action.wire))
        for (bad in listOf(shelf.copy(running = false), shelf.copy(controlReady = false), shelf.copy(managed = false),
            shelf.copy(setup = mapOf("7" to SteamSetup(InstallStep.PREPARING))),
            shelf.copy(downloads = mapOf("7" to SteamDownload("7", "Other", "Downloading", 1, 9))))) {
            assertNull(SteamControl.exitForPlay(revision, bad))
        }
        for (stampValue in listOf(null, "", "01", revision + "\n", "f".repeat(31) + ";"))
            assertNull(SteamControl.exitForPlay(stampValue, shelf))
        Files.delete(stamp)
        Files.createSymbolicLink(stamp, Files.writeString(dir.resolve("stale"), revision))
        assertNull(HomeLibrary.steamInstance(files))
    }

    @Test fun `one control at a time with matching receipt only`(@TempDir dir: Path) {
        val root = dir.toFile()
        val pause = SteamControl.pause()
        val resume = SteamControl.resume()
        assertFalse(HomeLibrary.control(root, pause))
        val runtime = Files.createDirectories(dir.resolve("usr/tmp/omarchy-runtime"))
        assertTrue(HomeLibrary.control(root, pause))
        assertFalse(HomeLibrary.control(root, resume))
        val marker = runtime.resolve("steam-control")
        val wire = Files.readString(marker)
        assertEquals(pause.wire, wire)
        assertTrue(wire.matches(Regex("[0-9a-f]{32} pause")))
        assertFalse(Files.exists(runtime.resolve("open-home-app")))
        val reply = runtime.resolve("steam-control-result")
        val tag = wire.substringBefore(' ')
        Files.writeString(reply, """{"tag":"$tag","sent":true}""")
        assertEquals(true, pause.delivered(HomeLibrary.receipt(root)))
        assertNull(resume.delivered(HomeLibrary.receipt(root)))
        assertNull(pause.delivered("""{"tag":"$tag","sent":"true"}"""))
        assertNull(pause.delivered("error"))
        Files.delete(marker)
        assertTrue(HomeLibrary.control(root, resume))
        assertTrue(Files.readString(marker).endsWith(" resume"))
        Files.delete(reply)
        Files.createSymbolicLink(reply, marker)
        assertNull(HomeLibrary.receipt(root))
    }

    @Test fun `Steam disk usage is display only and requires a matching installed Steam game`() {
        val row = JSONObject("""{"id":"omdroid-steam-292030.desktop","name":"Game",
            "steamId":"292030","game":true,"steam":true,"steamBytes":69810855672}""")
        assertEquals(69810855672L, homeCatalogItem(row)?.steamBytes)
        assertNull(homeCatalogItem(row.put("steamId", "1"))?.steamBytes)
        assertNull(homeCatalogItem(row.put("steamId", "292030").put("steamBytes", -1))?.steamBytes)
    }
}
