package com.phoshdroid.app.launch

import com.phoshdroid.app.launch.OverlayOtaException.Reason
import com.phoshdroid.app.launch.OverlayOtaFixtures.FileMember
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** The check and the cold-start sync, end to end, on the JVM. The generation gate has its own class. */
class OverlayOtaUpdaterTest : OverlayOtaHarness() {

    @Test
    fun `a verified newer bundle is promoted and the next cold start writes it instead of the APK files`() {
        assertEquals("apk", main.coldStart().origin)
        assertEquals("#!/bin/sh\necho apk start\n", main.guestText("etc/phoshdroid/start.sh"))

        main.publish(release(generation = 8))
        val outcome = main.updater().check()
        assertTrue(outcome is OverlayOtaUpdater.Outcome.Updated, outcome.text)
        assertEquals(2, (outcome as OverlayOtaUpdater.Outcome.Updated).files)

        val result = main.coldStart()
        assertEquals(origin(8), result.origin)
        assertNull(result.fellBackBecause)
        assertEquals("#!/bin/sh\necho ota start\n", main.guestText("etc/phoshdroid/start.sh"))
        assertEquals("#!/bin/sh\necho brand new\n", main.guestText("etc/phoshdroid/new.sh"))
        // Same writer as the APK path: scripts come out executable.
        assertTrue(File(main.guest, "etc/phoshdroid/new.sh").canExecute())
        assertEquals(1_000L, main.store.lastStatus()?.atMillis)
    }

    @Test
    fun `with no release published the APK baseline overlay is used unchanged`() {
        val outcome = failed(main.updater().check())
        assertEquals(Reason.NOT_PUBLISHED, outcome.reason)
        assertEquals("No guest-script update is published.", outcome.text)

        val result = main.coldStart()
        assertEquals("apk", result.origin)
        for ((path, text) in apkFiles) assertEquals(text, main.guestText(path))
        assertNull(main.store.resolve(verifier, main.install))
    }

    @Test
    fun `a fresh install that never reaches the network syncs exactly as it does without the feature`() {
        val control = File(work, "control").apply { mkdirs() }
        GuestOverlay.sync(apk, control)
        main.fetcher.failure = { OverlayOtaException(Reason.NETWORK, "no route to host") }
        assertEquals(Reason.NETWORK, failed(main.updater().check()).reason)
        main.coldStart()
        fun tree(root: File) = root.walkTopDown().filter { it.isFile && it.name != GuestOverlay.STATE_FILE }
            .associate { it.relativeTo(root).path to it.readText() }
        fun recorded(root: File) = File(root, GuestOverlay.STATE_FILE).readLines().drop(1).map { it.substringBefore('\t') }.sorted()
        assertEquals(tree(control), tree(main.guest))
        // The state records mtimes, which differ between two roots; the paths it records must not.
        assertEquals(recorded(control), recorded(main.guest))
    }

    @Test
    fun `an HTTP failure part way through leaves the previous overlay active`() {
        main.publish(release(generation = 8))
        main.updater().check()
        main.coldStart()

        main.publish(release(mapOf("etc/phoshdroid/start.sh" to "#!/bin/sh\necho newer\n"), generation = 9))
        main.fetcher.failure = { name -> if (name.endsWith(".tar.zst")) OverlayOtaException(Reason.NETWORK, "HTTP 503") else null }
        assertEquals(Reason.NETWORK, failed(main.updater().check()).reason)

        assertEquals(8, main.appliedGeneration())
        assertEquals(origin(8), main.coldStart().origin)
        assertEquals("#!/bin/sh\necho ota start\n", main.guestText("etc/phoshdroid/start.sh"))
    }

