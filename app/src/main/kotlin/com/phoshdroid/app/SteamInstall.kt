package com.phoshdroid.app

/** An Android tap is only a request. Only Steam's own records can confirm a queue entry. */
internal enum class InstallStep(val label: String) {
    REQUESTED("Waiting for Steam"),
    UNCONFIRMED("No transfer reported"),
    PREPARING("Preparing compatibility tools"),
    STALLED("No setup progress"),
    PREVIOUS("Check compatibility"),
}

internal data class SteamSetup(val step: InstallStep, val tool: String? = null)

internal enum class ProtonSetup(val wire: String) {
    MISSING("missing"), INSTALLING("installing"), RESTART("restart"), READY("ready"), FAILED("failed")
}

/** Keep recent taps across Home and Downloads in this process only. Never persist
 * a profile, title or command and never retry on a timer. The catalogue worker and UI share these IDs. */
internal class SteamRequests {
    private val taps = linkedMapOf<String, Long>()

    @Synchronized fun record(id: String, now: Long) {
        require(DirectGame.validAppId(id))
        taps.remove(id)
        if (taps.size >= 12) taps.remove(taps.keys.first())
        taps[id] = now
    }

    @Synchronized fun dismiss(id: String) { taps.remove(id) }

    @Synchronized fun pending(now: Long, shelf: SteamShelf, local: List<HomeItem>): Map<String, SteamSetup> {
        val installed = local.mapNotNull { it.steamId }.toSet()
        taps.entries.removeAll { (id, start) ->
            now - start !in 0L until 900_000L || id in installed || id in shelf.downloads || id in shelf.setup
        }
        return taps.mapValues { (_, start) ->
            SteamSetup(if (now - start < 90_000L) InstallStep.REQUESTED else InstallStep.UNCONFIRMED)
        }
    }
}
