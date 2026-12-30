package com.phoshdroid.app

import org.json.JSONObject
import java.io.File
import java.util.Locale

/** Desktop actions select a fixed page, install review or confirmed GE setup.
 * They cannot run a game, change a profile or supply a URL. */
internal object SteamAction {
    const val LIBRARY = "steam-library"
    const val DOWNLOADS = "steam-downloads"
    const val SETUP_GE = "steam-setup-ge"
    private const val PROPERTIES = "steam-properties:"
    private const val INSTALL = "steam-install:"

    fun install(id: String): String {
        require(DirectGame.validAppId(id))
        return INSTALL + id
    }

    fun properties(id: String): String {
        require(DirectGame.validAppId(id))
        return PROPERTIES + id
    }

    fun installId(value: String) = value.takeIf { it.startsWith(INSTALL) }
        ?.removePrefix(INSTALL)?.takeIf(DirectGame::validAppId)

    fun valid(value: String) = value == LIBRARY || value == DOWNLOADS || value == SETUP_GE ||
        (value.startsWith(PROPERTIES) && DirectGame.validAppId(value.removePrefix(PROPERTIES))) ||
        installId(value) != null
}

internal data class SteamDownload(
    val id: String, val name: String, val phase: String, val done: Long, val total: Long,
    val growth: SteamSample? = null,
) {
    val percent get() = if (total == 0L) null else (100.0 * done / total).toInt().coerceIn(0, 100)
    val progress get() = percent?.let { "$it%  ·  ${steamBytes(done)} / ${steamBytes(total)}" }

    fun activity(live: Boolean, now: Long): String? = growth?.recent(live, now, 20)?.let {
        "Files growing · ${steamBytes(it)}/s"
    }
}

internal fun JSONObject.positiveLong(key: String): Long? {
    val value = opt(key)
    if (value !is Int && value !is Long) return null
    return (value as Number).toLong().takeIf { it > 0 }
}

internal data class SteamSample(val value: Long, val observed: Long) {
    fun recent(live: Boolean, now: Long, seconds: Int) =
        value.takeIf { live && observed in (now - seconds)..now }

    companion object {
        fun read(row: JSONObject, amount: String, time: String): SteamSample? =
            row.positiveLong(amount)?.let { value ->
                row.positiveLong(time)?.let { SteamSample(value, it) }
            }
    }
}

internal fun steamBytes(value: Long): String = when {
    value >= 1_000_000_000L -> String.format(Locale.ROOT, "%.1f GB", value / 1e9)
    value >= 1_000_000L -> "${value / 1_000_000} MB"
    value >= 1_000L -> "${value / 1_000} KB"
    else -> "$value B"
}

internal enum class LibraryFilter(val label: String) { ALL("All"), READY("Installed"), QUEUE("Downloads") }

internal data class LibraryGame(
    val id: String, val name: String, val installed: HomeItem? = null, val transfer: SteamDownload? = null,
    val setup: SteamSetup? = null,
) {
    val inQueue get() = transfer != null || (setup != null && setup.step != InstallStep.PREVIOUS)
}

/** Steam's cached metadata can be stale or incomplete. Only installed catalogue rows
 * qualify for Direct Play. Never merge account titles across snapshot revisions. */