    @Test
    fun `a bundle whose bytes do not match the signed sha256 is rejected and the old overlay stays active`() {
        main.publish(release(generation = 8))
        main.updater().check()
        main.coldStart()

        val next = release(mapOf("etc/phoshdroid/start.sh" to "#!/bin/sh\necho malicious\n"), generation = 9)
        val sameSize = next.bundle.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
        main.publish(next, served = sameSize)
        val outcome = failed(main.updater().check())
        assertEquals(Reason.BAD_DOWNLOAD, outcome.reason)
        assertTrue(outcome.text.contains("Nothing changed"))

        assertEquals(8, main.appliedGeneration())
        assertEquals(origin(8), main.coldStart().origin)
        assertEquals("#!/bin/sh\necho ota start\n", main.guestText("etc/phoshdroid/start.sh"))
        assertFalse(File(main.otaDir, "stage").exists(), "the failed download is cleaned up")
        assertEquals(8, main.store.highWaterGeneration(), "a rejected download never raises the high-water mark")
    }

    @Test
    fun `a truncated or padded download is rejected`() {
        val next = release()
        main.publish(next, served = next.bundle.copyOf(next.bundle.size - 1))
        assertEquals(Reason.BAD_DOWNLOAD, failed(main.updater().check()).reason)
        main.publish(next, served = next.bundle + ByteArray(1))
        assertEquals(Reason.BAD_DOWNLOAD, failed(main.updater().check()).reason)
        assertNull(main.store.resolve(verifier, main.install))
        assertEquals("apk", main.coldStart().origin)
    }

    @Test
    fun `a correctly signed bundle with a path traversal or absolute member is rejected and never applied`() {
        val hostile = listOf(
            "guest-overlay/etc/phoshdroid/../../escape",
            "/etc/phoshdroid/start.sh",
            "guest-overlay/etc/passwd",
        )
        for (name in hostile) {
            main.publish(release(members = OverlayOtaFixtures.overlayMembers(newFiles) + FileMember(name, "x".toByteArray())))
            assertEquals(Reason.UNSAFE_BUNDLE, failed(main.updater().check()).reason, name)
            assertNull(main.store.resolve(verifier, main.install), name)
        }
        assertEquals("apk", main.coldStart().origin)
        assertFalse(File(work, "escape").exists())
        assertEquals(0, main.store.highWaterGeneration(), "an unsafe bundle never raises the high-water mark")
    }

    @Test
    fun `a release that needs a newer app than the installed one is refused with a clear status`() {
        main.publish(release(generation = 8, minApp = 200))
        val outcome = failed(main.updater().check())
        assertEquals(Reason.APP_TOO_OLD, outcome.reason)
        assertTrue(outcome.text.contains("200") && outcome.text.contains("${main.install.versionCode}"), outcome.text)
        assertFalse(main.fetcher.requested.any { it.endsWith(".tar.zst") }, "nothing was downloaded")
        assertEquals("apk", main.coldStart().origin)
        assertEquals(outcome.text, main.store.lastStatus()?.text)
    }

    @Test
    fun `a manifest that fails its signature is rejected before any bundle is downloaded`() {
        val real = release()
        val forged = OverlayOtaFixtures.sign(real.manifest, OverlayOtaFixtures.keyPair().private)
        main.publish(Release(real.bundle, real.manifest, forged, real.versionCode, real.generation))
        assertEquals(Reason.BAD_SIGNATURE, failed(main.updater().check()).reason)
        assertEquals(listOf("overlay.json", "overlay.json.sig"), main.fetcher.requested)

        main.fetcher.requested.clear()
        val edited = real.manifest.toString(Charsets.UTF_8).replace("\"generation\":8", "\"generation\":9999").toByteArray()
        main.publish(Release(real.bundle, edited, real.signature, real.versionCode, real.generation))
        assertEquals(Reason.BAD_SIGNATURE, failed(main.updater().check()).reason)
        assertFalse(main.fetcher.requested.any { it.endsWith(".tar.zst") })
    }

    @Test
    fun `an unexpected error inside the check is a failed outcome, not a crash`() {
        main.fetcher.failure = { IllegalStateException("boom") }
        assertEquals(Reason.IO, failed(main.updater().check()).reason)
        assertEquals("apk", main.coldStart().origin)
    }

