package com.phoshdroid.app

import com.phoshdroid.app.SteamConnection.Step
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class SteamConnectionTest {
    private val id = "10"
    private val game = LibraryGame(id, "Lake")
    private val games = listOf(game)
    private val saved = SteamShelf(true, false, "Arcade", "ca".repeat(16), mapOf(id to game.name))
    private val closed = saved.copy(revision = "df".repeat(16))
    private val starting = closed.copy(running = true)
    private val ready = starting.copy(controlReady = true)
    private val paused = SteamDownload(id, game.name, "Paused", 20, 40)
    private val local = HomeItem("app/demo.desktop", game.name, "Steam", game = true, steam = true, steamId = id)

    @Test fun `a bootstrap ticket returns to Android once and contains no guest action`(@TempDir dir: Path) {
        val root = Files.createDirectories(dir.resolve("usr/tmp/omarchy-runtime"))
        val first = HomeLibrary.Session()
        val old = HomeLibrary.request(first)
        val session = HomeLibrary.Session()
        val ticket = HomeLibrary.request(session)
        assertFalse(HomeLibrary.completeSession(old))
        assertFalse(first.ready)
        assertFalse(HomeLibrary.completeSession(null))
        assertFalse(HomeLibrary.completeSession(SteamAction.LIBRARY))
        assertFalse(session.ready)
        assertTrue(HomeLibrary.completeSession(ticket))
        assertTrue(session.ready)
        assertFalse(HomeLibrary.completeSession(ticket))
        assertNull(HomeLibrary.consume(ticket))
        val normal = HomeLibrary.request(SteamAction.LIBRARY)
        assertFalse(HomeLibrary.completeSession(normal))
        assertEquals(SteamAction.LIBRARY, HomeLibrary.consume(normal)?.id)
        val other = HomeLibrary.request(HomeLibrary.Session())
        val selection = checkNotNull(HomeLibrary.consume(other))
        assertFalse(HomeLibrary.validId(selection.id))
        assertFalse(HomeLibrary.enqueue(dir.toFile(), selection))
        assertFalse(HomeLibrary.enqueue(dir.toFile(), selection.copy(id = SteamAction.LIBRARY)))
        assertFalse(Files.exists(root.resolve("open-home-app")))
        assertFalse(Files.exists(root.resolve("steam-control")))
    }

    @Test fun `cold launch refreshes the title and sends only one Steam startup before confirmation`(@TempDir dir: Path) {
        val files = dir.toFile()
        val runtime = Files.createDirectories(dir.resolve("usr/tmp/omarchy-runtime"))
        val state = SteamConnection()
        val attempt = checkNotNull(state.begin(game, saved, desktopRunning = false, now = 500))
        val session = checkNotNull(attempt.session)
        assertEquals(Step.CHANGED, attempt.advance(501, closed, games))
        assertTrue(HomeLibrary.completeSession(HomeLibrary.request(session)))
        assertEquals(Step.START, attempt.advance(502, closed, games))
        assertTrue(HomeLibrary.enqueue(files, SteamAction.LIBRARY))
        assertEquals("steam-library", Files.readString(runtime.resolve("open-home-app")))
        assertEquals(Step.WAIT, attempt.advance(503, closed, games))
        assertEquals(Step.WAIT, attempt.advance(1_000, starting, games))
        assertNull(SteamControl.install(starting, id))
        assertEquals(Step.READY, attempt.advance(1_500, ready, games))
        state.finish(attempt)
        assertFalse(Files.exists(runtime.resolve("steam-control")))
        val approval = checkNotNull(SteamControl.install(ready, id))
        assertTrue(approval.current(ready, games))
        assertTrue(HomeLibrary.control(files, approval))
        assertFalse(HomeLibrary.control(files, approval))
        assertTrue(Files.readString(runtime.resolve("steam-control")).endsWith(" install:$id:${ready.revision}"))
    }

    @Test fun `cancel drops the attempt and a late completion cannot clear a new one`() {
        val state = SteamConnection()
        assertNull(state.begin(game, SteamShelf(), false, 1))
        val first = checkNotNull(state.begin(game, saved, true, 1))
        assertNull(first.session)
        assertNull(state.begin(game, saved, true, 2))
        assertNull(state.begin(null, saved, true, 2))
        state.finish(first)
        assertNull(state.current)
        val next = checkNotNull(state.begin(game, saved, true, 3))
        state.finish(first)
        assertSame(next, state.current)
        assertEquals(Step.READY, next.advance(5, ready, games))
        state.finish(next)
        assertNull(state.current)
    }

    @Test fun `startup never reopens a running client or retries after timeout`() {
        val attempt = SteamConnection.Attempt(game, saved, true, 10)
        assertEquals(Step.WAIT, attempt.advance(15, starting, games))
        assertEquals(Step.STOPPED, attempt.advance(16, closed, games))
        assertEquals(Step.TIMEOUT, attempt.advance(9, ready, games))
        assertEquals(Step.TIMEOUT, attempt.advance(120_010, ready, games))
        assertEquals(Step.TIMEOUT, attempt.advance(120_011, closed, games))
    }

    @Test fun `an updater that exits before the client is ready cancels the pending review`() {
        for (target in listOf(game, null)) {
            val attempt = SteamConnection.Attempt(target, saved, true, 0)
            assertEquals(Step.START, attempt.advance(100, closed, games))
            assertEquals(Step.WAIT, attempt.advance(300, closed, games))
            assertEquals(Step.WAIT, attempt.advance(2_000, starting, games))
            assertEquals(Step.STOPPED, attempt.advance(6_000, closed, games))
            assertEquals(Step.STOPPED, attempt.advance(8_000, closed, games))
            assertNull(SteamControl.install(closed, id))
        }
    }

    @Test fun `startup rejects a stale profile or a title already installed or in the queue`() {
        fun step(new: SteamShelf, rows: List<LibraryGame> = games) =
            SteamConnection.Attempt(game, saved, true, 0).advance(100, new, rows)
        for (changed in listOf(saved, ready.copy(managed = false), ready.copy(profile = null),
            ready.copy(profile = "New"), ready.copy(titles = emptyMap()), ready.copy(revision = null),
            ready.copy(titles = mapOf(id to "Another title")), ready.copy(revision = saved.revision),
            ready.copy(downloads = mapOf(id to paused)), ready.copy(previous = setOf(id)),
            ready.copy(setup = mapOf(id to SteamSetup(InstallStep.PREPARING))))) {
            assertEquals(Step.CHANGED, step(changed))
        }
        assertEquals(Step.CHANGED, step(ready, emptyList()))
        assertEquals(Step.CHANGED, step(ready, listOf(game.copy(installed = local))))
        assertEquals(Step.CHANGED, step(ready, listOf(game.copy(transfer = paused))))
        assertEquals(Step.CHANGED, step(ready, listOf(game.copy(setup = SteamSetup(InstallStep.REQUESTED)))))
    }

    @Test fun `an open confirmation cannot follow a revision change or an install`() {
        val approval = checkNotNull(SteamControl.install(ready, id))
        for (stale in listOf(starting, ready.copy(managed = false), ready.copy(running = false),
            ready.copy(revision = saved.revision), ready.copy(profile = "Other"),
            ready.copy(downloads = mapOf(id to paused)), ready.copy(titles = emptyMap()))) {
            assertFalse(approval.current(stale, games))
        }
        assertFalse(approval.current(ready, listOf(game.copy(installed = local))))
        assertFalse(approval.current(ready, listOf(game.copy(setup = SteamSetup(InstallStep.REQUESTED)))))
        assertFalse(approval.current(ready, emptyList()))
        assertTrue(approval.current(ready, games))
    }

    @Test fun `Downloads can connect without requesting an install or changing queue state`() {
        val attempt = SteamConnection.Attempt(null, closed, true, 0)
        assertEquals(Step.START, attempt.advance(1, closed, emptyList()))
        assertEquals(Step.WAIT, attempt.advance(2, starting, emptyList()))
        assertEquals(Step.READY, attempt.advance(3, ready, emptyList()))
        val pause = SteamControl.pause()
        val downloading = paused.copy(phase = "Downloading")
        val live = ready.copy(downloads = mapOf(id to downloading))
        fun row(shelf: SteamShelf) = shelf.games(emptyList(), emptySet()).single()
        assertTrue(pause.current(live, listOf(row(live))))
        assertEquals(true, pause.delivered("""{"tag":"${pause.wire.substringBefore(' ')}","sent":true}"""))
        assertEquals(downloading, row(live).transfer)
        val stopped = ready.copy(downloads = mapOf(id to paused))
        assertEquals(paused, row(stopped).transfer)
        assertTrue(SteamControl.resume().current(stopped, listOf(row(stopped))))
        assertEquals(paused, row(stopped).transfer)
        assertEquals(downloading, row(live).transfer)
        assertEquals(local, ready.games(listOf(local), emptySet()).single().installed)
    }

    @Test fun `old or malformed reports cannot enable controls`() {
        fun parse(flag: String, running: Boolean = true) =
            SteamShelf.parse("""{"version":1,"managed":true,"running":$running$flag}""") { null }
        assertFalse(parse("").controlReady)
        assertFalse(parse(""","controlReady":true""", false).controlReady)
        for (bad in listOf("false", "1", "null", "{}", "\"true\"")) {
            val shelf = parse(""","controlReady":$bad""")
            assertFalse(shelf.controlReady)
            assertFalse(SteamControl.pause().current(shelf, emptyList()))
        }
        assertTrue(parse(""","controlReady":true""").controlReady)
    }

    @Test fun `a title refresh must finish before polling can proceed`(@TempDir dir: Path) {
        val runtime = Files.createDirectories(dir.resolve("usr/tmp/omarchy-runtime"))
        assertTrue(HomeLibrary.requestSteam(dir.toFile(), true))
        Files.delete(runtime.resolve("refresh-steam-shelf"))
        assertTrue(HomeLibrary.steamPending(dir.toFile()))
        Files.delete(runtime.resolve("refresh-steam-titles"))
        assertFalse(HomeLibrary.steamPending(dir.toFile()))
    }
}
