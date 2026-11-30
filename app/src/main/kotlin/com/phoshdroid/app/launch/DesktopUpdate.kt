package com.phoshdroid.app.launch

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.GZIPInputStream

/** The APK owns /usr/share/omarchy; user files and the package database stay outside it. */
class DesktopUpdate(private val guestRoot: File) {
    private val parent = File(guestRoot, "usr/share")
    private val live = File(parent, "omarchy")
    private val stage = File(parent, ".omdroid-desktop-stage")
    private val previous = File(parent, ".omdroid-desktop-previous")
    private val journal = File(parent, ".omdroid-desktop-transaction")
    private val archive = File(parent, ".omdroid-desktop-download")
    private val rejected = File(parent, ".omdroid-desktop-rejected")

    data class Manifest(val sha256: String, val version: String, val commit: String) {
        companion object {
            fun read(input: InputStream): Manifest {
                val values = Properties().apply { load(input) }
                require(values.getProperty("format") == "1") { "Unsupported desktop payload" }
                val sha = values.getProperty("sha256", "")
                val commit = values.getProperty("commit", "")
                require(sha.matches(Regex("[0-9a-f]{64}"))) { "Invalid desktop checksum" }
                require(commit.matches(Regex("[0-9a-f]{40}"))) { "Invalid desktop revision" }
                return Manifest(sha, values.getProperty("version", ""), commit)
            }
        }
    }

    /** Called before any guest process starts. Recover a swap interrupted before boot confirmation. */
    fun recover() {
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

    /** A drawn desktop commits the swap; a failed boot leaves the old tree recoverable. */
    fun confirmBoot() {
        if (journal.exists()) check(journal.delete()) { "Cannot confirm desktop update" }
        remove(previous)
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
        if (!Files.exists(file.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
        // walkFileTree does not follow symlinks (unlike a recursive File walk).
        Files.walkFileTree(file.toPath(), object : java.nio.file.SimpleFileVisitor<java.nio.file.Path>() {
            override fun visitFile(path: java.nio.file.Path, attrs: java.nio.file.attribute.BasicFileAttributes): java.nio.file.FileVisitResult {
                Files.delete(path)
                return java.nio.file.FileVisitResult.CONTINUE
            }
            override fun postVisitDirectory(path: java.nio.file.Path, error: IOException?): java.nio.file.FileVisitResult {
                if (error != null) throw error
                Files.delete(path)
                return java.nio.file.FileVisitResult.CONTINUE
            }
        })
    }

    companion object {
        const val ID_FILE = ".omdroid-desktop-id"
        private const val MAX_BYTES = 1024L * 1024 * 1024
    }
}
