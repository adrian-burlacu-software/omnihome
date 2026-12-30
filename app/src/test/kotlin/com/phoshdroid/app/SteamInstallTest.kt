package com.phoshdroid.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class SteamInstallTest {
    private val id = "311560"
    private val revision = "42".repeat(16)
    private val game = HomeItem("app/test.desktop", "Local", "Steam", game = true, steam = true, steamId = id)

    private fun state() = JSONObject().put("version", 1).put("managed", true).put("running", true)
        .put("profile", "Example").put("revision", revision)
    private fun event(phase: String = "stalled", tool: String = "standard", gameId: String = id) =
        JSONObject().put("id", gameId).put("phase", phase).put("tool", tool)
    private fun read(state: JSONObject) = SteamShelf.parse(state.toString()) {
        """{"revision":"$revision","games":{"$id":"Example game"}}"""
    }

    @Test fun `a request is never a verified transfer and expires without another launch`() {
        val requests = SteamRequests()
        requests.record(id, 10)
        val shelf = read(state())
        fun row(t: Long) = shelf.games(emptyList(), emptySet(), requests.pending(t, shelf, emptyList())).single()
        assertTrue(row(11).inQueue)
        assertNull(row(11).transfer)
        assertNull(row(11).installed)
        assertEquals(InstallStep.REQUESTED, row(90_009).setup?.step)
        assertEquals(InstallStep.UNCONFIRMED, row(90_010).setup?.step)
        assertFalse(row(900_010).inQueue)
        requests.record(id, 900_011)
        requests.dismiss(id)
        assertNull(row(900_012).setup)
    }

    @Test fun `only a valid running setup can replace the request`() {
        val requests = SteamRequests()
        requests.record(id, 0)
        val data = state().put("setup", JSONArray().put(event()))
        val shelf = read(data)
        assertTrue(requests.pending(10, shelf, emptyList()).isEmpty())
        val row = shelf.games(emptyList(), emptySet()).single()
        assertEquals(SteamSetup(InstallStep.STALLED, "standard"), row.setup)
        assertTrue(row.inQueue)
        assertNull(row.transfer)
        assertNull(row.installed)
        assertEquals(game, shelf.games(listOf(game), emptySet()).single().installed)
        assertTrue(shelf.games(listOf(game), setOf(game.key)).isEmpty())
        assertTrue(read(data.put("running", false)).setup.isEmpty())
    }

    @Test fun `confirmed transfers supersede every hint and clear pending taps`() {
        val record = event("paused").put("name", "Active game").put("done", 10).put("total", 25)
        val shelf = read(state().put("downloads", JSONArray().put(record))
            .put("setup", JSONArray().put(event())).put("previous", JSONArray().put(id)))
        val requests = SteamRequests()
        requests.record(id, 100)
        assertTrue(requests.pending(101, shelf, emptyList()).isEmpty())
        assertTrue(shelf.setup.isEmpty() && shelf.previous.isEmpty())
        val row = shelf.games(listOf(game), emptySet()).single()
        assertEquals("Paused", row.transfer?.phase)
        assertEquals(40, row.transfer?.percent)
        assertNull(row.installed)
        assertNull(row.setup)
        requests.record(id, 102)
        assertTrue(requests.pending(103, SteamShelf(), listOf(game)).isEmpty())
    }

    @Test fun `previous sessions offer a compatibility hint only for a matching title`() {
        val data = state().put("previous", JSONArray().put(id).put("321").put("004"))
        val shelf = read(data)
        assertEquals(setOf(id), shelf.previous)
        val row = shelf.games(emptyList(), emptySet()).single()
        assertFalse(row.inQueue)
        assertEquals(InstallStep.PREVIOUS, row.setup?.step)
        assertNull(shelf.games(listOf(game), emptySet()).single().setup)
        assertTrue(read(data.put("profile", "")).previous.isEmpty())
        assertTrue(read(data.put("profile", "New").put("revision", "0".repeat(32))).previous.isEmpty())
    }

    @Test fun `unknown setup records and noncanonical IDs are ignored`() {
        val events = JSONArray().put(event("complete")).put(event(tool = "custom"))
            .put(event(gameId = "0")).put(event(gameId = "01")).put(event(gameId = "4294967296"))
            .put(event(gameId = "1;open")).put(event(gameId = "１")).put("bad")
        val shelf = read(state().put("setup", events).put("ge", "run"))
        assertTrue(shelf.setup.isEmpty())
        assertNull(shelf.ge)
        val valid = state().put("setup", JSONArray().put(event("preparing", "arm64")))
        assertEquals(SteamSetup(InstallStep.PREPARING, "arm64"), read(valid).setup[id])
        assertTrue(read(valid.put("managed", false)).setup.isEmpty())
        for (step in ProtonSetup.entries) assertEquals(step, read(state().put("ge", step.wire)).ge)
    }

    @Test fun `properties and setup use only single-use fixed actions`(@TempDir dir: Path) {
        val target = Files.createDirectories(dir.resolve("usr/tmp/omarchy-runtime")).resolve("open-home-app")
        for (key in listOf(SteamAction.SETUP_GE, SteamAction.properties(id), SteamAction.properties("4294967295"))) {
            assertNull(SteamAction.installId(key))
            val ticket = HomeLibrary.request(key)
            assertTrue(HomeLibrary.enqueue(dir.toFile(), checkNotNull(HomeLibrary.consume(ticket))))
            assertNull(HomeLibrary.consume(ticket))
            assertFalse(HomeLibrary.enqueue(dir.toFile(), SteamAction.SETUP_GE))
            assertEquals(key, Files.readString(target))
            Files.delete(target)
        }
        for (key in listOf("steam-properties:01", "steam-properties:1\n", "steam-properties:4294967296",
            "steam-setup-ge:1", "steam://gameproperties/1", "steam-properties:1/other", "steam-setup-ge ")) {
            assertFalse(SteamAction.valid(key))
            assertFalse(HomeLibrary.enqueue(dir.toFile(), key))
        }
        assertEquals(id, SteamAction.installId(SteamAction.install(id)))
    }
}
