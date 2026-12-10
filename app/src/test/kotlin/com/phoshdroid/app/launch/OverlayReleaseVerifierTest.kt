package com.phoshdroid.app.launch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.security.KeyPairGenerator
import com.phoshdroid.app.launch.OverlayOtaException.Reason

class OverlayReleaseVerifierTest {
    private val signer = OverlayOtaFixtures.keyPair()
    private val verifier = OverlayReleaseVerifier(listOf(signer.public))
    private val bundle = OverlayOtaFixtures.tarZst(OverlayOtaFixtures.overlayMembers(mapOf("etc/phoshdroid/start.sh" to "echo hi\n")))
    private val manifest = OverlayOtaFixtures.releaseJson(bundle)

    private fun reasonOf(block: () -> Unit): Reason = assertThrows(OverlayOtaException::class.java, block).reason

    @Test
    fun `a valid signature over a valid manifest verifies and yields the signed fields`() {
        val release = verifier.verify(manifest, OverlayOtaFixtures.sign(manifest, signer.private))
        assertEquals("0.1.17", release.versionName)
        assertEquals(108, release.versionCode)
        assertEquals(5, release.generation)
        assertEquals(100, release.minAppVersionCode)
        assertEquals("overlay-0.1.17-108.tar.zst", release.bundle)
        assertEquals(OverlayOtaFixtures.sha256(bundle), release.sha256)
        assertEquals(bundle.size.toLong(), release.size)
    }

    @Test
    fun `a signature made with a different key is rejected`() {
        val stranger = OverlayOtaFixtures.keyPair()
        val forged = OverlayOtaFixtures.sign(manifest, stranger.private)
        assertEquals(Reason.BAD_SIGNATURE, reasonOf { verifier.verify(manifest, forged) })
    }

    @Test
    fun `a manifest edited after signing is rejected whichever field was changed`() {
        val signature = OverlayOtaFixtures.sign(manifest, signer.private)
        val text = manifest.toString(Charsets.UTF_8)
        val edits = listOf(
            // a newer versionCode label
            text.replace("\"versionCode\":108", "\"versionCode\":999").replace("-108.", "-999."),
            // a higher generation, the number that actually orders overlays
            text.replace("\"generation\":5", "\"generation\":500"),
            // a different bundle behind the same name
            text.replace(OverlayOtaFixtures.sha256(bundle), "0".repeat(64)),
            // a lowered floor
            text.replace("\"minAppVersionCode\":100", "\"minAppVersionCode\":0"),
            // a trailing byte is enough
            text + " ",
        )
        for (edited in edits) {
            assertTrue(edited != text)
            assertEquals(Reason.BAD_SIGNATURE, reasonOf { verifier.verify(edited.toByteArray(), signature) }, edited)
        }
    }

    @Test
    fun `the signature is checked before the manifest is parsed`() {
        val junk = "not json at all {{{".toByteArray()
        // Wrong key over junk: if the parser ran first this would be BAD_RELEASE.
        assertEquals(
            Reason.BAD_SIGNATURE,
            reasonOf { verifier.verify(junk, OverlayOtaFixtures.sign(junk, OverlayOtaFixtures.keyPair().private)) },
        )
        // Right key over junk: signed, so it is now the manifest that is refused.
        assertEquals(Reason.BAD_RELEASE, reasonOf { verifier.verify(junk, OverlayOtaFixtures.sign(junk, signer.private)) })
    }

    @Test
    fun `a missing truncated or garbage signature is a signature failure and never another exception`() {
        val good = OverlayOtaFixtures.sign(manifest, signer.private)
        val signatures = listOf(
            ByteArray(0),
            good.copyOf(good.size - 1),
            good.copyOf(10),
            ByteArray(70) { 0x30 },
            ByteArray(OverlayRelease.MAX_SIGNATURE_BYTES + 1),
        )
        for (signature in signatures) {
            assertEquals(Reason.BAD_SIGNATURE, reasonOf { verifier.verify(manifest, signature) })
        }
        assertEquals(Reason.BAD_SIGNATURE, reasonOf { verifier.verify(ByteArray(0), good) })
    }

