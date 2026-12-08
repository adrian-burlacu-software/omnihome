package com.phoshdroid.app.home

import java.io.File

/** What the home screen may ask the guest to do with one of its applications. */
enum class GuestAppAction(val word: String) {
    /** Start the application in the running desktop session. */
    LAUNCH("launch"),

    /** Open a terminal in the session that asks pacman to remove the package owning the entry. */
    REMOVE("remove"),
}

/**
 * The host-to-guest app request, the mirror of the guest-to-host [com.phoshdroid.app.launch.SessionRequest].
 *
 * The host writes one line, `<action> <desktop-id> <unix-seconds>`, to a new file in
 * `<prefix>/tmp/omdroid-host/launch/` (guest: `/tmp/omdroid-host/launch/`), by temp name plus
 * rename. The guest's `omdroid-launch-inbox.py` takes each file, deletes it and acts, once a
 * Hyprland instance is up. Only a well-formed desktop-file id is ever written, and the guest only
 * ever resolves it to an installed `.desktop` file, so a request can name an application but never
 * carry a command. Requests older than [MAX_AGE_SECONDS] are dropped by the guest, which covers a
 * cold start of the session but not a file left behind by one that died.
 */
object GuestLaunchInbox {
    const val DIR = "tmp/omdroid-host/launch"
    const val MAX_AGE_SECONDS = 180L

    private val ID = Regex("""^[A-Za-z0-9][A-Za-z0-9._+-]{0,200}\.desktop$""")

    fun isValidId(id: String): Boolean = ID.matches(id) && ".." !in id

    fun line(
        action: GuestAppAction,
        id: String,
        nowSeconds: Long,
    ): String {
        require(isValidId(id)) { "not a desktop-file id: $id" }
        return "${action.word} $id $nowSeconds\n"
    }

    /** Queues [action] for [id]; returns the request file. */
    fun send(
        prefixDir: File,
        action: GuestAppAction,
        id: String,
        nowSeconds: Long = System.currentTimeMillis() / 1000,
    ): File {
        val dir = File(prefixDir, DIR).apply { mkdirs() }
        val name = "$nowSeconds-${System.nanoTime()}"
        val temp = File(dir, ".$name.tmp")
        temp.writeText(line(action, id, nowSeconds))
        val target = File(dir, "$name.req")
        check(temp.renameTo(target)) { "could not queue $target" }
        return target
    }
}
