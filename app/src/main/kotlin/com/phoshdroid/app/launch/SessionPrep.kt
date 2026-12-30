package com.phoshdroid.app.launch

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/**
 * Prepares the shared prefix for a new guest session, on the host side and
 * before anything starts writing into it.
 *
 * `<prefix>/tmp/omarchy-runtime` is the guest's `XDG_RUNTIME_DIR`: nothing in
 * it is meant to survive a session, so it is wiped completely and recreated
 * 0700. Sockets left in `<prefix>/tmp` by a killed proot process, the
 * X/Wayland sockets of the previous run and the previous fake-root broker's
 * socket are removed too. Logs are kept: they are the only evidence after a
 * failed start.
 */
class SessionPrep(
    private val tmpDir: File,
    private val runtimeName: String = "omarchy-runtime",
) {
    private val runtimeDir = File(tmpDir, runtimeName)

    /**
     * Prepares the prefix and returns the paths it removed, in order, so the
     * launcher can log them.
     *
     * [keepXServer] is true when this process already runs the X server: its
     * socket and lock under `<prefix>/tmp` belong to that live server, so a
     * second bootstrap must leave them alone — removing them would not stop
     * the server, only cut every future client off from it.
     */
    fun prepare(keepXServer: Boolean = false, sharedLive: Boolean = false): List<String> {
        val removed = mutableListOf<String>()
        check(!Files.isSymbolicLink(tmpDir.toPath()))
        tmpDir.mkdirs()

        // NOFOLLOW_LINKS only protects the last path component. Reject redirected
        // socket directories before touching the previous session or its credentials.
        if (!keepXServer) check(!Files.isSymbolicLink(File(tmpDir, ".X11-unix").toPath()))
        check(!Files.isSymbolicLink(File(tmpDir, "omdroid-root").toPath()))
        check(!Files.isSymbolicLink(runtimeDir.toPath()))
        if (runtimeDir.exists()) {
            removeTree(runtimeDir)
            removed.add(runtimeDir.absolutePath)
        }
        check(runtimeDir.mkdirs())
        // XDG_RUNTIME_DIR must be private to the app (0700): a world-writable
        // dir lets another uid in the proot namespace create the sockets.
        // File.set*() only touches the owner bits when granting with
        // ownerOnly=true, so clear every class first and then grant owner-only.
        runtimeDir.setReadable(false, false)
        runtimeDir.setWritable(false, false)
        runtimeDir.setExecutable(false, false)
        runtimeDir.setReadable(true, true)
        runtimeDir.setWritable(true, true)
        runtimeDir.setExecutable(true, true)

        val stale = mutableListOf<File>()
        if (!keepXServer) {
            stale.add(File(tmpDir, ".X11-unix/X0"))
            stale.add(File(tmpDir, ".X0-lock"))
        }
        if (runtimeName == "omarchy-runtime") {
            stale.add(File(tmpDir, "wayland-omarchy"))
            stale.add(File(tmpDir, "wayland-omarchy.lock"))
        }
        // The fake-root broker's socket (`/tmp/omdroid-root/sock` in the guest) sits beside the
        // runtime dir, not inside it, so the wipe above never reaches it. A broker removes its own
        // socket when it is told to end and a new one unlinks the path before it binds; this covers
        // a broker that was killed or never ended, so no session starts next to the previous
        // session's socket. Its request log (`rootd.log`) stays.
        if (!sharedLive) {
            stale.add(File(tmpDir, ROOT_BROKER_SOCKET))
            stale.add(File(tmpDir, ROOT_BROKER_WATCHER))
            stale.add(File(tmpDir, ROOT_BROKER_WAKE))
            stale.add(File(tmpDir, ROOT_BROKER_RECLAIM))
            // `proot-<pid>` sockets and `proot-<pid>-*` directories from dead
            // sessions. `proot-exit.log` deliberately does not match.
            tmpDir.listFiles()?.filter {
                PROOT_ENTRY.matches(it.name) || (it.name != runtimeName && WINDOW_RUNTIME.matches(it.name))
            }?.let { stale.addAll(it) }
        }

        stale.forEach { entry ->
            if (Files.exists(entry.toPath(), NOFOLLOW_LINKS)) {
                removeTree(entry)
                removed.add(entry.absolutePath)
            }
        }
        return removed
    }

    /** Called only after the window process has exited, before detaching the workspace owner. */
    internal fun removeWindowRuntime() {
        require(WINDOW_RUNTIME.matches(runtimeName))
        check(!Files.isSymbolicLink(tmpDir.toPath()))
        removeTree(runtimeDir)
    }

    // Guest-created links can point at another workload or a project under $HOME.
    // Never traverse them, including links nested inside stale runtime directories.
    private fun removeTree(file: File) {
        val path = file.toPath()
        if (Files.isDirectory(path, NOFOLLOW_LINKS)) {
            checkNotNull(file.listFiles()).forEach(::removeTree)
        }
        Files.deleteIfExists(path)
    }

    companion object {
        private val WINDOW_RUNTIME = Regex("""home-[0-9a-f]{16}""")
        internal fun newWindowRuntime() = "home-" + java.util.UUID.randomUUID().toString().replace("-", "").take(16)

        private val PROOT_ENTRY = Regex("""proot-\d+(-.*)?""")

        /** The fake-root broker's socket under `<prefix>/tmp` (omdroid-rootd.py `DEFAULT_SOCKET`). */
        const val ROOT_BROKER_SOCKET = "omdroid-root/sock"

        /** Presence marker written while ProotService watches for lazy broker wake requests. */
        const val ROOT_BROKER_WATCHER = "omdroid-root/watcher"

        /** Lazy-start trigger written by `omdroid_root.py` when the broker is not running. */
        const val ROOT_BROKER_WAKE = "omdroid-root/wake"

        /** Graceful idle-reclaim marker written by `ProotService` on memory pressure. */
        const val ROOT_BROKER_RECLAIM = "omdroid-root/reclaim"
    }
}
