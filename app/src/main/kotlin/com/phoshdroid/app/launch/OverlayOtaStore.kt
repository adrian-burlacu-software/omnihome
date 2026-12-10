package com.phoshdroid.app.launch

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Where the guest's `/etc/phoshdroid` files are read from at a cold start: the APK's own assets, or a
 * downloaded bundle that has been verified and has a higher generation than the APK ([OverlayOtaStore.Applied]).
 * [GuestOverlay.sync] writes whichever resolves, with the same size/checksum/mode logic either way.
 */
interface GuestOverlaySource {
    /** For logs and the settings status line: `apk`, or `ota <versionName> (<versionCode>)`. */
    val origin: String

    fun manifest(): List<GuestOverlay.Entry>

    fun open(path: String): InputStream
}

/**
 * The downloaded overlay on disk, under [root] (`filesDir/overlay-ota` in the app):
 *
 * - `current/`: the one verified bundle in use: `guest-overlay.manifest`, `guest-overlay/...`, and the
 *   signed `overlay.json` with its `overlay.json.sig`, which are checked again every time it is resolved;
 * - `stage/`: scratch for a download in progress, wiped at the start of every check;
 * - `retired/`: the previous `current/` for the instant of a swap;
 * - `status`: the last check's one-line outcome;
 * - `high-water-generation`: the highest generation ever promoted. It lives beside `current/`, not in it,
 *   and nothing but [raiseHighWater] writes it, so dropping a damaged, stale or untrusted bundle does not
 *   let a check go back to an older validly signed release (see [highWaterGeneration]).
 *
 * A new bundle replaces `current/` by one directory rename, only after it passed every check, so a
 * failure at any point leaves the previous overlay exactly as it was.
 */
class OverlayOtaStore(private val root: File) {
    class Status(val atMillis: Long, val text: String)

    /** The verified bundle in `current/`, readable as an overlay. */
    class Applied internal constructor(val release: OverlayRelease, private val dir: File) : GuestOverlaySource {
        override val origin: String get() = "ota ${release.versionName} (generation ${release.generation})"

        override fun manifest(): List<GuestOverlay.Entry> =
            File(dir, OverlayBundle.MANIFEST_FILE).inputStream().use(GuestOverlay::readManifest)

        override fun open(path: String): InputStream {
            require(GuestOverlay.validPath(path)) { "Invalid overlay path: $path" }
            return File(dir, "${OverlayBundle.TREE_DIR}/$path").inputStream()
        }
    }

    private val current get() = File(root, CURRENT)
    private val retired get() = File(root, RETIRED)

    /** One lock for the process: a sync reading `current/` and a promotion replacing it never overlap. */
    fun <T> exclusive(block: () -> T): T = LOCK.withLock(block)

    /** An empty `stage/` for one check; whatever an earlier, interrupted check left there is removed. */
    fun stagingDir(): File = File(root, STAGE).also {
        it.deleteRecursively()
        it.mkdirs()
    }

    fun cleanStage() {
        File(root, STAGE).deleteRecursively()
    }

    /**
     * The highest generation this device has ever promoted, or 0. Kept apart from `current/` so that
     * [discard] cannot lower it: a check refuses anything older than this, even when the bundle that
     * earned it is gone (corrupt, retired, signed by a key since rotated out). Only an app data wipe resets
     * it, and that wipes the guest the overlay was written into as well.
     */
    fun highWaterGeneration(): Int = exclusive {
        try {
            File(root, HIGH_WATER).takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: 0
        } catch (_: IOException) {
            0
        }
    }

    private fun raiseHighWater(generation: Int) = exclusive {
        if (generation <= highWaterGeneration()) return@exclusive
        root.mkdirs()
        val temp = File(root, "$HIGH_WATER.new")
        FileOutputStream(temp).use { out ->
            out.write("$generation\n".toByteArray())
            out.fd.sync()
        }
        if (!temp.renameTo(File(root, HIGH_WATER))) {
            temp.delete()
            throw IOException("Cannot record generation $generation")
        }
    }

    /**
     * Makes the fully verified [tree], of overlay [generation], the current overlay. The generation is
     * recorded first: if the swap then fails, the device has only forgotten to use a bundle, never
     * forgotten how new its overlay may be.
     */
    fun promote(tree: File, generation: Int) = exclusive {
        raiseHighWater(generation)
        retired.deleteRecursively()
        val hadCurrent = current.exists()
        if (hadCurrent && !current.renameTo(retired)) throw IOException("Cannot retire the current overlay")
        if (!tree.renameTo(current)) {
            if (hadCurrent) retired.renameTo(current)
            throw IOException("Cannot publish the new overlay")
        }
        retired.deleteRecursively()
    }

    fun discard() = exclusive {
        current.deleteRecursively()
        retired.deleteRecursively()
    }

