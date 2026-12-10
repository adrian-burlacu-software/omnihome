package com.phoshdroid.app.launch

import com.phoshdroid.app.launch.OverlayOtaException.Reason
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Rotating the signing key is the recovery from a leaked one, so it has to actually recover: a generation
 * forged with the old key must stop blocking, and what the surviving key earned must not be forgotten.
 * The high-water mark is therefore kept per signing key and counts only while that key is in the ring.
 */
class OverlayRotationTest : OverlayOtaHarness() {

    private val forgedFiles = mapOf("etc/phoshdroid/start.sh" to "#!/bin/sh\necho FORGED\n")

    @Test
    fun `a forged high generation under the old ring does not block the new ring after rotation`() {
        // Ring A. A legitimate bundle first, then someone holding the leaked key A publishes generation 900000.
        main.publish(release(generation = 5))
        assertTrue(main.updater().check() is OverlayOtaUpdater.Outcome.Updated)
        main.publish(release(forgedFiles, generation = 900_000))
        assertTrue(main.updater().check() is OverlayOtaUpdater.Outcome.Updated, "the leaked key is still trusted: this is the attack")
        assertEquals(900_000, main.highWater())

        // Until the ring changes the poison holds: the legitimate generation 6 is refused.
        main.publish(release(generation = 6))
        assertEquals(Reason.OLDER_GENERATION, failed(main.updater().check()).reason)

        // The next APK ships ring B (A removed). The forged bundle no longer verifies and its mark no longer counts.
        assertEquals("apk", main.coldStart(ringB).origin)
        assertFalse(File(main.otaDir, "current").exists(), "the bundle signed by the removed key is dropped")
        assertEquals(0, main.highWater(ringB))
        main.publish(release(generation = 6, key = signerB.private))
        assertTrue(main.updater(ringB).check() is OverlayOtaUpdater.Outcome.Updated)
        assertEquals(origin(6), main.coldStart(ringB).origin)
        assertEquals(6, main.highWater(ringB))
        assertEquals(
            listOf(OverlayOtaStore.HIGH_WATER_HEADER, "${fingerprint(signerB)}\t6"),
            main.highWaterFile.readLines(),
            "the removed key's mark is forgotten for good, not merely ignored",
        )
    }

    @Test
    fun `rotation does not let an older generation signed by the new key replay`() {
        // Overlap ring [A, B]: the new key B is already publishing and the device has taken B's generation 7.
        main.publish(release(generation = 5))
        main.updater(ringAB).check()
        main.publish(release(generation = 7, key = signerB.private))
        assertTrue(main.updater(ringAB).check() is OverlayOtaUpdater.Outcome.Updated)
        assertEquals(7, main.highWater(ringAB))

        // The APK that drops A: B's mark is exactly as trustworthy as B, so it stays. (A ring-wide
        // reset would forget 7 here and take B's older, validly signed 5.)
        assertEquals(7, main.highWater(ringB))
        main.fetcher.requested.clear()
        main.publish(release(generation = 5, versionCode = 5000, key = signerB.private))
        val replay = failed(main.updater(ringB).check())
        assertEquals(Reason.OLDER_GENERATION, replay.reason)
        assertFalse(main.fetcher.requested.any { it.endsWith(".tar.zst") }, "nothing was downloaded")

        // Old key A can no longer sign anything the new ring accepts.
        main.publish(release(generation = 99, key = signer.private))
        assertEquals(Reason.BAD_SIGNATURE, failed(main.updater(ringB).check()).reason)

        main.publish(release(generation = 7, key = signerB.private))
        assertTrue(main.updater(ringB).check() is OverlayOtaUpdater.Outcome.UpToDate)
        main.publish(release(generation = 8, key = signerB.private))
        assertTrue(main.updater(ringB).check() is OverlayOtaUpdater.Outcome.Updated)
    }

    @Test
    fun `a leaked old key poisoning during the overlap is undone by dropping it, and the new key's progress survives`() {
        main.publish(release(generation = 7, key = signerB.private))
        main.updater(ringAB).check()
        main.publish(release(forgedFiles, generation = 900_000, key = signer.private))
        assertTrue(main.updater(ringAB).check() is OverlayOtaUpdater.Outcome.Updated)
        assertEquals(900_000, main.highWater(ringAB))
        // While A is still in the ring even the legitimate key is blocked: that window is why an overlap must be short.
        main.publish(release(generation = 8, key = signerB.private))
        assertEquals(Reason.OLDER_GENERATION, failed(main.updater(ringAB).check()).reason)

        assertEquals("apk", main.coldStart(ringB).origin)
        assertEquals(7, main.highWater(ringB), "B's own mark is untouched by dropping A")
        main.publish(release(generation = 6, key = signerB.private))
        assertEquals(Reason.OLDER_GENERATION, failed(main.updater(ringB).check()).reason)
        main.publish(release(generation = 8, key = signerB.private))
        assertTrue(main.updater(ringB).check() is OverlayOtaUpdater.Outcome.Updated)
    }

    @Test
    fun `the same generation still heals after a rotation, and a mark lost with its file is restored from the verified bundle`() {
        main.publish(release(generation = 7, key = signerB.private))
        main.updater(ringB).check()
        File(main.otaDir, "current/guest-overlay/etc/phoshdroid/new.sh").delete()
        assertEquals("apk", main.coldStart(ringB).origin)
        assertEquals(7, main.highWater(ringB), "dropping the bundle keeps the mark")
        main.publish(release(generation = 6, key = signerB.private))
        assertEquals(Reason.OLDER_GENERATION, failed(main.updater(ringB).check()).reason)
        main.publish(release(generation = 7, key = signerB.private))
        assertTrue(main.updater(ringB).check() is OverlayOtaUpdater.Outcome.Updated, "the same generation downloads again")

        // Lose the file while the bundle is intact: the next cold start restores it, under the right key.
        assertTrue(main.highWaterFile.delete())
        assertEquals(0, main.highWater(ringB))
        assertEquals(origin(7), main.coldStart(ringB).origin)
        assertEquals(listOf(OverlayOtaStore.HIGH_WATER_HEADER, "${fingerprint(signerB)}\t7"), main.highWaterFile.readLines())
    }

    @Test
    fun `a mark is only as good as its key, and a key in the ring that signed nothing contributes nothing`() {
        main.publish(release(generation = 5))
        main.updater(ringAB).check()
        assertEquals(5, main.highWater(ringAB))
        assertEquals(5, main.highWater(verifier))
        assertEquals(0, main.highWater(ringB), "a mark earned by A says nothing under a ring without A")
        assertEquals(
            setOf(fingerprint(signer), fingerprint(signerB)),
            ringAB.signerFingerprints,
        )
        assertEquals(fingerprint(signer), OverlayTrust.fingerprint(OverlayTrust.parseKeys(OverlayOtaFixtures.pem(signer.public)).single()))
    }
}
