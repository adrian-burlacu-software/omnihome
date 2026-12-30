package com.phoshdroid.app.launch

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/** Populate the OS page cache for the common standalone startup path.
 * No guest bytes or decisions are retained in the Android process. */
internal object HomePrewarm {
    private const val MAX_BYTES = 4 * 1024 * 1024
    private val common = listOf(
        "usr/lib/ld-linux-aarch64.so.1", "usr/bin/dbus-run-session",
        "usr/bin/dbus-daemon", "usr/lib/libc.so.6", "usr/bin/bash",
    )

    /** The caller holds the preparation mutex. Null means to skip warmup. */
    fun read(
        roots: GuestRootUpdate,
        requirement: GuestRuntimeCompatibility.Requirement,
        imageReady: (File) -> Boolean,
        keepReading: () -> Boolean,
    ): Int? {
        if (roots.resetPending || roots.pending || !requirement.cohortRequired) return null
        val root = roots.activeRoot().canonicalFile
        fun regular(path: String, max: Long = Long.MAX_VALUE): Boolean {
            val file = File(root, path)
            return Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) &&
                file.canonicalFile == file && file.length() <= max
        }

        // Cap metadata before the normal compatibility check opens it. Leave
        // missing, redirected or unusual files for explicit launch diagnostics.
        if (!regular(".extraction_complete", 4096) ||
            !regular("var/lib/pacman/local/omdroid-graphics-runtime-${requirement.version}/desc", 64 * 1024L) ||
            !regular("usr/share/omdroid/graphics-runtime.json", 512 * 1024L) ||
            !regular("usr/share/omdroid/runtime-target", 65) || !imageReady(root)) return null
        GuestRuntimeCompatibility.checkTarget(root, requirement)
        if (DesktopUpdate(root).pending) return null

        val buffer = ByteArray(64 * 1024)
        var total = 0
        for (path in common) {
            if (!keepReading() || total >= MAX_BYTES) break
            if (!regular(path)) continue
            Files.newInputStream(File(root, path).toPath(), NOFOLLOW_LINKS).use { input ->
                while (total < MAX_BYTES && keepReading()) {
                    val count = input.read(buffer, 0, minOf(buffer.size, MAX_BYTES - total))
                    if (count <= 0) break
                    total += count
                }
            }
        }
        return total
    }
}
