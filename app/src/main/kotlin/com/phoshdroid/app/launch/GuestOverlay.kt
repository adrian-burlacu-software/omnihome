package com.phoshdroid.app.launch

import android.annotation.SuppressLint
import android.content.res.AssetManager
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest

/**
 * Keeps the guest's `/etc/phoshdroid/` identical to the scripts this APK was
 * built from.
 *
 * Before round 3 the rootfs was extracted once and never touched again, so a
 * fix in `rootfs/overlay/etc/phoshdroid/` reached an existing install only
 * after the user wiped 4 GB of app data — and one round was spent on a device
 * whose guest scripts predated the fix. Gradle copies the packager's overlay
 * files into the APK as `assets/guest-overlay/etc/phoshdroid/…`; this object
 * writes them into the extracted guest whenever the bytes differ.
 */
object GuestOverlay {
    /** Asset directory the Gradle task fills; the guest paths start after it. */
    const val ASSET_ROOT = "guest-overlay"
    const val MANIFEST_ASSET = "guest-overlay.manifest"

    data class Entry(val path: String, val size: Long, val sha256: String)

    fun readManifest(input: InputStream): List<Entry> = input.bufferedReader().use { reader ->
        require(reader.readLine() == "omdroid-overlay-v1") { "Unsupported guest overlay manifest" }
        val paths = mutableSetOf<String>()
        reader.lineSequence().map { line ->
            val fields = line.split('\t')
            require(fields.size == 3) { "Malformed guest overlay entry" }
            val (sha, size, path) = fields
            require(sha.matches(Regex("[0-9a-f]{64}")) && validPath(path) && paths.add(path))
            Entry(path, size.toLong().also { require(it >= 0) }, sha)
        }.toList()
    }

    private fun validPath(path: String): Boolean =
        path.isNotEmpty() && !path.startsWith('/') && path.split('/').none { it == ".." || it == "." || it.isEmpty() }

    private fun digest(input: InputStream, buffer: ByteArray = ByteArray(65536)): String {
        val sha = MessageDigest.getInstance("SHA-256")
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            sha.update(buffer, 0, count)
        }
        val bytes = sha.digest()
        val hex = "0123456789abcdef"
        return CharArray(bytes.size * 2).also { chars ->
            bytes.forEachIndexed { index, byte ->
                val value = byte.toInt() and 0xff
                chars[index * 2] = hex[value ushr 4]
                chars[index * 2 + 1] = hex[value and 0x0f]
            }
        }.concatToString()
    }

    private const val EXECUTABLE = "rwxr-xr-x"

    /**
     * Writes every [files] entry (relative path to content) under [guestRoot]
     * when the file is missing or its bytes differ, and returns the paths it
     * changed. Nothing is ever deleted; identical bytes are not rewritten,
     * so mtime carries the provenance of the last content change. Missing
     * script execute permissions are repaired even when the bytes match.
     *
     * Every written `.sh` and `.py`, and `start.sh` whatever its suffix, is
     * made owner rwx / group and other r-x — the packager's modes, which matter
     * because the guest runs these as uid 1000 out of a rootfs that proot
     * presents read-only except for this tree's permissions.
     */
    fun sync(
        files: Map<String, ByteArray>,
        guestRoot: File,
    ): List<String> = sync(
        files.filterKeys(::validPath).map { (path, bytes) -> Entry(path, bytes.size.toLong(), digest(bytes.inputStream())) },
        guestRoot,
    ) { files.getValue(it).inputStream() }

    /** Verify every installed file, but open/decompress APK assets only for repairs. */
    fun sync(entries: List<Entry>, guestRoot: File, openAsset: (String) -> InputStream): List<String> {
        val changed = mutableListOf<String>()
        val root = guestRoot.canonicalFile.toPath()
        val buffer = ByteArray(65536)
        for ((path, size, sha) in entries) {
            require(validPath(path))
            val target = File(guestRoot, path)
            require(target.canonicalFile.toPath().startsWith(root)) { "Guest overlay path leaves root: $path" }
            if (target.isFile && target.length() == size && target.inputStream().use { digest(it, buffer) } == sha) {
                if (isExecutable(path) && !target.canExecute()) {
                    setExecutable(target)
                    check(target.canExecute()) { "Cannot make guest overlay executable: $path" }
                    changed.add(path)
                }
                continue
            }

            val parent = target.parentFile
            parent?.mkdirs()
            // Write beside the target and rename: a session that starts while
            // this runs must never see a half-written script.
            val temp = File(parent, "${target.name}.new")
            try {
                openAsset(path).use { input -> temp.outputStream().use { input.copyTo(it) } }
                check(temp.length() == size && temp.inputStream().use { digest(it, buffer) } == sha) { "Guest overlay asset checksum mismatch: $path" }
                if (isExecutable(path)) setExecutable(temp)
                check(temp.renameTo(target)) { "Cannot replace guest overlay file: $path" }
            } finally {
                temp.delete()
            }
            changed.add(path)
        }
        return changed
    }

    private fun isExecutable(path: String): Boolean =
        path.endsWith(".sh") || path.endsWith(".py") || path.substringAfterLast('/') == "start.sh"

    // The guest reads these as uid 1000 through proot, so group and other must
    // be able to read them; this branch only runs where the POSIX view is
    // unavailable, which Android 12+ is not.
    @SuppressLint("SetWorldReadable")
    private fun setExecutable(file: File) {
        try {
            Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString(EXECUTABLE))
        } catch (_: Exception) {
            // No POSIX view: the File API is the best that can be done.
            file.setReadable(true, false)
            file.setWritable(true, true)
            file.setExecutable(true, false)
        }
    }
}

/**
 * The Android edge: reads the overlay tree the Gradle `syncGuestOverlay` task
 * puts in the APK's assets. Kept out of [GuestOverlay] so the write logic
 * stays testable without Android classes.
 */
class GuestOverlayAssets(
    private val assets: AssetManager,
) {
    fun manifest(): List<GuestOverlay.Entry> = assets.open(GuestOverlay.MANIFEST_ASSET).use(GuestOverlay::readManifest)

    fun open(path: String): InputStream = assets.open("${GuestOverlay.ASSET_ROOT}/$path")
}
