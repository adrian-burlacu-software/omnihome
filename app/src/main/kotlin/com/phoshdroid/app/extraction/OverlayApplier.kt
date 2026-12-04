package com.phoshdroid.app.extraction

import com.phoshdroid.app.storage.GuestTree
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.FileSystemException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

/**
 * Applies one delta overlay, `rootfs-<versionCode>.tar.zst`, to an extracted guest
 * tree (docs/omarchy/image-updates-formats.md, sections 2 and 4).
 *
 * Two passes over the re-openable asset:
 *
 * 1. Read `./.omdroid/remove.txt`, sum the regular members and hash each one. An
 *    overlay the free space cannot take (that sum plus 20%) is refused here, before
 *    the tree is touched, and so is an archive that is not an overlay (no removal
 *    list) or does not decode.
 * 2. Write the members through the same [AssetExtractor] loop the full image uses
 *    (symlinks, hard-link copies, the keep-existing rule for the guest home), with
 *    the overlay's own `.omdroid/` metadata left out. Then delete the removal list,
 *    children before parents, never under the guest home; a directory only when it
 *    is empty.
 *
 * Rollback: anything a member replaces, or the removal list deletes, other than a
 * directory, is moved to `.omdroid/backup/<versionCode>/<path>` first ([OverlayBackup]).
 * The first backup of a path wins, and a member whose bytes, exec bit or link
 * target already match the tree is not written at all, so applying the same overlay
 * twice changes nothing, backups included.
 *
 * A member also replaces an entry of another type: an old symlink is moved aside
 * rather than written through (the extractor's plain write would follow it), and an
 * old directory where the image now has a file loses its listed children first.
 */
class OverlayApplier internal constructor(private val extractor: AssetExtractor) {

    constructor() : this(AssetExtractor())

    sealed interface Outcome {
        /** Every member written and every removal done; the caller stamps the overlay. */
        data object Applied : Outcome

        /** The tree was not touched: the overlay needs [requiredBytes] and [availableBytes] are free. */
        data class NoSpace(val requiredBytes: Long, val availableBytes: Long) : Outcome

        /** The apply stopped; the caller leaves the overlay out of the stamp so the next launch retries it. */
        data class Failed(val cause: Throwable) : Outcome
    }

    /**
     * Never throws: an exception, or a decoder whose native library fails to load,
     * becomes [Outcome.Failed]. [log] gets one line per path the apply left alone.
     */
    fun apply(
        open: () -> InputStream,
        treeDir: File,
        versionCode: Long,
        keepExisting: (String) -> Boolean,
        availableBytes: Long,
        onProgress: (Int) -> Unit,
        log: (String) -> Unit = {},
    ): Outcome =
        try {
            val scan = scan(open)
            val required = requiredBytes(scan.regularBytes)
            if (availableBytes < required) {
                Outcome.NoSpace(required, availableBytes)
            } else {
                val tree = Tree(treeDir, versionCode, log)
                open().use { input ->
                    extractor.extract(input, -1L, treeDir, keepExisting, onProgress, Members(tree, scan, keepExisting))
                }
                if (extractor.skippedLinks > 0) {
                    log("overlay $versionCode: ${extractor.skippedLinks} link member(s) not materialised")
                }
                // Children before parents, so a removed directory is empty by the time it comes up.
                scan.removals.sortedDescending().forEach(tree::remove)
                Outcome.Applied
            }
        } catch (e: Exception) {
            Outcome.Failed(e)
        } catch (e: LinkageError) {
            Outcome.Failed(e)
        }

    /** What pass 1 learns before anything is written. */
    private class Scan(
        /** `remove.txt`, as tree-relative paths. */
        val removals: List<String>,
        /** The regular members' sizes, summed. */
        val regularBytes: Long,
        /** Each regular member's sha256, by tree-relative path. */
        val digests: Map<String, String>,
    )