internal data class SteamShelf(
    val managed: Boolean = false,
    val running: Boolean = false,
    val profile: String? = null,
    val revision: String? = null,
    val titles: Map<String, String> = emptyMap(),
    val downloads: Map<String, SteamDownload> = emptyMap(),
    val setup: Map<String, SteamSetup> = emptyMap(),
    val previous: Set<String> = emptySet(),
    val ge: ProtonSetup? = null,
    val rate: SteamSample? = null,
    val controlReady: Boolean = false,
) {
    fun speed(live: Boolean, now: Long): String? = rate?.recent(live && running, now, 90)?.let {
        String.format(Locale.ROOT, "Steam · %.1f Mbps · %ds ago", it / 1000.0, now - rate.observed)
    }

    fun games(local: List<HomeItem>, hidden: Set<String>,
              requests: Map<String, SteamSetup> = emptyMap()): List<LibraryGame> {
        val unavailable = local.mapNotNull { item -> item.steamId?.takeIf { item.key in hidden } }.toSet()
        fun allowed(id: String) = id !in unavailable && "app/omdroid-steam-$id.desktop" !in hidden
        val rows = linkedMapOf<String, LibraryGame>()
        downloads.values.filter { allowed(it.id) }.forEach {
            rows[it.id] = LibraryGame(it.id, it.name, transfer = it)
        }
        for (item in SteamStore.local(local)) {
            val id = item.steamId ?: continue
            if (allowed(id) && id !in rows) rows[id] = LibraryGame(id, item.name, installed = item)
        }
        // A setup report never grants Play or hides a completed install.
        for ((id, state) in requests + setup) {
            if (id !in rows && allowed(id)) rows[id] = LibraryGame(id, titles[id] ?: "Steam game $id", setup = state)
        }
        for ((id, name) in titles) {
            val hint = if (id in previous) SteamSetup(InstallStep.PREVIOUS, "standard") else null
            if (id !in rows && allowed(id)) rows[id] = LibraryGame(id, name, setup = hint)
        }
        return rows.values.sortedWith(compareBy<LibraryGame> {
            when {
                it.transfer?.phase == "Downloading" -> -1
                it.inQueue -> 0
                it.setup != null -> 1
                it.installed != null -> 2
                else -> 3
            }
        }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }

    companion object {
        private val phases = mapOf("queued" to "Queued", "downloading" to "Downloading",
            "paused" to "Paused", "installing" to "Installing", "verifying" to "Verifying",
            "update" to "Update needed", "incomplete" to "Incomplete")
        private val revisionPattern = Regex("[0-9a-f]{32}")
        private fun title(value: Any?, limit: Int = 100) = (value as? String)?.takeIf {
            it.length in 1..limit && SteamStore.clean(it, limit) == it
        }

        fun read(files: File, prior: SteamShelf = SteamShelf()): SteamShelf =
            parse(HomeLibrary.steamStatus(files), prior) { HomeLibrary.steamTitles(files) }

        fun parse(raw: String?, prior: SteamShelf = SteamShelf(), names: () -> String?): SteamShelf {
            val data = raw?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return SteamShelf()
            if (data.opt("version") != 1 || data.opt("managed") != true) return SteamShelf()
            val profile = title(data.opt("profile"), 48)
            val revision = (data.opt("revision") as? String)?.takeIf {
                profile != null && revisionPattern.matches(it)
            }
            val running = data.opt("running") == true
            val downloads = linkedMapOf<String, SteamDownload>()
            val rows = data.optJSONArray("downloads")
            if (rows != null && rows.length() <= 512) for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val id = row.opt("id") as? String ?: continue
                if (!DirectGame.validAppId(id) || id in downloads) continue
                val name = title(row.opt("name")) ?: continue
                val phase = phases[row.opt("phase") as? String] ?: continue
                val done = row.opt("done")?.toString()?.toLongOrNull() ?: continue
                val total = row.opt("total")?.toString()?.toLongOrNull() ?: continue
                val growth = if (running && phase == "Downloading")
                    SteamSample.read(row, "growthBps", "observedAt") else null
                if (done in 0..total) downloads[id] = SteamDownload(id, name, phase, done, total, growth)
            }
            val titles = when {
                revision == null -> null
                revision == prior.revision && profile == prior.profile -> prior.titles
                else -> runCatching {
                    val doc = JSONObject(names() ?: return@runCatching null)
                    if (doc.opt("revision") != revision) return@runCatching null
                    val games = doc.getJSONObject("games")
                    require(games.length() <= 20_000)
                    buildMap<String, String> {
                        for (id in games.keys()) {
                            if (DirectGame.validAppId(id)) title(games.opt(id))?.let { put(id, it) }
                        }
                    }
                }.getOrNull()
            }
            val setup = mutableMapOf<String, SteamSetup>()
            val events = data.optJSONArray("setup")
            if (running && events != null && events.length() <= 512) for (i in 0 until events.length()) {
                val row = events.optJSONObject(i) ?: continue
                val id = row.opt("id") as? String ?: continue
                if (!DirectGame.validAppId(id) || id in downloads || id in setup) continue
                val tool = row.opt("tool") as? String ?: continue
                if (tool !in setOf("standard", "arm64", "other")) continue
                val step = when (row.opt("phase") as? String) {
                    "preparing" -> InstallStep.PREPARING
                    "stalled" -> InstallStep.STALLED
                    else -> continue
                }
                setup[id] = SteamSetup(step, tool)
            }
            val hints = data.optJSONArray("previous")
            val previous = mutableSetOf<String>()
            if (titles != null && hints != null && hints.length() <= 512) for (i in 0 until hints.length()) {
                val id = hints.opt(i) as? String ?: continue
                if (id in titles && id !in downloads && id !in setup) previous.add(id)
            }
            val ge = ProtonSetup.entries.find { it.wire == data.opt("ge") }
            return SteamShelf(true, running, profile, revision?.takeIf { titles != null },
                titles.orEmpty(), downloads, setup, previous, ge,
                if (running) SteamSample.read(data, "rateKbps", "rateAt") else null,
                controlReady = running && data.opt("controlReady") == true)
        }
    }
}
