package com.phoshdroid.app

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.UUID

internal enum class Shelf(val title: String) { ALL("All"), PHONE("Android"), LINUX("Linux"), GAMES("Games") }

internal enum class HomeRoute { RESULT, ANDROID, WINDOW, WEB, CONFIRM_DESKTOP, DESKTOP, TERMINAL, AGENT, GAMES, STREAM, STORE, STEAM_CLIENT, POWDER }

internal data class HomeItem(
    val key: String,
    val name: String,
    val source: String,
    val game: Boolean = false,
    // A fast-path hint from the guest, never permission to open the desktop.
    val window: Boolean = false,
    val steam: Boolean = false,
    val steamId: String? = null,
    val steamBytes: Long? = null,
) {
    val android get() = key.startsWith("android/")
    private val desktop get() = key == "desktop"
    val launcherName get() = if (desktop) "Omarchy Desktop" else name
    val desktopFallbackId get() = key.removePrefix("app/")
    val desktopId get() = if (key == "app/vector-run") "vector-run.desktop" else desktopFallbackId
    val route get() = when {
        key.startsWith('@') -> HomeRoute.RESULT
        android -> HomeRoute.ANDROID
        desktop -> HomeRoute.DESKTOP
        key == HomeGames.client.key -> HomeRoute.STEAM_CLIENT
        key == "steam-store" || key == HomeGames.library.key -> HomeRoute.STORE
        key == "steam-link" -> HomeRoute.STREAM
        key == "app/steam-1148350-auto" -> HomeRoute.POWDER
        key == "terminal" -> HomeRoute.TERMINAL
        key == "agent" -> HomeRoute.AGENT
        key == "games" -> HomeRoute.GAMES
        HomeWebApps.supports(desktopId) -> HomeRoute.WEB
        steam -> HomeRoute.CONFIRM_DESKTOP
        else -> HomeRoute.WINDOW
    }

    fun matches(shelf: Shelf, words: List<String>): Boolean {
        // HomeCatalog filters our own package. Show the built-in Desktop tile
        // on both shelves so its Android launcher entry never appears twice.
        val include = when (shelf) {
            Shelf.ALL -> true
            Shelf.PHONE -> android || desktop || route == HomeRoute.STORE
            Shelf.LINUX -> !android && route != HomeRoute.STREAM && route != HomeRoute.STORE
            Shelf.GAMES -> game
        }
        val tags = "$name $launcherName $source " +
            (if (android || desktop || route == HomeRoute.STORE) "Android " else "") + (if (!android && route != HomeRoute.STREAM && route != HomeRoute.STORE) "Linux Omarchy" else "") +
            (if (game) " games" else "") + (if (route == HomeRoute.WINDOW || route == HomeRoute.WEB) " standalone" else "") +
            (if (desktopId == "chromium.desktop") " chromium" else "")
        return include && words.all { tags.contains(it, ignoreCase = true) }
    }
}

internal object HomeLibrary {
    const val LIMIT = 2 * 1024 * 1024
    val dock = listOf(
        HomeItem("desktop", "Desktop", "Omarchy X11"),
        HomeItem("terminal", "Terminal", "Linux"),
        HomeItem("agent", "Agent", "Omarchy"),
        HomeItem("games", "Games", "Linux library", game = true),
    )
    val vectorRun = HomeItem("app/vector-run", "Vector Run", "Linux game", game = true)

    fun filter(items: List<HomeItem>, shelf: Shelf, query: String): List<HomeItem> {
        // In command mode an app label, including a user alias, cannot take precedence.
        if (shelf == Shelf.ALL && query.trimStart().startsWith('>')) return emptyList()
        val words = query.trim().split(Regex("\\s+"))
        val prefix = words.joinToString(" ")
        return items.filter { it.matches(shelf, words) }.sortedWith(
            compareBy<HomeItem> { !it.name.startsWith(prefix, true) && !it.launcherName.startsWith(prefix, true) }
                .thenBy { shelf == Shelf.LINUX && prefix.isEmpty() && !it.window }
                .thenBy { it.name.lowercase() }.thenBy { it.key }
        )
    }

    fun pinned(items: List<HomeItem>, pins: List<String>?): List<HomeItem> {
        val index = items.associateBy { it.key }
        if (pins != null) return pins.distinct().mapNotNull(index::get).take(4)
        val android = items.filter { it.android }.toMutableList()
        fun phone(vararg names: String): HomeItem? {
            val pick = names.firstNotNullOfOrNull { name ->
                android.firstOrNull { it.name.equals(name, true) || it.key.contains(".$name", true) }
            } ?: android.firstOrNull()
            android.remove(pick)
            return pick
        }
        return listOfNotNull(phone("phone", "dialer", "contacts"), index["app/folio.desktop"],
            phone("camera", "gallery", "photos"), index["app/omawrite.desktop"] ?: index["app/omacalc.desktop"])
    }

