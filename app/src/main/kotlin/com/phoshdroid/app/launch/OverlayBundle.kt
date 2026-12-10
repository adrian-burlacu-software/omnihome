package com.phoshdroid.app.launch

import com.github.luben.zstd.ZstdInputStream
import com.phoshdroid.app.launch.OverlayOtaException.Reason
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * Unpacks a downloaded `overlay-<versionName>-<versionCode>.tar.zst` into a staging directory and proves
 * it is exactly what its own `guest-overlay.manifest` says, before anything is allowed near the guest.
 *
 * The layout is the one the APK carries as assets: `guest-overlay.manifest` and
 * `guest-overlay/etc/phoshdroid/...`. A member is accepted only when it is a plain file (or a directory)
 * whose name is valid under the same rule [GuestOverlay] applies to its own manifest, and the file lies
 * under `etc/phoshdroid/`, the only part of the guest an overlay has ever written. That is stricter than
 * the APK's overlay: a signed bundle cannot reach `etc/passwd` or `usr/bin` even by mistake. Symlinks,
 * hard links, devices, absolute names, `..` and `.` segments, backslashes, control characters and
 * duplicates are refused, and the member count and expanded size are capped so a small download cannot
 * fill the disk. The extraction never writes outside [staging]: nothing is written until the name passed.
 */
object OverlayBundle {
    const val TREE_DIR = GuestOverlay.ASSET_ROOT
    const val MANIFEST_FILE = GuestOverlay.MANIFEST_ASSET
    const val GUEST_PREFIX = "etc/phoshdroid/"

    const val MAX_ENTRIES = 5_000
    const val MAX_EXPANDED_BYTES = 512L * 1024 * 1024

    class Limits(val maxEntries: Int = MAX_ENTRIES, val maxExpandedBytes: Long = MAX_EXPANDED_BYTES)

    /** [archive] is the whole `.tar.zst`; its checksum has already been checked against the signed manifest. */
    fun extract(archive: File, staging: File, limits: Limits = Limits()): List<GuestOverlay.Entry> =
        try {
            archive.inputStream().buffered().use { raw -> ZstdInputStream(raw).use { extractTar(it, staging, limits) } }
        } catch (e: IOException) {
            throw OverlayOtaException(Reason.BAD_BUNDLE, "Overlay bundle is not a readable archive: ${e.message}", e)
        }

    internal fun extractTar(tarStream: InputStream, staging: File, limits: Limits = Limits()): List<GuestOverlay.Entry> {
        staging.mkdirs()
        val stagingRoot = staging.canonicalFile
        val names = HashSet<String>()
        var members = 0
        var expanded = 0L
        TarArchiveInputStream(tarStream).use { tar ->
            while (true) {
                val member = tar.nextEntry ?: break
                if (++members > limits.maxEntries) throw unsafe("more than ${limits.maxEntries} members")
                val name = member.name
                requireCleanName(name)
                if (member.linkFlag == TarConstants.LF_DIR) {
                    requireDirectoryName(name.trimEnd('/'))
                    continue
                }
                if (member.linkFlag != TarConstants.LF_NORMAL && member.linkFlag != TarConstants.LF_OLDNORM) {
                    throw unsafe("$name is not a plain file")
                }
                requireFileName(name)
                if (!names.add(name)) throw unsafe("$name appears twice")
                if (member.size < 0 || member.size > limits.maxExpandedBytes - expanded) throw unsafe("$name is too large")
                val target = File(stagingRoot, name)
                val parent = checkNotNull(target.parentFile)
                parent.mkdirs()
                if (!target.canonicalFile.toPath().startsWith(stagingRoot.toPath())) throw unsafe("$name leaves the staging directory")
                var copied = 0L
                FileOutputStream(target).use { out ->
                    val buffer = ByteArray(65536)
                    while (true) {
                        val count = tar.read(buffer)
                        if (count < 0) break
                        copied += count
                        if (copied > member.size) throw unsafe("$name is longer than its header says")
                        out.write(buffer, 0, count)
                    }
                }
                if (copied != member.size) throw OverlayOtaException(Reason.BAD_BUNDLE, "$name is truncated")
                expanded += copied
            }
        }
        return verifyAgainstManifest(stagingRoot, names)
    }

    private fun verifyAgainstManifest(stagingRoot: File, files: Set<String>): List<GuestOverlay.Entry> {
        val manifestFile = File(stagingRoot, MANIFEST_FILE)
        if (MANIFEST_FILE !in files) throw OverlayOtaException(Reason.BAD_BUNDLE, "Overlay bundle has no $MANIFEST_FILE")
        val entries = try {
            manifestFile.inputStream().use(GuestOverlay::readManifest)
        } catch (e: IllegalArgumentException) {
            throw OverlayOtaException(Reason.BAD_BUNDLE, "Overlay bundle manifest is malformed", e)
        }
        if (entries.isEmpty()) throw OverlayOtaException(Reason.BAD_BUNDLE, "Overlay bundle lists no files")
        for (entry in entries) {
            if (!entry.path.startsWith(GUEST_PREFIX)) throw unsafe("manifest names ${entry.path}, outside $GUEST_PREFIX")
        }
        val listed = entries.map { "$TREE_DIR/${it.path}" }.toSet()
        val extra = (files - MANIFEST_FILE) - listed
        if (extra.isNotEmpty()) throw OverlayOtaException(Reason.BAD_BUNDLE, "Overlay bundle carries ${extra.first()} that its manifest does not list")
        for (entry in entries) {
            val file = File(stagingRoot, "$TREE_DIR/${entry.path}")
            if (!file.isFile) throw OverlayOtaException(Reason.BAD_BUNDLE, "Overlay bundle lacks ${entry.path}")
            if (file.length() != entry.size || GuestOverlay.sha256Of(file) != entry.sha256) {
                throw OverlayOtaException(Reason.BAD_BUNDLE, "Overlay bundle file ${entry.path} does not match its manifest")
            }
        }
        return entries
    }

    private fun requireCleanName(name: String) {
        if (name.isEmpty() || name.any { it < ' ' || it == '\\' || it == '\u007f' }) throw unsafe("member name has a control character or backslash")
    }

    private fun requireFileName(name: String) {
        if (name == MANIFEST_FILE) return
        val rest = name.removePrefix("$TREE_DIR/")
        if (rest == name || !GuestOverlay.validPath(rest) || !rest.startsWith(GUEST_PREFIX)) {
            throw unsafe("$name is not a valid overlay path")
        }
    }

    private fun requireDirectoryName(name: String) {
        if (name == TREE_DIR) return
        val rest = name.removePrefix("$TREE_DIR/")
        if (rest == name || !GuestOverlay.validPath(rest)) throw unsafe("$name is not a valid overlay directory")
    }

    private fun unsafe(message: String) = OverlayOtaException(Reason.UNSAFE_BUNDLE, "Unsafe overlay bundle: $message")
}