    /**
     * The downloaded overlay to use for this install, or null for the APK's own. It is used only if its
     * signature still verifies, its generation is above the APK's baseline generation, the app is new
     * enough for it ([OverlayRelease.minAppVersionCode]), and every file it lists is there at the listed
     * size; anything else removes it, so a stale or damaged copy costs one re-download rather than a
     * failed start (the [highWaterGeneration] survives the removal). The file contents are checked again by
     * [GuestOverlay.sync] as it copies them.
     */
    fun resolve(verifier: OverlayReleaseVerifier, install: OverlayInstall, log: (String) -> Unit = {}): Applied? = exclusive {
        // A crash between the two renames of a promotion leaves only `retired/`; put it back.
        if (!current.exists() && retired.isDirectory) retired.renameTo(current)
        if (!current.isDirectory) return@exclusive null
        try {
            val release = verifier.verify(
                readCapped(File(current, RELEASE_FILE), OverlayRelease.MAX_MANIFEST_BYTES),
                readCapped(File(current, SIGNATURE_FILE), OverlayRelease.MAX_SIGNATURE_BYTES),
            )
            when {
                release.generation <= install.baselineGeneration -> {
                    log("overlay-ota: stored generation ${release.generation} is not above this app's ${install.baselineGeneration}; removed")
                    discard()
                    null
                }
                release.minAppVersionCode > install.versionCode -> {
                    log("overlay-ota: stored ${release.versionName} needs app ${release.minAppVersionCode}; removed")
                    discard()
                    null
                }
                else -> Applied(release, current).also { applied ->
                    for (entry in applied.manifest()) {
                        require(entry.path.startsWith(OverlayBundle.GUEST_PREFIX)) { "${entry.path} is outside ${OverlayBundle.GUEST_PREFIX}" }
                        val file = File(current, "${OverlayBundle.TREE_DIR}/${entry.path}")
                        require(file.isFile && file.length() == entry.size) { "${entry.path} is missing or the wrong size" }
                    }
                    // A high-water file that was lost while its bundle survived is put back.
                    raiseHighWater(release.generation)
                }
            }
        } catch (e: Exception) {
            log("overlay-ota: stored overlay unusable, removed: ${e.message}")
            discard()
            null
        }
    }

    fun recordStatus(atMillis: Long, text: String) {
        try {
            root.mkdirs()
            File(root, STATUS).writeText("$atMillis\t${text.replace('\n', ' ').replace('\t', ' ')}\n")
        } catch (_: IOException) {
            // The status line is a courtesy; losing it never matters.
        }
    }

    fun lastStatus(): Status? = try {
        File(root, STATUS).takeIf { it.isFile }?.readText()?.trimEnd('\n')?.split('\t', limit = 2)?.let { parts ->
            if (parts.size == 2) parts[0].toLongOrNull()?.let { Status(it, parts[1]) } else null
        }
    } catch (_: IOException) {
        null
    }

    private fun readCapped(file: File, max: Int): ByteArray {
        require(file.isFile && file.length() <= max) { "${file.name} is missing or too large" }
        return file.readBytes()
    }

    companion object {
        const val CURRENT = "current"
        const val STAGE = "stage"
        const val RETIRED = "retired"
        const val STATUS = "status"
        const val HIGH_WATER = "high-water-generation"
        const val RELEASE_FILE = OverlayRelease.MANIFEST_ASSET
        const val SIGNATURE_FILE = OverlayRelease.SIGNATURE_ASSET
        private val LOCK = ReentrantLock()
    }
}

/**
 * The cold-start overlay sync with its source resolved: the downloaded bundle when there is a verified
 * newer one, the APK's assets otherwise. Nothing here is fatal for the downloaded side: if the bundle
 * cannot be used or fails while it is being copied, it is discarded and the APK's overlay is synced
 * instead (which also puts back any file the failed attempt had already replaced), so a bad download
 * can never leave the guest on scripts that are neither the previous overlay nor the APK's.
 */
object GuestOverlaySync {
    class Result(
        /** [GuestOverlaySource.origin] of the source that was written. */
        val origin: String,
        val changed: List<String>,
        /** Set when a downloaded bundle was abandoned for the APK's overlay, and why. */
        val fellBackBecause: String?,
    )

    fun run(
        guestRoot: File,
        apk: GuestOverlaySource,
        ota: OverlayOtaStore?,
        verifier: OverlayReleaseVerifier?,
        install: OverlayInstall,
        log: (String) -> Unit = {},
    ): Result {
        if (ota == null || verifier == null || !verifier.hasTrustRoot) {
            return Result(apk.origin, GuestOverlay.sync(apk, guestRoot), null)
        }
        return ota.exclusive {
            var fellBackBecause: String? = null
            val remote = ota.resolve(verifier, install, log)
            if (remote != null) {
                try {
                    return@exclusive Result(remote.origin, GuestOverlay.sync(remote, guestRoot), null)
                } catch (e: Exception) {
                    fellBackBecause = "${remote.origin} could not be applied: ${e.message}"
                    log("overlay-ota: $fellBackBecause; using the APK overlay")
                    ota.discard()
                }
            }
            Result(apk.origin, GuestOverlay.sync(apk, guestRoot), fellBackBecause)
        }
    }
}
