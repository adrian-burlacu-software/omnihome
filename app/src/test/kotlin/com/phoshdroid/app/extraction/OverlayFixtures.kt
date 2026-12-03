package com.phoshdroid.app.extraction

import com.github.luben.zstd.ZstdOutputStream
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream

/** Overlay fixtures for the JVM tests: archives laid out as the packager writes them. */
internal object OverlayFixtures {

    /** Mirrors OsLinkCreator's `ln -sf` behaviour without android.system.Os. */
    class NioLinkCreator : LinkCreator {
        override fun create(target: String, link: String) {
            val path = Paths.get(link)
            path.parent?.let { Files.createDirectories(it) }
            Files.deleteIfExists(path)
            Files.createSymbolicLink(path, Paths.get(target))
        }
    }

    sealed interface Member {
        data class Regular(val name: String, val content: String, val mode: Int = 0b110_100_100) : Member

        data class Dir(val name: String) : Member

        data class Symlink(val name: String, val target: String) : Member

        data class HardLink(val name: String, val target: String) : Member
    }

    /** A `rootfs-<vc>.tar.zst`: `./.omdroid/remove.txt` first (one path per line), then [members]. */
    fun overlayTar(removals: List<String>, vararg members: Member, withRemoveList: Boolean = true): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZstdOutputStream(bytes).use { zstd ->
            TarArchiveOutputStream(zstd).use { tar ->
                tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                if (withRemoveList) {
                    putFile(tar, "./.omdroid/remove.txt", removals.joinToString("") { "$it\n" }.toByteArray(), 0b110_100_100)
                }
                for (member in members) {
                    when (member) {
                        is Member.Regular -> putFile(tar, member.name, member.content.toByteArray(), member.mode)
                        is Member.Dir -> {
                            tar.putArchiveEntry(TarArchiveEntry(member.name.trimEnd('/') + "/"))
                            tar.closeArchiveEntry()
                        }
                        is Member.Symlink -> {
                            val entry = TarArchiveEntry(member.name, TarConstants.LF_SYMLINK)
                            entry.linkName = member.target
                            tar.putArchiveEntry(entry)
                            tar.closeArchiveEntry()
                        }
                        is Member.HardLink -> {
                            val entry = TarArchiveEntry(member.name, TarConstants.LF_LINK)
                            entry.linkName = member.target
                            tar.putArchiveEntry(entry)
                            tar.closeArchiveEntry()
                        }
                    }
                }
            }
        }
        return bytes.toByteArray()
    }

    /** A gzipped base image with regular files only, like the old `rootfs.bin`. */
    fun baseTar(vararg files: Pair<String, String>): ByteArray {
        val bytes = ByteArrayOutputStream()
        GZIPOutputStream(bytes).use { gz ->
            TarArchiveOutputStream(gz).use { tar ->
                for ((name, content) in files) putFile(tar, name, content.toByteArray(), 0b110_100_100)
            }
        }
        return bytes.toByteArray()
    }

    private fun putFile(tar: TarArchiveOutputStream, name: String, content: ByteArray, mode: Int) {
        val entry = TarArchiveEntry(name)
        entry.size = content.size.toLong()
        entry.mode = 0x8000 or mode
        tar.putArchiveEntry(entry)
        tar.write(content)
        tar.closeArchiveEntry()
    }

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** Every entry under [root], identified by file bytes and exec bit, link target, or "dir". */
    fun snapshot(root: File): Map<String, String> {
        val result = sortedMapOf<String, String>()
        val rootPath: Path = root.toPath()
        Files.walk(rootPath).use { paths ->
            paths.forEach { path ->
                result[rootPath.relativize(path).toString()] =
                    when {
                        Files.isSymbolicLink(path) -> "link:" + Files.readSymbolicLink(path)
                        Files.isDirectory(path) -> "dir"
                        else -> "file:" + sha256(Files.readAllBytes(path)) + if (Files.isExecutable(path)) ":x" else ""
                    }
            }
        }
        return result
    }
}
