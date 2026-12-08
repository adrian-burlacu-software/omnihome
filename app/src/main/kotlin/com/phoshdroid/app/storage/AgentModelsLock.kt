package com.phoshdroid.app.storage

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions

/**
 * Enforces kernel-checked POSIX read-only permissions on the app-private agent models directory
 * (`filesDir/models/agent`).
 *
 * Why POSIX DAC instead of a PRoot bind flag: Termux PRoot (`libproot.so` v5.1.107.102) has no
 * read-only bind option, and unrooted Android apps lack `CAP_SYS_ADMIN` / user namespaces for
 * kernel `mount(MS_BIND | MS_RDONLY)`. Because the app and every PRoot guest run under the same
 * unprivileged Android kernel UID (without `CAP_DAC_OVERRIDE`), removing write bits (`0555` on
 * directories, `0444` on files) causes the Linux kernel to reject all `open(O_WRONLY|O_RDWR|O_CREAT)`,
 * `unlink`, `rename`, `mkdir`, and `rm -rf` operations inside the guest with `EACCES`, while
 * `O_RDONLY` reads and `PROT_READ` `mmap` (used by `llama-server` and `vulkan_tf`) continue normally.
 *
 * Host-side model downloads and deletions must call [unlockForWrite] or [withWritable] around
 * mutations so the read-only lock is restored immediately afterwards.
 */
object AgentModelsLock {
    private val READ_ONLY_DIR_PERMS: Set<PosixFilePermission> =
        PosixFilePermissions.fromString("r-xr-xr-x")
    private val READ_ONLY_FILE_PERMS: Set<PosixFilePermission> =
        PosixFilePermissions.fromString("r--r--r--")
    private val WRITABLE_DIR_PERMS: Set<PosixFilePermission> =
        PosixFilePermissions.fromString("rwxr-xr-x")
    private val WRITABLE_FILE_PERMS: Set<PosixFilePermission> =
        PosixFilePermissions.fromString("rw-r--r--")

    /**
     * Ensures [modelsDir] exists (refusing symlinks) and locks it and its installed model entries
     * read-only (`0555` directories, `0444` files), skipping `.staging` if a host download is staged.
     */
    @Synchronized
    fun lockReadOnly(modelsDir: File) {
        val rootPath = modelsDir.toPath()
        check(!Files.isSymbolicLink(rootPath)) { "Agent models directory must not be a symlink" }
        if (!Files.exists(rootPath, NOFOLLOW_LINKS)) {
            check(modelsDir.mkdirs() || Files.isDirectory(rootPath, NOFOLLOW_LINKS)) {
                "Could not create agent models directory: ${modelsDir.path}"
            }
        }
        check(Files.isDirectory(rootPath, NOFOLLOW_LINKS)) {
            "Agent models path is not a directory: ${modelsDir.path}"
        }

        // Lock bottom-up (files first, directories in postVisitDirectory) so locking a parent
        // directory never interferes with visiting its descendants.
        Files.walkFileTree(
            rootPath,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(
                    dir: Path,
                    attrs: BasicFileAttributes,
                ): FileVisitResult {
                    if (dir != rootPath && dir.fileName?.toString() == STAGING_DIR_NAME) {
                        return FileVisitResult.SKIP_SUBTREE
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(
                    file: Path,
                    attrs: BasicFileAttributes,
                ): FileVisitResult {
                    if (attrs.isRegularFile) {
                        setPermsIfDifferent(file, READ_ONLY_FILE_PERMS)
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(
                    dir: Path,
                    exc: IOException?,
                ): FileVisitResult {
                    if (exc != null) throw exc
                    setPermsIfDifferent(dir, READ_ONLY_DIR_PERMS)
                    return FileVisitResult.CONTINUE
                }
            },
        )
    }

    /**
     * Restores owner write permissions (`0755` directories, `0644` files) across [modelsDir] so
     * host-side model installs, migrations or deletions can modify the tree. Never follows symlinks.
     */
    @Synchronized
    fun unlockForWrite(modelsDir: File) {
        val rootPath = modelsDir.toPath()
        if (!Files.exists(rootPath, NOFOLLOW_LINKS)) return
        check(!Files.isSymbolicLink(rootPath) && Files.isDirectory(rootPath, NOFOLLOW_LINKS)) {
            "Agent models path is not a real directory: ${modelsDir.path}"
        }

        // Unlock top-down so parent directories become writable before touching children.
        Files.walkFileTree(
            rootPath,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(
                    dir: Path,
                    attrs: BasicFileAttributes,
                ): FileVisitResult {
                    setPermsIfDifferent(dir, WRITABLE_DIR_PERMS)
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(
                    file: Path,
                    attrs: BasicFileAttributes,
                ): FileVisitResult {
                    if (attrs.isRegularFile) {
                        setPermsIfDifferent(file, WRITABLE_FILE_PERMS)
                    }
                    return FileVisitResult.CONTINUE
                }
            },
        )
    }

    /** Runs [block] with [modelsDir] writable and re-locks it read-only even if [block] throws. */
    @Synchronized
    fun <T> withWritable(
        modelsDir: File,
        block: () -> T,
    ): T {
        if (!Files.exists(modelsDir.toPath(), NOFOLLOW_LINKS)) {
            modelsDir.mkdirs()
        }
        unlockForWrite(modelsDir)
        return try {
            block()
        } finally {
            if (Files.isDirectory(modelsDir.toPath(), NOFOLLOW_LINKS)) {
                lockReadOnly(modelsDir)
            }
        }
    }

    /**
     * Returns true when [modelsDir] exists as a real directory and neither it nor any installed
     * subdirectory/regular file (excluding `.staging`) grants any write permission bit.
     */
    fun isReadOnly(modelsDir: File): Boolean {
        val rootPath = modelsDir.toPath()
        if (!Files.isDirectory(rootPath, NOFOLLOW_LINKS)) return false
        var readOnly = true
        Files.walkFileTree(
            rootPath,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(
                    dir: Path,
                    attrs: BasicFileAttributes,
                ): FileVisitResult {
                    if (dir != rootPath && dir.fileName?.toString() == STAGING_DIR_NAME) {
                        return FileVisitResult.SKIP_SUBTREE
                    }
                    if (hasWriteBit(dir)) {
                        readOnly = false
                        return FileVisitResult.TERMINATE
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(
                    file: Path,
                    attrs: BasicFileAttributes,
                ): FileVisitResult {
                    if (attrs.isRegularFile && hasWriteBit(file)) {
                        readOnly = false
                        return FileVisitResult.TERMINATE
                    }
                    return FileVisitResult.CONTINUE
                }
            },
        )
        return readOnly
    }

    private fun hasWriteBit(path: Path): Boolean {
        val perms = Files.getPosixFilePermissions(path, NOFOLLOW_LINKS)
        return PosixFilePermission.OWNER_WRITE in perms ||
            PosixFilePermission.GROUP_WRITE in perms ||
            PosixFilePermission.OTHERS_WRITE in perms
    }

    private fun setPermsIfDifferent(
        path: Path,
        desired: Set<PosixFilePermission>,
    ) {
        val current = Files.getPosixFilePermissions(path, NOFOLLOW_LINKS)
        if (current != desired) {
            Files.setPosixFilePermissions(path, desired)
        }
    }

    private const val STAGING_DIR_NAME = ".staging"
}