    @Test
    fun `a correctly signed manifest the app cannot use is still refused`() {
        fun signed(json: String): Reason {
            val bytes = json.toByteArray()
            return reasonOf { verifier.verify(bytes, OverlayOtaFixtures.sign(bytes, signer.private)) }
        }
        val good = manifest.toString(Charsets.UTF_8)
        val broken = listOf(
            good.replace("omdroid-overlay-release-v2", "omdroid-overlay-release-v3"),
            // the old schema had no generation: refused, never read as generation 0
            good.replace("omdroid-overlay-release-v2", "omdroid-overlay-release-v1"),
            good.replace("\"generation\":5,", ""),
            good.replace("\"generation\":5", "\"generation\":0"),
            good.replace("\"generation\":5", "\"generation\":-3"),
            good.replace("\"generation\":5", "\"generation\":5.5"),
            good.replace("\"generation\":5", "\"generation\":\"5\""),
            good.replace("\"generation\":5", "\"generation\":99999999999"),
            good.replace("overlay-0.1.17-108.tar.zst", "../overlay-0.1.17-108.tar.zst"),
            good.replace("overlay-0.1.17-108.tar.zst", "overlay-0.1.17-109.tar.zst"),
            good.replace("\"versionCode\":108", "\"versionCode\":108.5"),
            good.replace("\"versionCode\":108", "\"versionCode\":0"),
            good.replace("\"minAppVersionCode\":100", "\"minAppVersionCode\":-1"),
            good.replace(OverlayOtaFixtures.sha256(bundle), OverlayOtaFixtures.sha256(bundle).uppercase()),
            good.replace("\"size\":${bundle.size}", "\"size\":0"),
            good.replace("\"versionName\":\"0.1.17\"", "\"versionName\":\"../x\""),
            "[]",
        )
        for (json in broken) assertEquals(Reason.BAD_RELEASE, signed(json), json)
    }

    @Test
    fun `a build without a trust root refuses everything`() {
        val none = OverlayReleaseVerifier(emptyList())
        assertEquals(Reason.NO_TRUST_ROOT, reasonOf { none.verify(manifest, OverlayOtaFixtures.sign(manifest, signer.private)) })
    }

    @Test
    fun `a key ring accepts either key, so a rotation can overlap`() {
        val next = OverlayOtaFixtures.keyPair()
        val ring = OverlayReleaseVerifier(OverlayTrust.parseKeys(OverlayOtaFixtures.pem(signer.public) + OverlayOtaFixtures.pem(next.public)))
        ring.verify(manifest, OverlayOtaFixtures.sign(manifest, signer.private))
        ring.verify(manifest, OverlayOtaFixtures.sign(manifest, next.private))
        // An install that only has the old key does not trust the new one.
        assertEquals(Reason.BAD_SIGNATURE, reasonOf { verifier.verify(manifest, OverlayOtaFixtures.sign(manifest, next.private)) })
    }

    @Test
    fun `only ECDSA P-256 keys are accepted as a trust root`() {
        val p384 = OverlayOtaFixtures.keyPair("secp384r1")
        assertThrows(IllegalArgumentException::class.java) { OverlayTrust.parseKeys(OverlayOtaFixtures.pem(p384.public)) }
        val rsa = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        assertThrows(IllegalArgumentException::class.java) { OverlayTrust.parseKeys(OverlayOtaFixtures.pem(rsa.public)) }
        assertThrows(IllegalArgumentException::class.java) {
            OverlayTrust.parseKeys("-----BEGIN PUBLIC KEY-----\nAAAA\n-----END PUBLIC KEY-----\n")
        }
        assertTrue(OverlayTrust.parseKeys("no key here").isEmpty())
    }

    @Test
    fun `the key file committed in the app assets trusts no key yet and holds no private key`() {
        val asset = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "app/src/main/assets/${OverlayTrust.PUBLIC_KEY_ASSET}") }
            .first { it.isFile }
        val text = asset.readText()
        assertTrue(!text.contains("PRIVATE KEY"), "a private key must never be committed")
        // Omnihome: upstream's key is out on purpose (its bundles carry Omdroid's guest scripts), and no
        // Omnihome key exists yet, so the OTA is off. When one is added, this becomes `1` again.
        assertEquals(0, OverlayTrust.parseKeys(text).size)
    }
}