    private fun scan(open: () -> InputStream): Scan {
        var removals: List<String>? = null
        var regularBytes = 0L
        val digests = HashMap<String, String>()
        val buffer = ByteArray(BUFFER_BYTES)
        open().use { raw ->
            TarArchiveInputStream(extractor.decompress(BufferedInputStream(raw))).use { tar ->
                var entry = tar.nextEntry
                while (entry != null) {
                    val path = treePath(entry.name)
                    if (path == REMOVE_LIST) {
                        removals =
                            String(tar.readBytes(), Charsets.UTF_8)
                                .lineSequence()
                                .map { it.trimEnd('\r') }
                                .filter { it.isNotBlank() }
                                .map { treePath(it) }
                                .toList()
                    } else if (!isMetadata(path) && !entry.isDirectory && !entry.isSymbolicLink && !entry.isLink) {
                        regularBytes += entry.size
                        val digest = MessageDigest.getInstance("SHA-256")
                        while (true) {
                            val read = tar.read(buffer)
                            if (read < 0) break
                            digest.update(buffer, 0, read)
                        }
                        digests[path] = digest.digest().toHex()
                    }
                    entry = tar.nextEntry
                }
            }
        }
        val list = removals ?: throw IOException("not an overlay: no ./$REMOVE_LIST member")
        return Scan(list, regularBytes, digests)
    }

    /** Pass 2's rule for each member, on top of the extractor's own. */
    private class Members(
        private val tree: Tree,
        private val scan: Scan,
        private val keepExisting: (String) -> Boolean,
    ) : MemberHooks {

        override fun skip(name: String): Boolean = isMetadata(treePath(name))

        override fun beforeWrite(entry: TarArchiveEntry, file: File, kind: MemberKind): Boolean {
            val path = file.toPath()
            val existing = attributes(path) ?: return true
            // The guest home keeps whatever the user has there, of any type.
            if (keepExisting(entry.name)) return false
            val relative = treePath(entry.name)
            if (existing.isDirectory) {
                return kind == MemberKind.DIRECTORY || tree.clearDirectory(relative, scan.removals)
            }
            if (kind != MemberKind.DIRECTORY && unchanged(entry, file, existing, kind, relative)) return false
            tree.moveAside(relative, path)
            return true
        }

        private fun unchanged(
            entry: TarArchiveEntry,
            file: File,
            existing: BasicFileAttributes,
            kind: MemberKind,
            relative: String,
        ): Boolean =
            when (kind) {
                MemberKind.SYMLINK ->
                    existing.isSymbolicLink && Files.readSymbolicLink(file.toPath()).toString() == entry.linkName
                MemberKind.FILE ->
                    existing.isRegularFile &&
                        existing.size() == entry.size &&
                        file.canExecute() == (entry.mode and EXEC_BITS != 0) &&
                        sha256(file) == scan.digests[relative]
                MemberKind.HARD_LINK -> {
                    val target = File(tree.root, entry.linkName)
                    existing.isRegularFile &&
                        target.isFile &&
                        existing.size() == target.length() &&
                        file.canExecute() == target.canExecute() &&
                        sha256(file) == sha256(target)
                }
                MemberKind.DIRECTORY -> true
            }
    }

    /** Backups and removals, both confined to the tree. */
    private class Tree(val root: File, private val versionCode: Long, private val log: (String) -> Unit) {
        private val backupRoot: Path = OverlayBackup.dir(root, versionCode).toPath()
        private val realRoot: Path by lazy { root.toPath().toRealPath() }

        /** Moves the entry at [path] into this overlay's backup, leaving [path] absent; the first backup wins. */
        fun moveAside(relative: String, path: Path) {
            val backup = backupRoot.resolve(relative)
            if (attributes(backup) != null) {
                Files.delete(path)
            } else {
                Files.createDirectories(backup.parent)
                Files.move(path, backup)
            }
        }

        /** Deletes one removal-list path; a directory only when it is empty. Absent paths are a no-op. */
        fun remove(relative: String) {
            if (!isSafe(relative)) {
                log("overlay $versionCode: ignored removal of '$relative'")
                return
            }
            if (isProtected(relative)) {
                log("overlay $versionCode: kept /$relative (guest home)")
                return
            }
            val path = File(root, relative).toPath()
            val existing = attributes(path) ?: return
            if (!insideTree(path)) {
                log("overlay $versionCode: kept /$relative (resolves outside the tree)")
                return
            }
            if (existing.isDirectory) {
                try {
                    Files.delete(path)
                } catch (_: DirectoryNotEmptyException) {
                    log("overlay $versionCode: kept /$relative (directory not empty)")
                }
            } else {
                moveAside(relative, path)
            }
        }

        /**
         * Makes room for a file or link where the tree has a directory: the removal
         * list names the directory's old children, so they go now rather than after
         * the writes. False when the directory still holds something unlisted; the
         * member is then skipped and the directory kept.
         */
        fun clearDirectory(relative: String, removals: List<String>): Boolean {
            val prefix = "$relative/"
            removals.filter { it.startsWith(prefix) }.sortedDescending().forEach { remove(it) }
            return try {
                Files.delete(File(root, relative).toPath())
                true
            } catch (_: DirectoryNotEmptyException) {
                log("overlay $versionCode: kept /$relative (the image replaces a directory that still holds files)")
                false
            }
        }

