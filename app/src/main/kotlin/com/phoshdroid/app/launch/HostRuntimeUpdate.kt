package com.phoshdroid.app.launch

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.FileVisitResult
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermission
import java.security.MessageDigest
import java.util.Properties

/** Versioned host binaries live beside the Termux prefix, never over its nested guest roots. */
class HostRuntimeUpdate(private val parent: File) {
    data class Manifest(val sha256: String, val bytes: Long, val expandedBytes: Long) {
        init {
            require(sha256.matches(Regex("[0-9a-f]{64}"))) { "Invalid host runtime checksum" }
            require(bytes in 1..MAX_ARCHIVE_BYTES && expandedBytes in 1..MAX_EXPANDED_BYTES) {
                "Invalid host runtime size"
            }
        }

        companion object {
            fun read(input: InputStream): Manifest {
                val values = Properties().apply { load(input) }
                require(values.getProperty("format") == "1") { "Unsupported host runtime payload" }
                return Manifest(values.getProperty("sha256", ""), values.getProperty("bytes", "0").toLong(),
                    values.getProperty("expanded_bytes", "0").toLong())
            }
        }
    }

    /** Called before the service starts; only a verified, completely extracted tree is published. */
    fun prepare(manifest: Manifest, openPayload: () -> InputStream, extract: (InputStream, File) -> Boolean): File {
        check(!Files.isSymbolicLink(parent.toPath())) { "Host runtime parent is a symlink" }
        check(parent.isDirectory || parent.mkdirs()) { "Cannot create host runtime directory" }
        val live = File(parent, manifest.sha256)
        if (ready(live, manifest)) return live
        // Clear an incomplete live directory (or stale symlink without traversing it)
        // instead of permanently wedging future launches.
        remove(live)
        val stage = File(parent, ".stage-${manifest.sha256}")
        remove(stage)
        // Builds up to 0.0.37 copied the payload here before unpacking it.
        remove(File(parent, ".download-${manifest.sha256}"))
        check(parent.usableSpace >= manifest.expandedBytes + 64 * 1024 * 1024) {
            "Insufficient space for the host runtime update"
        }
        try {
            // The payload is an APK asset: it is verified where it lies and unpacked from a
            // second read that is verified again, instead of being copied to a file first
            // (a 90 MB write and an fsync on every first start). No byte is unpacked before
            // the archive has matched its manifest, and no tree is published unless the
            // bytes that were unpacked matched it too.
            VerifiedPayload(openPayload(), manifest).use { it.requireMatch() }
            check(stage.mkdir()) { "Cannot stage host runtime" }
            VerifiedPayload(openPayload(), manifest).use { payload ->
                check(extract(payload, stage)) { "Host runtime extraction failed" }
                payload.requireMatch()
            }
            check(REQUIRED.all { File(stage, it).isFile }) { "Incomplete host audio runtime" }
            FileOutputStream(File(stage, ID_FILE)).use {
                it.write((manifest.sha256 + "\n").toByteArray())
                it.fd.sync()
            }
            check(stage.renameTo(live)) { "Cannot publish host runtime" }
            return live
        } finally {
            remove(stage)
        }
    }

    /**
     * The payload as it is read: counted, hashed and held to the manifest's size. The
     * extractor closes its input when it is done, so [requireMatch] reads on only while
     * the stream is open and judges whatever was consumed.
     */
    private class VerifiedPayload(private val input: InputStream, private val manifest: Manifest) : InputStream() {
        private val digest = MessageDigest.getInstance("SHA-256")
        private var total = 0L
        private var closed = false
        private val single = ByteArray(1)

        override fun read(): Int = if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 0xff

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val count = input.read(buffer, offset, length)
            if (count > 0) {
                total += count
                check(total <= manifest.bytes) { "Host runtime archive exceeds declared size" }
                digest.update(buffer, offset, count)
            }
            return count
        }

        fun requireMatch() {
            if (!closed) {
                val rest = ByteArray(256 * 1024)
                while (read(rest, 0, rest.size) >= 0) {
                    // counted and hashed by read()
                }
            }
            check(total == manifest.bytes && digest.digest().joinToString("") { "%02x".format(it) } == manifest.sha256) {
                "Host runtime checksum mismatch"
            }
        }

        override fun close() {
            closed = true
            input.close()
        }
    }

    fun installed(manifest: Manifest): File {
        check(!Files.isSymbolicLink(parent.toPath())) { "Host runtime parent is a symlink" }
        return File(parent, manifest.sha256).also { check(ready(it, manifest)) { "Host runtime is not prepared" } }
    }

    private fun ready(directory: File, manifest: Manifest): Boolean =
        !Files.isSymbolicLink(directory.toPath()) && REQUIRED.all { File(directory, it).isFile } &&
            File(directory, ID_FILE).takeIf { it.isFile }?.readText()?.trim() == manifest.sha256

    private fun remove(file: File) {
        if (!Files.exists(file.toPath(), NOFOLLOW_LINKS)) return
        Files.walkFileTree(file.toPath(), object : SimpleFileVisitor<Path>() {
            private fun allowOwnerAccess(path: Path): Boolean {
                val modes = Files.getPosixFilePermissions(path, NOFOLLOW_LINKS).toMutableSet()
                val changed = modes.addAll(setOf(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE,
                ))
                if (changed) Files.setPosixFilePermissions(path, modes)
                return changed
            }

            override fun preVisitDirectory(path: Path, attributes: BasicFileAttributes): FileVisitResult {
                allowOwnerAccess(path)
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(path: Path, error: IOException): FileVisitResult {
                if (error !is AccessDeniedException ||
                    !Files.isDirectory(path, NOFOLLOW_LINKS) || !allowOwnerAccess(path)) throw error
                Files.walkFileTree(path, this)
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(path: Path, attributes: BasicFileAttributes): FileVisitResult {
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
        const val MANIFEST_ASSET = "host-prefix.properties"
        private const val ID_FILE = ".omdroid-host-runtime-id"
        private const val MAX_ARCHIVE_BYTES = 512L * 1024 * 1024
        private const val MAX_EXPANDED_BYTES = 2L * 1024 * 1024 * 1024
        private val REQUIRED = listOf("bin/pulseaudio", "lib/pulseaudio/modules/module-aaudio-sink.so")
    }
}
