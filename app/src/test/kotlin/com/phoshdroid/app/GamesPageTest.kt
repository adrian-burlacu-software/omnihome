package com.phoshdroid.app

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class GamesPageTest {
    private val ready = LibraryGame("10", "Night Run", installed = HomeItem(
        "app/omdroid-steam-10.desktop", "Night Run", "Steam", game = true, steam = true, steamId = "10"))
    private val queue = LibraryGame("11", "Sea", transfer = SteamDownload("11", "Sea", "Paused", 2, 10))
    private val available = LibraryGame("12", "Puzzle")
    private val pending = LibraryGame("13", "Cards", setup = SteamSetup(InstallStep.REQUESTED))
    private val rows = listOf(queue, pending, available, ready)
    private val shelf = SteamShelf(true, profile = "Demo", revision = "af".repeat(16),
        titles = mapOf("10" to ready.name, "12" to available.name))

    @Test fun `Games has three destinations and old library downloads and saved shortcuts keep working`() {
        assertEquals(listOf(GamesPage.LIBRARY, GamesPage.STORE, GamesPage.DOWNLOADS), GamesPage.tabs)
        assertEquals(GamesPage.LIBRARY, GamesPage.start(false, true, false))
        assertEquals(GamesPage.DOWNLOADS, GamesPage.start(false, true, true))
        assertEquals(GamesPage.DOWNLOADS, GamesPage.start(false, false, true))
        assertEquals(GamesPage.STORE, GamesPage.start(false, false, false))
        assertEquals(GamesPage.SAVED, GamesPage.start(true, false, false))
        assertEquals(GamesPage.STORE, GamesPage.SAVED.selectedTab)
    }

    @Test fun `store adapts to a narrow phone landscape and the open details pane`() {
        assertEquals(1, storeColumns(280, false, false))
        assertEquals(2, storeColumns(320, false, false))
        assertEquals(2, storeColumns(360, false, false))
        assertEquals(4, storeColumns(690, false, true))
        assertEquals(4, storeColumns(800, false, false))
        assertEquals(2, storeColumns(800, true, false))
        assertEquals(5, storeColumns(1600, false, false))
    }

    @Test fun `library puts ready games first and searches locally without changing the queue`() {
        assertEquals(listOf(ready, queue, pending, available), GamesPage.LIBRARY.rows(rows, "", false))
        assertEquals(listOf(ready), GamesPage.LIBRARY.rows(rows, "", true))
        assertEquals(listOf(available), GamesPage.LIBRARY.rows(rows, "  PUZZ ", false))
        assertTrue(GamesPage.LIBRARY.rows(rows, "puzz", true).isEmpty())
        assertEquals(listOf(queue, pending), GamesPage.DOWNLOADS.rows(rows, "puzz", true))
        assertTrue(GamesPage.STORE.rows(rows, "", false).isEmpty())
    }

    @Test fun `only a current profile match gets the Android download button`() {
        assertEquals(GameAction.DOWNLOAD, available.action(true, shelf, rows))
        assertEquals(GameAction.NONE, available.action(false, shelf, rows))
        assertEquals(GameAction.NONE, available.action(true, shelf.copy(revision = null), rows))
        assertEquals(GameAction.NONE, available.copy(name = "Changed").action(true, shelf, rows))
        assertEquals(GameAction.NONE, available.action(true, shelf, rows - available))
        assertEquals(GameAction.NONE, available.action(true, shelf.copy(previous = setOf("12")), rows))
        assertEquals(GameAction.REVIEW, LibraryGame("99", ready.name).action(true, shelf, rows))
    }

    @Test fun `play requires a matching installed id and an update takes precedence over an old shortcut`() {
        assertEquals(GameAction.PLAY, ready.action(true, shelf, rows))
        assertEquals(GameAction.PLAY, ready.action(false, shelf, rows))
        assertEquals(GameAction.NONE, ready.copy(installed = ready.installed!!.copy(steamId = "12")).action(true, shelf, rows))
        assertEquals(GameAction.QUEUE, queue.action(true, shelf, rows))
        assertEquals(GameAction.QUEUE, pending.action(true, shelf, rows))
        val updating = ready.copy(transfer = SteamDownload(ready.id, ready.name, "Verifying", 1, 1))
        assertEquals(GameAction.QUEUE, updating.action(true, shelf, rows))
    }
}