    private val idPattern = Regex("[A-Za-z0-9_+.-]{1,180}\\.desktop")
    fun validId(id: String) = id == "vector-run" || id == HomeGames.STEAM_CLIENT_ID || SteamAction.valid(id) || idPattern.matches(id) ||
        GameRenderer.entries.any { it.id == id }
    // A session-only ticket lets the caller resume after the normal desktop bootstrap.
    // No game, control or executable ID is attached to this ticket.
    class Session {
        var ready = false
            internal set
    }
    data class Selection(val id: String, val game: DirectGame? = null, val session: Session? = null)
    private var ticket: Pair<String, Selection>? = null

    // The desktop bootstrap is exported. It may redeem a single Home tap, never accept a command or ID.
    @Synchronized fun request(id: String): String {
        require(validId(id))
        return issue(Selection(id))
    }

    @Synchronized fun request(game: DirectGame): String = issue(Selection(game.request, game))

    @Synchronized fun request(session: Session): String = issue(Selection("", session = session))

    @Synchronized fun completeSession(token: String?): Boolean {
        if (ticket?.second?.session == null) return false
        val session = consume(token)?.session ?: return false
        session.ready = true
        return true
    }

    private fun issue(selection: Selection): String {
        val token = UUID.randomUUID().toString()
        ticket = token to selection
        return token
    }

    @Synchronized fun consume(token: String?): Selection? {
        val (expected, selection) = ticket ?: return null
        if (token != expected) return null
        ticket = null
        return selection
    }

    private fun runtime(files: File): File? {
        var dir = files
        for (part in listOf("usr", "tmp", "omarchy-runtime")) {
            dir = File(dir, part)
            if (!Files.isDirectory(dir.toPath(), NOFOLLOW_LINKS)) return null
        }
        return dir
    }

    fun enqueue(files: File, id: String) = enqueue(files, Selection(id))

    fun enqueue(files: File, selection: Selection): Boolean {
        if (selection.session != null) return false
        val id = selection.id
        if (selection.game != null) {
            if (id != selection.game.request) return false
        } else if (!validId(id)) return false
        return publish(files, "open-home-app", id)
    }

    fun control(files: File, request: SteamControl) = publish(files, "steam-control", request.wire)
    fun steamInstance(files: File) = readRuntime(files, ".omdroid-steam-instance", 32)
    fun receipt(files: File) = readRuntime(files, "steam-control-result", 128)

    @Synchronized private fun publish(files: File, name: String, id: String): Boolean {
        return runCatching {
            val dir = runtime(files)?.toPath() ?: return false
            val target = dir.resolve(name)
            if (Files.exists(target, NOFOLLOW_LINKS)) return false
            val temp = Files.createTempFile(dir, ".home-", ".tmp")
            try {
                Files.write(temp, id.toByteArray(), NOFOLLOW_LINKS)
                Files.move(temp, target, ATOMIC_MOVE)
            } finally {
                Files.deleteIfExists(temp)
            }
            true
        }.getOrDefault(false)
    }

    private fun signal(files: File, name: String): Boolean = runCatching {
        val marker = File(runtime(files) ?: return false, name)
        marker.createNewFile() || Files.isRegularFile(marker.toPath(), NOFOLLOW_LINKS)
    }.getOrDefault(false)

    fun requestSteam(files: File, titles: Boolean): Boolean =
        (!titles || signal(files, "refresh-steam-titles")) && signal(files, "refresh-steam-shelf")

    fun steamPending(files: File) = runtime(files)?.let {
        Files.isRegularFile(it.toPath().resolve("refresh-steam-shelf"), NOFOLLOW_LINKS) ||
            Files.isRegularFile(it.toPath().resolve("refresh-steam-titles"), NOFOLLOW_LINKS)
    } == true

    fun steamStatus(files: File) = readRuntime(files, "steam-shelf.json", 384 * 1024)
    fun steamTitles(files: File) = readRuntime(files, "steam-titles.json", 9 * 1024 * 1024)

    fun refreshGames(files: File) = signal(files, "refresh-home-games")
    fun refreshPending(files: File) = runtime(files)?.let {
        Files.isRegularFile(it.toPath().resolve("refresh-home-games"), NOFOLLOW_LINKS)
    } == true

    fun directReport(files: File, game: DirectGame) = readRuntime(files, "steam-direct-${game.tag}", 32)
    fun detach(files: File, game: DirectGame) = signal(files, "steam-detach-${game.tag}")

    fun catalog(files: File) = readRuntime(files, "home-apps.json", LIMIT)
    fun gameReport(files: File) = readRuntime(files, "steam-play.json", 2048)

    private fun readRuntime(files: File, name: String, limit: Int): String? = runCatching {
        val path = runtime(files)?.toPath()?.resolve(name) ?: return null
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || Files.size(path) !in 2..limit.toLong()) return null
        Files.newInputStream(path, NOFOLLOW_LINKS).buffered().use { input ->
            val out = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            while (true) {
                val size = input.read(chunk)
                if (size < 0) break
                if (out.size() + size > limit) return null
                out.write(chunk, 0, size)
            }
            out.toString("UTF-8")
        }
    }.getOrNull()
}
