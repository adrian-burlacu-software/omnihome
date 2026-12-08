package com.phoshdroid.app.update

import java.io.File

/**
 * The guest's way to ask for an app update, and the host's way to answer: the same
 * file-mailbox pattern as the session request.
 *
 * Request: the guest's Omarchy `post-update` hook writes `<action> <unix-seconds>` to a new
 * `*.req` file in `<prefix>/tmp/omdroid-host/app-update/` (guest: `/tmp/omdroid-host/app-update/`),
 * by temp name plus rename. `check` looks for a newer release and downloads it; `install` installs
 * the downloaded one. Nothing else is accepted: the guest names no URL and no file, the host only
 * ever installs a release of its own repository that is signed with its own certificate.
 *
 * Status: the host keeps one line in `status`, `<state> <unix-seconds> <message>`, which the hook
 * prints as it changes. States: `checking`, `current`, `downloading`, `ready`, `installing`,
 * `needs-permission`, `needs-confirmation`, `error`.
 */
object AppUpdateMailbox {
    const val DIR = "tmp/omdroid-host/app-update"
    const val SUFFIX = ".req"
    const val STATUS = "status"
    const val MAX_AGE_SECONDS = 300L

    enum class Action(val word: String) { CHECK("check"), INSTALL("install") }

    fun parse(
        text: String?,
        nowSeconds: Long,
    ): Action? {
        val parts = text?.trim()?.split(Regex("\\s+")) ?: return null
        if (parts.size != 2) return null
        val action = Action.entries.firstOrNull { it.word == parts[0] } ?: return null
        val stamp = parts[1].toLongOrNull() ?: return null
        val age = nowSeconds - stamp
        if (age > MAX_AGE_SECONDS || age < -MAX_AGE_SECONDS) return null
        return action
    }

    /** One status line; the message is reduced to printable single-line text. */
    fun statusLine(
        state: String,
        message: String,
        nowSeconds: Long,
    ): String {
        val clean = message.replace(Regex("[\\p{Cntrl}]"), " ").take(300)
        return "$state $nowSeconds $clean\n"
    }

    fun writeStatus(
        prefixDir: File,
        state: String,
        message: String,
        nowSeconds: Long = System.currentTimeMillis() / 1000,
    ) {
        val dir = File(prefixDir, DIR).apply { mkdirs() }
        if (java.nio.file.Files.isSymbolicLink(dir.toPath())) return
        val temp = File(dir, ".$STATUS.tmp")
        temp.writeText(statusLine(state, message, nowSeconds))
        temp.renameTo(File(dir, STATUS))
    }

    /** Takes (reads and deletes) every pending request, oldest first; returns the valid actions. */
    fun take(
        prefixDir: File,
        nowSeconds: Long = System.currentTimeMillis() / 1000,
    ): List<Action> {
        val dir = File(prefixDir, DIR)
        // The guest owns this tree: a directory swapped for a link is never followed.
        if (java.nio.file.Files.isSymbolicLink(dir.toPath())) return emptyList()
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(SUFFIX) }?.sortedBy { it.name } ?: return emptyList()
        return files.mapNotNull { file ->
            val text = runCatching { file.readText().take(64) }.getOrNull()
            file.delete()
            parse(text, nowSeconds)
        }
    }
}
