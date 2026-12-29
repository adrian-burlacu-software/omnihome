package com.phoshdroid.app.launch

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.AccessDeniedException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermission
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.GZIPInputStream

/** The APK owns /usr/share/omarchy; user files and the package database stay outside it. */
class DesktopUpdate(
    private val guestRoot: File,
    private val availableBytes: () -> Long = { File(guestRoot, "usr/share").usableSpace },
) {
    private val parent = File(guestRoot, "usr/share")
    private val live = File(parent, "omarchy")
    private val stage = File(parent, ".omdroid-desktop-stage")
    private val previous = File(parent, ".omdroid-desktop-previous")
    private val journal = File(parent, ".omdroid-desktop-transaction")
    private val archive = File(parent, ".omdroid-desktop-download")
    private val rejected = File(parent, ".omdroid-desktop-rejected")

    // Omnihome live Omarchy updates (docs/omarchy/live-updates.md, stage 2): `omarchy update`
    // in the guest (complete/omnihome-omarchy-update.py) leaves a newer, verified and patched
    // Omarchy tree in [liveStage]; [applyLive] swaps it in before the session starts, and a
    // start that never draws the desktop rolls it back on the next one ([recover]).
    private val liveStage = File(parent, ".omnihome-live-stage")
    private val livePrevious = File(parent, ".omnihome-live-previous")
    // The Omarchy a live update replaced, kept once the new one has drawn the desktop (one copy,
    // about 70 MB, replaced by the next update): `omarchy update --previous` stages it again.
    private val liveKept = File(parent, ".omnihome-live-kept")
    private val liveBooting = File(parent, ".omnihome-live-booting")
    private val liveRejected = File(parent, ".omnihome-live-rejected")

    /** Raised before staging when free storage is below [requiredBytes] for this payload. */
    class InsufficientSpaceException(
        val requiredBytes: Long,
        val availableBytes: Long,
    ) : IllegalStateException(
        "Insufficient storage space for desktop update: need $requiredBytes bytes, have $availableBytes bytes",
    )

    data class Manifest(
        val sha256: String,
        val version: String,
        val commit: String,
        val bytes: Long? = null,
        val expandedBytes: Long? = null,
    ) {
        init {
            require(bytes == null || bytes in 1..MAX_BYTES) { "Invalid desktop archive size" }
            require(expandedBytes == null || expandedBytes in 1..MAX_BYTES) { "Invalid desktop expanded size" }
        }

        companion object {
            fun read(input: InputStream): Manifest {
                val values = Properties().apply { load(input) }
                require(values.getProperty("format") == "1") { "Unsupported desktop payload" }
                val sha = values.getProperty("sha256", "")
                val commit = values.getProperty("commit", "")
                require(sha.matches(Regex("[0-9a-f]{64}"))) { "Invalid desktop checksum" }
                require(commit.matches(Regex("[0-9a-f]{40}"))) { "Invalid desktop revision" }
                val bytes = parseOptionalSize(values, "bytes", "Invalid desktop archive size")
                val expandedBytes = parseOptionalSize(values, "expanded_bytes", "Invalid desktop expanded size")
                return Manifest(sha, values.getProperty("version", ""), commit, bytes, expandedBytes)
            }

            private fun parseOptionalSize(values: Properties, key: String, error: String): Long? {
                val raw = values.getProperty(key)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
                val parsed = raw.toLongOrNull() ?: throw IllegalArgumentException(error)
                require(parsed in 1..MAX_BYTES) { error }
                return parsed
            }
        }
    }

    /** Called before any guest process starts. Recover a swap interrupted before boot confirmation. */
    fun recover() {
        if (liveBooting.exists()) {
            // The live Omarchy update was swapped in on the last start and never drew the
            // desktop: back to the tree it replaced, and the guest skips that version.
            if (livePrevious.isDirectory) {
                remove(live)
                move(livePrevious, live)
            }
            durableWrite(liveRejected, liveBooting.readText())
            check(liveBooting.delete()) { "Cannot clear the live desktop update" }
        }
        if (journal.exists()) {
            // Record the attempted payload before clearing recovery state. If recovery
            // itself is interrupted, the journal lets us repeat this safely.
            durableWrite(rejected, journal.readText())
            if (previous.exists()) {
                remove(live)
                move(previous, live)
            }
            check(journal.delete()) { "Cannot clear desktop transaction" }
        } else {
            remove(previous)
        }
        remove(stage)
        remove(archive)
    }

    /** Staging and verification finish before the running desktop directory is touched. */
    fun install(manifest: Manifest, openPayload: () -> InputStream): Boolean {
        recover()
        if (File(live, ID_FILE).takeIf { it.isFile }?.readText()?.trim() == manifest.sha256) return false
        if (isRejected(manifest)) return false
        check(parent.isDirectory && parent.canonicalFile == File(guestRoot.canonicalFile, "usr/share")) {
            "Invalid desktop parent"
        }
        check(live.isDirectory && !Files.isSymbolicLink(live.toPath())) { "Missing managed desktop" }
        val required = requiredBytes(manifest)
        val available = availableBytes()
        if (available < required) throw InsufficientSpaceException(required, available)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            openPayload().use { input ->
                FileOutputStream(archive).use { output ->
                    val buffer = ByteArray(256 * 1024)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        check(total <= MAX_BYTES) { "Desktop archive is too large" }
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                    }
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            check(actual == manifest.sha256) { "Desktop payload checksum mismatch" }
            check(stage.mkdir()) { "Cannot stage desktop update" }
            unpack()
            check(File(stage, "bin/omarchy").isFile && File(stage, "shell/shell.qml").isFile) {
                "Incomplete desktop payload"
            }
            durableWrite(File(stage, ID_FILE), manifest.sha256 + "\n")
            durableWrite(journal, manifest.sha256 + "\n")
            // The APK's own desktop replaces any live Omarchy update; `omarchy update` brings
            // the newest Omarchy back on top of it, with this APK's patches.
            remove(liveStage)
            remove(livePrevious)
            remove(liveKept)
            move(live, previous)
            move(stage, live)
            return true
        } catch (error: Exception) {
            recover()
            throw error
        } finally {
            remove(archive)
        }
    }

    /**
     * Swaps in the Omarchy tree a live update staged, if it was built on this APK's desktop
     * ([ID_FILE] equal to [manifest]'s): one from before an APK update carries the old APK's
     * patches and is dropped. Returns the version swapped in, or null.
     */
    fun applyLive(manifest: Manifest): String? {
        if (!liveStage.isDirectory) return null
        if (journal.exists() || liveBooting.exists()) return null
        val base = File(liveStage, ID_FILE).takeIf { it.isFile }?.readText()?.trim()
        val info = File(liveStage, LIVE_FILE).takeIf { it.isFile }?.readText()?.trim()
        val complete = File(liveStage, "bin/omarchy").isFile && File(liveStage, "shell/shell.qml").isFile
        if (base != manifest.sha256 || info.isNullOrEmpty() || !complete || Files.isSymbolicLink(liveStage.toPath())) {
            remove(liveStage)
            return null
        }
        remove(livePrevious)
        durableWrite(liveBooting, info + "\n")
        move(live, livePrevious)
        move(liveStage, live)
        return info
    }

    /** A drawn desktop commits the swap; a failed boot leaves the old tree recoverable. */
    fun confirmBoot() {
        if (journal.exists()) check(journal.delete()) { "Cannot confirm desktop update" }
        remove(previous)
        if (liveBooting.exists()) check(liveBooting.delete()) { "Cannot confirm the live desktop update" }
        if (livePrevious.isDirectory) {
            remove(liveKept)
            move(livePrevious, liveKept)
        }
    }

    val pending: Boolean get() = journal.exists()

    /** A failed/interrupted swap must not prevent the restored desktop from booting. */
    fun isRejected(manifest: Manifest): Boolean =
        rejected.takeIf { it.isFile }?.readText()?.trim() == manifest.sha256

    private fun unpack() {
        val base = stage.toPath()
        var total = 0L
        var members = 0
        TarArchiveInputStream(GZIPInputStream(archive.inputStream().buffered())).use { tar ->
            while (true) {
                val entry = tar.nextEntry ?: break
                check(++members <= 100_000) { "Too many desktop files" }
                val relative = File(entry.name).toPath()
                check(!relative.isAbsolute && relative.normalize() == relative && entry.name.isNotEmpty()) {
                    "Invalid desktop member: ${entry.name}"
                }
                val path = base.resolve(relative).normalize()
                check(path.startsWith(base) && path != base) { "Desktop member escapes staging" }
                // Never write through a link made by an earlier archive member.
                var ancestor = path.parent
                while (ancestor != base) {
                    check(!Files.isSymbolicLink(ancestor)) { "Desktop member traverses a link" }
                    ancestor = ancestor.parent
                }
                check(!Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    "Duplicate desktop member: ${entry.name}"
                }
                Files.createDirectories(path.parent)
                when {
                    entry.isDirectory -> Files.createDirectories(path)
                    entry.isSymbolicLink -> {
                        val target = File(entry.linkName).toPath()
                        check(!target.isAbsolute && path.parent.resolve(target).normalize().startsWith(base)) {
                            "Desktop link escapes staging"
                        }
                        Files.createSymbolicLink(path, target)
                    }
                    entry.isFile -> {
                        total += entry.size
                        check(entry.size >= 0 && total <= MAX_BYTES) { "Desktop payload is too large" }
                        FileOutputStream(path.toFile()).use { tar.copyTo(it, 256 * 1024) }
                        check(path.toFile().setExecutable(entry.mode and 0b001001001 != 0, false))
                    }
                    else -> throw IOException("Unsupported desktop member: ${entry.name}")
                }
            }
        }
    }

    private fun durableWrite(file: File, text: String) {
        FileOutputStream(file).use { it.write(text.toByteArray()); it.fd.sync() }
    }

    private fun move(from: File, to: File) {
        check(from.renameTo(to)) { "Cannot move ${from.name} to ${to.name}" }
    }

    private fun remove(file: File) {
        if (!Files.exists(file.toPath(), NOFOLLOW_LINKS)) return
        // walkFileTree does not follow symlinks (unlike a recursive File walk).
        Files.walkFileTree(file.toPath(), object : SimpleFileVisitor<Path>() {
            private fun allowOwnerAccess(path: Path): Boolean {
                return try {
                    val modes = Files.getPosixFilePermissions(path, NOFOLLOW_LINKS).toMutableSet()
                    val changed = modes.addAll(setOf(
                        PosixFilePermission.OWNER_READ,
                        PosixFilePermission.OWNER_WRITE,
                        PosixFilePermission.OWNER_EXECUTE,
                    ))
                    if (changed) Files.setPosixFilePermissions(path, modes)
                    changed
                } catch (_: UnsupportedOperationException) {
                    false
                }
            }

            override fun preVisitDirectory(path: Path, attrs: BasicFileAttributes): FileVisitResult {
                allowOwnerAccess(path)
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(path: Path, error: IOException): FileVisitResult {
                if (error !is AccessDeniedException ||
                    !Files.isDirectory(path, NOFOLLOW_LINKS) || !allowOwnerAccess(path)
                ) throw error
                Files.walkFileTree(path, this)
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(path: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(path)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(path: Path, error: IOException?): FileVisitResult {
                if (error != null) throw error
                Files.delete(path)
                return FileVisitResult.CONTINUE
            }
        })
    }

    companion object {
        const val ID_FILE = ".omdroid-desktop-id"

        /** In a live-updated tree: "<Omarchy version> <patch series id>", what was swapped in. */
        const val LIVE_FILE = ".omnihome-live"
        private const val MAX_BYTES = 1024L * 1024 * 1024
        internal const val SPACE_MARGIN_BYTES = 32L * 1024 * 1024
        internal const val DEFAULT_REQUIRED_BYTES = 128L * 1024 * 1024

        /** Space required to hold both the downloaded archive and the unpacked staging tree plus headroom. */
        fun requiredBytes(manifest: Manifest): Long =
            when {
                manifest.bytes != null && manifest.expandedBytes != null ->
                    Math.addExact(Math.addExact(manifest.bytes, manifest.expandedBytes), SPACE_MARGIN_BYTES)
                manifest.expandedBytes != null ->
                    Math.addExact(manifest.expandedBytes, SPACE_MARGIN_BYTES * 2)
                else -> DEFAULT_REQUIRED_BYTES
            }
    }
}
