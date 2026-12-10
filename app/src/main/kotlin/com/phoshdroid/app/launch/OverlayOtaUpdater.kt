package com.phoshdroid.app.launch

import com.phoshdroid.app.launch.OverlayOtaException.Reason
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * Where the three release assets come from. The Android edge is [HttpOverlayFetcher]; the tests use a map.
 * An asset that is not there throws [Reason.NOT_PUBLISHED]; anything else that goes wrong before the first
 * byte throws [Reason.NETWORK].
 */
fun interface OverlayFetcher {
    fun open(name: String, maxBytes: Long): InputStream
}

/**
 * One "check for a guest-script update": fetch the signed manifest, check the signature, decide whether
 * the release is newer and usable, download the bundle, check its size and SHA-256 against the signed
 * manifest, unpack and verify it in staging, and only then make it the current overlay. The files reach
 * the guest at the next cold start, when [GuestOverlaySync] writes them with the same code that writes the
 * APK's overlay.
 *
 * [check] never throws and never changes the current overlay except by the final promotion: a missing
 * release, a 404, a bad signature, a short download or a checksum mismatch all return [Outcome.Failed] with
 * the previous overlay still in place.
 */
class OverlayOtaUpdater(
    private val store: OverlayOtaStore,
    private val verifier: OverlayReleaseVerifier,
    private val fetcher: OverlayFetcher,
    private val install: OverlayInstall,
    private val clock: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = {},
) {
    sealed interface Outcome {
        /** The one-line status the settings screen shows. */
        val text: String

        /** [files] verified files are now the current overlay; the guest gets them at its next start. */
        data class Updated(val release: OverlayRelease, val files: Int) : Outcome {
            override val text: String
                get() = "Guest scripts ${release.versionName} (generation ${release.generation}) downloaded and verified. They apply at the next desktop start."
        }

        data class UpToDate(val latest: OverlayRelease) : Outcome {
            override val text: String get() = "Guest scripts are up to date (generation ${latest.generation}, ${latest.versionName})."
        }

        data class Failed(val reason: Reason, val detail: String) : Outcome {
            override val text: String
                get() = when (reason) {
                    Reason.NOT_PUBLISHED -> "No guest-script update is published."
                    Reason.NETWORK -> "Could not reach the update server ($detail). Nothing changed."
                    Reason.NO_TRUST_ROOT -> "This build has no update signing key, so guest-script updates are off."
                    Reason.BAD_SIGNATURE -> "Update rejected: its signature does not verify. Nothing changed."
                    Reason.BAD_RELEASE -> "Update rejected: its manifest is not valid. Nothing changed."
                    Reason.APP_TOO_OLD, Reason.OLDER_GENERATION -> "$detail Nothing changed."
                    Reason.BAD_DOWNLOAD -> "Update rejected: the download did not match its signed checksum. Nothing changed."
                    Reason.UNSAFE_BUNDLE, Reason.BAD_BUNDLE -> "Update rejected: the bundle failed verification. Nothing changed."
                    Reason.IO -> "Could not store the update ($detail). Nothing changed."
                }
        }
    }

    fun check(): Outcome {
        val outcome = try {
            run()
        } catch (e: OverlayOtaException) {
            Outcome.Failed(e.reason, e.message ?: e.reason.name)
        } catch (e: IOException) {
            Outcome.Failed(Reason.IO, e.message ?: "I/O error")
        } catch (e: RuntimeException) {
            Outcome.Failed(Reason.IO, e.message ?: e.javaClass.simpleName)
        } finally {
            store.cleanStage()
        }
        log("overlay-ota: ${outcome.text}" + ((outcome as? Outcome.Failed)?.let { " [${it.reason}: ${it.detail}]" } ?: ""))
        store.recordStatus(clock(), outcome.text)
        return outcome
    }

    private fun run(): Outcome {
        val stage = store.stagingDir()
        val manifest = readBounded(OverlayRelease.MANIFEST_ASSET, OverlayRelease.MAX_MANIFEST_BYTES.toLong())
        val signature = readBounded(OverlayRelease.SIGNATURE_ASSET, OverlayRelease.MAX_SIGNATURE_BYTES.toLong())
        // Signature first, parse second: nothing below reads a field from an unsigned document.
        val release = verifier.verify(manifest, signature)

        // Only the generation orders overlays. `have` is what this device runs now (the APK's baseline or the
        // verified downloaded bundle); `seen` is the most it has ever had, which outlives a dropped bundle.
        val have = maxOf(install.baselineGeneration, store.resolve(verifier, install, log)?.release?.generation ?: 0)
        val seen = maxOf(have, store.highWaterGeneration(verifier))
        if (release.generation < seen) {
            throw OverlayOtaException(
                Reason.OLDER_GENERATION,
                "Update refused: generation ${release.generation} is older than generation $seen, which this device already has had.",
            )
        }
        if (release.generation == have) return Outcome.UpToDate(release)
        // A pure floor on the installed app, nothing to do with which overlay is newer.
        if (release.minAppVersionCode > install.versionCode) {
            throw OverlayOtaException(
                Reason.APP_TOO_OLD,
                "Guest scripts ${release.versionName} need app version ${release.minAppVersionCode} or newer " +
                    "(this is ${install.versionCode}); update the app.",
            )
        }

        val archive = File(stage, "bundle.tar.zst")
        download(release, archive)
        val tree = File(stage, "tree")
        val entries = OverlayBundle.extract(archive, tree)
        // The signed manifest and its signature travel with the files, so every cold start can verify again.
        File(tree, OverlayOtaStore.RELEASE_FILE).writeBytes(manifest)
        File(tree, OverlayOtaStore.SIGNATURE_FILE).writeBytes(signature)
        store.promote(tree, release, verifier)
        return Outcome.Updated(release, entries.size)
    }

    private fun readBounded(name: String, max: Long): ByteArray {
        val input = fetcher.open(name, max)
        try {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (out.size() + count > max) throw OverlayOtaException(Reason.BAD_RELEASE, "$name is larger than $max bytes")
                out.write(buffer, 0, count)
            }
            return out.toByteArray()
        } catch (e: IOException) {
            throw OverlayOtaException(Reason.NETWORK, "$name: ${e.message}", e)
        } finally {
            input.close()
        }
    }

    /** Streams the bundle to [target], requiring exactly the signed size and the signed SHA-256. */
    private fun download(release: OverlayRelease, target: File) {
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        val input = fetcher.open(release.bundle, release.size)
        try {
            FileOutputStream(target).use { out ->
                val buffer = ByteArray(65536)
                while (true) {
                    val count = try {
                        input.read(buffer)
                    } catch (e: IOException) {
                        throw OverlayOtaException(Reason.NETWORK, "${release.bundle}: ${e.message}", e)
                    }
                    if (count < 0) break
                    total += count
                    if (total > release.size) throw OverlayOtaException(Reason.BAD_DOWNLOAD, "${release.bundle} is longer than its signed size")
                    digest.update(buffer, 0, count)
                    out.write(buffer, 0, count)
                }
            }
        } finally {
            input.close()
        }
        if (total != release.size) {
            throw OverlayOtaException(Reason.BAD_DOWNLOAD, "${release.bundle} is truncated: $total of ${release.size} bytes")
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (actual != release.sha256) {
            throw OverlayOtaException(Reason.BAD_DOWNLOAD, "${release.bundle} checksum $actual is not the signed ${release.sha256}")
        }
    }
}

/** The settings screen's status line, and when an automatic check may run. */
object OverlayOtaStatus {
    /** Automatic checks run at most this often; the explicit action always checks. */
    const val AUTO_INTERVAL_MS = 6L * 60 * 60 * 1000

    fun summary(applied: OverlayRelease?, builtIn: String, last: OverlayOtaStore.Status?, nowMillis: Long): String {
        val active = if (applied != null) {
            "Guest scripts: ${applied.versionName} (generation ${applied.generation}), downloaded."
        } else {
            "Guest scripts: built into this app ($builtIn)."
        }
        val check = last?.let { "${it.text} (${age(nowMillis - it.atMillis)})" } ?: "Not checked yet."
        return "$active $check"
    }

    fun autoCheckDue(last: OverlayOtaStore.Status?, nowMillis: Long): Boolean =
        last == null || nowMillis - last.atMillis !in 0 until AUTO_INTERVAL_MS

    private fun age(ms: Long): String = when {
        ms < 60_000 -> "just now"
        ms < 3_600_000 -> "${ms / 60_000} min ago"
        ms < 86_400_000 -> "${ms / 3_600_000} h ago"
        else -> "${ms / 86_400_000} d ago"
    }
}
