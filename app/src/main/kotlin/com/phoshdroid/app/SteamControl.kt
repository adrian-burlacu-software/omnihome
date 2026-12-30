package com.phoshdroid.app

import org.json.JSONObject
import java.util.UUID

/** One foreground tap. Never expose these as desktop IDs, URLs or launcher shortcuts. */
internal class SteamControl private constructor(
    val title: String,
    private val action: String,
    val installId: String? = null,
    private val revision: String? = null,
    private val profile: String? = null,
) {
    private val tag = UUID.randomUUID().toString().replace("-", "")
    val wire = "$tag $action"

    // A successful invocation can still be ignored by Steam. Only its own
    // transfer records can change the displayed state of a title.
    fun delivered(raw: String?): Boolean? = runCatching {
        val result = JSONObject(raw ?: return null)
        if (result.opt("tag") == tag) result.opt("sent") as? Boolean else null
    }.getOrNull()

    // A dialog may outlive a refresh. Recheck its snapshot and the local
    // catalogue on confirmation, before writing the single-use command.
    fun current(shelf: SteamShelf, games: List<LibraryGame>): Boolean {
        if (!shelf.managed || !shelf.running || !shelf.controlReady) return false
        val id = installId ?: return true
        return revision == shelf.revision && profile == shelf.profile && shelf.canInstall(id, games)
    }

    companion object {
        fun exitForPlay(instance: String?, shelf: SteamShelf): SteamControl? {
            if (instance == null || !instance.matches(Regex("[a-f0-9]{32}")) ||
                !shelf.managed || !shelf.running || !shelf.controlReady || shelf.setup.isNotEmpty() ||
                shelf.downloads.values.any { it.phase != "Paused" }) return null
            return SteamControl("Exit Steam", "exit:$instance")
        }

        fun pause() = SteamControl("Pause all", "pause")
        fun resume() = SteamControl("Resume all", "resume")

        fun install(shelf: SteamShelf, id: String): SteamControl? {
            val revision = shelf.revision ?: return null
            if (!shelf.running || !shelf.controlReady || !shelf.cachedCandidate(id)) return null
            return SteamControl("Install", "install:$id:$revision", id, revision, shelf.profile)
        }
    }
}

private fun SteamShelf.cachedCandidate(id: String) =
    managed && !profile.isNullOrBlank() && revision?.matches(Regex("[0-9a-f]{32}")) == true &&
        DirectGame.validAppId(id) && id in titles && id !in downloads && id !in setup && id !in previous

internal fun SteamShelf.canInstall(id: String, games: List<LibraryGame>) =
    cachedCandidate(id) && games.any {
        it.id == id && it.name == titles[id] && it.installed == null && it.transfer == null && it.setup == null
    }
