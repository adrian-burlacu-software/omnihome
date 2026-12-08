package com.phoshdroid.app.home

import java.io.File

/**
 * Reads the Linux applications installed in the guest straight from its root on the host side,
 * so the home screen can list them while no session is running.
 *
 * The guest's files are reached through [GuestPath.resolve], which follows symlinks the way the
 * guest would see them (an absolute target means a path inside the guest root, never the phone's).
 */
class LinuxAppCatalog(
    private val rootfs: File,
    private val home: String = "/home/omarchy",
) {
    /** Search order of `$XDG_DATA_HOME` then `$XDG_DATA_DIRS`; an earlier directory wins for one id. */
    private val dataDirs: List<String>
        get() =
            listOf(
                "$home/.local/share",
                "/opt/omarchy-android/hyprland/share",
                "/usr/local/share",
                "/usr/share",
            )

    fun load(language: String? = null): List<DesktopEntry> {
        val byId = LinkedHashMap<String, DesktopEntry?>()
        for (dir in dataDirs) {
            val apps = GuestPath.resolve(rootfs, "$dir/applications") ?: continue
            if (!apps.isDirectory) continue
            apps.walkTopDown().maxDepth(3).filter { it.name.endsWith(".desktop") }.forEach { file ->
                // Desktop-file id: the path below applications/, with '/' turned into '-'.
                val id = file.relativeTo(apps).path.replace(File.separatorChar, '-')
                if (id in byId) return@forEach
                val text = GuestPath.resolve(rootfs, "$dir/applications/${file.relativeTo(apps).path}")
                    ?.takeIf { it.isFile && it.length() < 256 * 1024 }
                    ?.let { runCatching { it.readText() }.getOrNull() }
                // A hidden entry in an earlier directory still masks later ones (spec).
                byId[id] = text?.let { DesktopEntryParser.parse(id, it, language) }
            }
        }
        return byId.values.filterNotNull().sortedBy { it.name.lowercase() }
    }

    /** The best raster icon file for [icon] (a name or an absolute guest path), or null. */
    fun iconFile(icon: String?): File? {
        if (icon.isNullOrBlank()) return null
        if (icon.startsWith("/")) return GuestPath.resolve(rootfs, icon)?.takeIf { it.isFile && it.name.isRaster() }
        val sizes = listOf("256x256", "192x192", "128x128", "96x96", "72x72", "64x64", "48x48")
        val themes = listOf("hicolor", "Yaru", "Adwaita")
        for (base in listOf("$home/.local/share/icons", "/usr/share/icons")) {
            for (theme in themes) for (size in sizes) for (ext in listOf("png", "webp")) {
                GuestPath.resolve(rootfs, "$base/$theme/$size/apps/$icon.$ext")?.takeIf { it.isFile }?.let { return it }
            }
        }
        for (ext in listOf("png", "webp")) {
            GuestPath.resolve(rootfs, "/usr/share/pixmaps/$icon.$ext")?.takeIf { it.isFile }?.let { return it }
        }
        return null
    }

    private fun String.isRaster() = endsWith(".png", true) || endsWith(".webp", true) || endsWith(".jpg", true)
}

/** Maps a guest path to the host file the guest would open, following guest-relative symlinks. */
object GuestPath {
    private const val MAX_LINKS = 40

    fun resolve(
        rootfs: File,
        guestPath: String,
    ): File? {
        val parts = ArrayDeque(guestPath.split('/').filter { it.isNotEmpty() && it != "." })
        val resolved = ArrayList<String>()
        var hops = 0
        while (parts.isNotEmpty()) {
            val part = parts.removeFirst()
            if (part == "..") {
                resolved.removeLastOrNull()
                continue
            }
            resolved.add(part)
            val host = File(rootfs, resolved.joinToString("/"))
            val target =
                try {
                    if (java.nio.file.Files.isSymbolicLink(host.toPath())) java.nio.file.Files.readSymbolicLink(host.toPath()).toString() else null
                } catch (_: Exception) {
                    null
                } ?: continue
            if (++hops > MAX_LINKS) return null
            resolved.removeAt(resolved.size - 1)
            val next = target.split('/').filter { it.isNotEmpty() && it != "." }
            if (target.startsWith("/")) resolved.clear()
            next.asReversed().forEach { parts.addFirst(it) }
        }
        return File(rootfs, resolved.joinToString("/"))
    }
}
