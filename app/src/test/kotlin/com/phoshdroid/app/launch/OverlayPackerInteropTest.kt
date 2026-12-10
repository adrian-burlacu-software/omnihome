package com.phoshdroid.app.launch

import com.phoshdroid.app.launch.OverlayOtaException.Reason
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * The other half of `rootfs/pack-overlay.sh`: its real output (Python tar, the zstd CLI, an `openssl`
 * signature) read by the app's own verifier and extractor, against the committed public key. It needs a
 * bundle made with the owner's private key, which is never in the repository, so it only runs when
 * `OMDROID_OVERLAY_INTEROP_DIR` names the packer's output directory:
 *
 *     OMDROID_OVERLAY_INTEROP_DIR=build/overlay-ota ./gradlew :app:testOmdroidDebugUnitTest --tests '*PackerInterop*'
 */
class OverlayPackerInteropTest {
    @TempDir
    lateinit var work: File

    private val dir: File? = System.getenv("OMDROID_OVERLAY_INTEROP_DIR")?.let(::File)?.takeIf { it.isDirectory }

    private val repoRoot: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "app/src/main/assets/${OverlayTrust.PUBLIC_KEY_ASSET}").isFile }

    private val verifier = OverlayReleaseVerifier(
        OverlayTrust.parseKeys(File(repoRoot, "app/src/main/assets/${OverlayTrust.PUBLIC_KEY_ASSET}").readText()),
    )

    @Test
    fun `the packer's manifest verifies under the committed key, and its bundle extracts and matches the source tree`() {
        assumeTrue(dir != null, "OMDROID_OVERLAY_INTEROP_DIR is not set")
        val manifest = File(dir, "overlay.json").readBytes()
        val signature = File(dir, "overlay.json.sig").readBytes()
        val release = verifier.verify(manifest, signature)

        val bundle = File(dir, release.bundle)
        assertEquals(release.size, bundle.length())
        assertEquals(release.sha256, OverlayOtaFixtures.sha256(bundle.readBytes()))

        val entries = OverlayBundle.extract(bundle, File(work, "staging"))
        assertTrue(entries.size > 100, "the real overlay has ${entries.size} files")
        val shipped = File(work, "staging/guest-overlay/etc/phoshdroid/start.sh").readBytes()
        assertArrayEquals(File(repoRoot, "rootfs/overlay/etc/phoshdroid/start.sh").readBytes(), shipped)
    }

    @Test
    fun `one flipped bit in the packer's signature or manifest is rejected`() {
        assumeTrue(dir != null, "OMDROID_OVERLAY_INTEROP_DIR is not set")
        val manifest = File(dir, "overlay.json").readBytes()
        val signature = File(dir, "overlay.json.sig").readBytes()
        val badSignature = signature.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        assertEquals(Reason.BAD_SIGNATURE, assertThrows<OverlayOtaException> { verifier.verify(manifest, badSignature) }.reason)
        val badManifest = manifest.copyOf().also { it[10] = (it[10].toInt() xor 1).toByte() }
        assertEquals(Reason.BAD_SIGNATURE, assertThrows<OverlayOtaException> { verifier.verify(badManifest, signature) }.reason)
    }
}