        /** Guest-absolute symlinks resolve against the host, so a path under one is not the guest's. */
        private fun insideTree(path: Path): Boolean {
            val parent = path.parent ?: return false
            return try {
                parent.toRealPath().startsWith(realRoot)
            } catch (_: IOException) {
                false
            }
        }
    }

    internal companion object {
        /** The overlay's metadata directory inside the archive; never extracted. */
        const val META = ".omdroid"
        const val REMOVE_LIST = "$META/remove.txt"

        /** Uncompressed size plus 20% (contract, section 4), rounded up. */
        fun requiredBytes(regularBytes: Long): Long = regularBytes + (regularBytes + 4) / 5

        private const val EXEC_BITS = 0b001_001_001
        private const val BUFFER_BYTES = 256 * 1024
        private val GUEST_HOME: String = GuestTree.DEFAULT_HOME.trim('/')

        /** A tar member name or a removal-list line as a path relative to the tree root. */
        fun treePath(name: String): String {
            var path = name
            while (path.startsWith("./")) path = path.substring(2)
            return path.trim('/')
        }

        /** The overlay's own files and the stamp: never written or deleted by an apply. */
        fun isMetadata(relative: String): Boolean =
            relative == META || relative.startsWith("$META/") || relative == GuestImageStamp.FILE_NAME

        private fun isSafe(relative: String): Boolean =
            relative.isNotEmpty() && relative.split('/').none { it.isEmpty() || it == "." || it == ".." }

        private fun isProtected(relative: String): Boolean =
            relative == GUEST_HOME || relative.startsWith("$GUEST_HOME/") || isMetadata(relative)

        /** Without following a link; null when nothing is there, including under a parent that is now a file. */
        private fun attributes(path: Path): BasicFileAttributes? =
            try {
                Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            } catch (_: NoSuchFileException) {
                null
            } catch (e: FileSystemException) {
                // ENOTDIR has no subclass of its own: a removal-list child of a
                // directory this overlay just turned into a file. Anything else is real.
                val parent = path.parent
                if (parent != null && !Files.isDirectory(parent)) null else throw e
            }

        private fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().toHex()
        }
    }
}

/**
 * The rollback copies [OverlayApplier] leaves at `<tree>/.omdroid/backup/<versionCode>/`.
 *
 * The launchers prune once a session is up (the desktop's ready marker, the
 * engine answering in TensorFold mode), keeping only the newest applied overlay's
 * directory ([newestApplied]): a session that came up proves the older ones are
 * not needed, and the newest is the one release a restore would go back to.
 */
object OverlayBackup {
    /** Under the overlay metadata directory the manifest never names. */
    const val ROOT = ".omdroid/backup"

    fun dir(treeDir: File, versionCode: Long): File = File(treeDir, "$ROOT/$versionCode")

    /**
     * Deletes every backup directory whose versionCode is not in [keep] (and
     * anything else under the backup root), removing symlinks inside rather than
     * following them. Returns the versions removed; one that cannot be deleted is
     * left for the next prune.
     */
    fun prune(treeDir: File, keep: Set<Long>): List<Long> {
        val entries = File(treeDir, ROOT).listFiles() ?: return emptyList()
        val removed = ArrayList<Long>()
        for (entry in entries) {
            val version = entry.name.toLongOrNull()
            if (version != null && version in keep) continue
            try {
                deleteTree(entry.toPath())
                if (version != null) removed += version
            } catch (_: IOException) {
                // Left for the next prune.
            }
        }
        return removed.sorted()
    }

    /** The newest overlay the tree's stamp lists, as a [prune] keep set; empty when none. */
    fun newestApplied(treeDir: File): Set<Long> =
        setOfNotNull(GuestImageStamp.read(File(treeDir, GuestImageStamp.FILE_NAME))?.overlays?.maxOrNull())

    /** `rm -r` that never follows a link: [Files.walkFileTree] without FOLLOW_LINKS reports links as files. */
    private fun deleteTree(root: Path) {
        Files.walkFileTree(
            root,
            object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    Files.delete(file)
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                    if (exc != null) throw exc
                    Files.delete(dir)
                    return FileVisitResult.CONTINUE
                }
            },
        )
    }
}