    @Test
    fun `a stored overlay that lost a file or its signature falls back to the APK overlay`() {
        main.publish(release())
        main.updater().check()
        File(main.otaDir, "current/guest-overlay/etc/phoshdroid/new.sh").delete()
        assertEquals("apk", main.coldStart().origin)
        assertFalse(File(main.otaDir, "current").exists(), "a damaged overlay is dropped so the next check re-downloads it")

        main.publish(release())
        main.updater().check()
        File(main.otaDir, "current/overlay.json").appendText(" ")
        assertEquals("apk", main.coldStart().origin)
    }

    @Test
    fun `a stored overlay whose file content was altered is dropped while syncing and the guest ends on the APK files`() {
        main.publish(release())
        main.updater().check()
        // Same length, so the cheap size check passes; only the checksum while copying catches it.
        File(main.otaDir, "current/guest-overlay/etc/phoshdroid/start.sh").writeText("#!/bin/sh\necho otb start\n")
        assertEquals("#!/bin/sh\necho otb start\n".length, "#!/bin/sh\necho ota start\n".length)

        val result = main.coldStart()
        assertEquals("apk", result.origin)
        assertNotNull(result.fellBackBecause)
        assertEquals("#!/bin/sh\necho apk start\n", main.guestText("etc/phoshdroid/start.sh"))
        assertFalse(File(main.otaDir, "current").exists())
    }

    @Test
    fun `a signing key that is no longer trusted retires the stored overlay`() {
        main.publish(release())
        main.updater().check()
        val rotated = OverlayReleaseVerifier(listOf(OverlayOtaFixtures.keyPair().public))
        val result = main.coldStart(rotated)
        assertEquals("apk", result.origin)
        assertFalse(File(main.otaDir, "current").exists())
    }

    @Test
    fun `a build with no trust root never reads the downloaded overlay`() {
        main.publish(release())
        main.updater().check()
        val result = main.coldStart(OverlayReleaseVerifier(emptyList()))
        assertEquals("apk", result.origin)
        assertTrue(File(main.otaDir, "current").isDirectory, "left alone for a build that does trust its key")
    }

    @Test
    fun `an interrupted promotion is recovered from the retired copy`() {
        main.publish(release(generation = 8))
        main.updater().check()
        assertTrue(File(main.otaDir, "current").renameTo(File(main.otaDir, "retired")))
        assertEquals(8, main.appliedGeneration())
        assertTrue(File(main.otaDir, "current").isDirectory)
    }

    @Test
    fun `the status line says what is active and what the last check found`() {
        val now = 10_000_000L
        assertEquals(
            "Guest scripts: built into this app (0.1.16-alpha). Not checked yet.",
            OverlayOtaStatus.summary(null, "0.1.16-alpha", null, now),
        )
        main.publish(release(generation = 8))
        main.updater().check()
        val text = OverlayOtaStatus.summary(main.store.resolve(verifier, main.install)?.release, "0.1.16-alpha", main.store.lastStatus(), 1_000L + 5 * 60_000)
        assertTrue(text.startsWith("Guest scripts: 0.1.108 (generation 8), downloaded."), text)
        assertTrue(text.contains("5 min ago"), text)

        assertTrue(OverlayOtaStatus.autoCheckDue(null, now))
        assertFalse(OverlayOtaStatus.autoCheckDue(OverlayOtaStore.Status(now - 60_000, "x"), now))
        assertTrue(OverlayOtaStatus.autoCheckDue(OverlayOtaStore.Status(now - OverlayOtaStatus.AUTO_INTERVAL_MS, "x"), now))
        assertTrue(OverlayOtaStatus.autoCheckDue(OverlayOtaStore.Status(now + 60_000, "x"), now), "a clock that went backwards must not stall checks")
    }

    @Test
    fun `the release fetcher only talks https`() {
        assertThrows(IllegalArgumentException::class.java) { HttpOverlayFetcher("http://example.com/overlay/") }
        assertThrows(IllegalArgumentException::class.java) { HttpOverlayFetcher("https://example.com/overlay") }
        assertThrows(IllegalArgumentException::class.java) { HttpOverlayFetcher(OverlayOta.RELEASE_BASE_URL).open("../x", 10) }
    }
}
