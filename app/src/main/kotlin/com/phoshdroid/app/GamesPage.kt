package com.phoshdroid.app

/** Saved games are local Store bookmarks. Library queries must never hide transfers. */
internal enum class GamesPage(val label: String) {
    LIBRARY("Library"), STORE("Store"), DOWNLOADS("Downloads"), SAVED("Saved");

    val shelf get() = this == LIBRARY || this == DOWNLOADS
    val selectedTab get() = if (this == SAVED) STORE else this

    fun rows(games: List<LibraryGame>, search: String, installed: Boolean): List<LibraryGame> {
        if (this == DOWNLOADS) return games.filter { it.inQueue }
        if (this != LIBRARY) return emptyList()
        val term = search.trim()
        return games.filter { (!installed || it.installed != null) && it.name.contains(term, true) }
            .sortedBy { if (it.installed != null) 0 else if (it.inQueue) 1 else 2 }
    }

    companion object {
        val tabs = listOf(LIBRARY, STORE, DOWNLOADS)

        fun start(saved: Boolean, library: Boolean, downloads: Boolean) = when {
            downloads -> DOWNLOADS
            library -> LIBRARY
            saved -> SAVED
            else -> STORE
        }
    }
}

/** The Store can suggest a title, but only a current profile row can offer a native download. */
internal enum class GameAction { PLAY, DOWNLOAD, QUEUE, REVIEW, NONE }

internal fun LibraryGame.action(client: Boolean, shelf: SteamShelf, games: List<LibraryGame>) = when {
    inQueue -> GameAction.QUEUE
    installed?.steamId == id -> GameAction.PLAY
    !client || setup != null -> GameAction.NONE
    shelf.titles[id] == name && shelf.canInstall(id, games) -> GameAction.DOWNLOAD
    id !in shelf.titles && games.none { it.id == id } -> GameAction.REVIEW
    else -> GameAction.NONE
}

/** Reserve a separate detail column on an unfolded device. */
internal fun storeColumns(width: Int, detail: Boolean, short: Boolean): Int {
    val available = if (detail) (width - 36) / 2 else width - 24
    return (available / if (short) 152 else 166).coerceIn(1, 5).let {
        if (available >= 288) it.coerceAtLeast(2) else it
    }
}
