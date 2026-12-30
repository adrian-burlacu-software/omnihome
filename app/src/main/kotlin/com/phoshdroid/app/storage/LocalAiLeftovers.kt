package com.phoshdroid.app.storage

import java.io.File

/**
 * Omnihome 0.3.19 removed Omdroid's local AI. Its downloaded models stay in app storage
 * (`filesDir/models`, several GB, locked read-only by the old code), so they are removed
 * once. The chats under `filesDir/agent-state` are the user's and are left alone.
 */
object LocalAiLeftovers {
    fun remove(filesDir: File, log: (String) -> Unit = {}) {
        val models = File(filesDir, "models")
        if (!models.exists()) return
        // The old lock cleared the write bits on every directory; a directory without
        // them cannot lose its entries, so give them back before deleting.
        models.walkTopDown().filter { it.isDirectory }.forEach { it.setWritable(true, true) }
        if (models.deleteRecursively()) {
            log("removed the local AI's models")
        } else {
            log("could not remove all of ${models.path}")
        }
    }
}
