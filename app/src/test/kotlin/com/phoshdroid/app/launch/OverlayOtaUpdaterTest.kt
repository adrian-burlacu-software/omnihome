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
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream

/**
 * The whole OTA path on the JVM: signed release in, verified bundle out, then the cold-start sync into a
 * guest directory. Nothing here touches the network: the release assets come from [FakeFetcher].
 */
class OverlayOtaUpdaterTest {
    @TempDir
    lateinit var work: File

    private val signer = OverlayOtaFixtures.keyPair()
    private val verifier = OverlayReleaseVerifier(listOf(signer.public))
    private val installed = 107
    private val fetcher = FakeFetcher()

    private val apkFiles = mapOf(
        "etc/phoshdroid/start.sh" to "#!/bin/sh\necho apk start\n",
        "etc/phoshdroid/only-in-apk.sh" to "#!/bin/sh\necho apk only\n",
    )
    private val apk = MapSource(apkFiles)

    private val store by lazy { OverlayOtaStore(File(work, "ota")) }
    private val guest by lazy { File(work, "guest").apply { mkdirs() } }

    private class MapSource(private val files: Map<String, String>, override val origin: String = "apk") : GuestOverlaySource {
        override fun manifest(): List<GuestOverlay.Entry> = files.toSortedMap().map { (path, text) ->
            GuestOverlay.Entry(path, text.toByteArray().size.toLong(), OverlayOtaFixtures.sha256(text.toByteArray()))
        }

        override fun open(path: String): InputStream = ByteArrayInputStream(files.getValue(path).toByteArray())
    }

    private class FakeFetcher : OverlayFetcher {
        val assets = HashMap<String, ByteArray>()
        val requested = ArrayList<String>()
        var failure: ((String) -> Exception?)? = null

        override fun open(name: String, maxBytes: Long): InputStream {
            requested += name
            failure?.invoke(name)?.let { throw it }
            val bytes = assets[name] ?: throw OverlayOtaException(Reason.NOT_PUBLISHED, "$name: HTTP 404")
            return ByteArrayInputStream(bytes)
        }
    }

    private class Release(val bundle: ByteArray, val manifest: ByteArray, val signature: ByteArray, val versionCode: Int) {
        val bundleName get() = "overlay-0.1.$versionCode-$versionCode.tar.zst"
    }

    private fun release(
        files: Map<String, String>,
        versionCode: Int = 108,
        minApp: Int = 100,
        members: List<OverlayOtaFixtures.Member>? = null,
    ): Release {
        val bundle = OverlayOtaFixtures.tarZst(members ?: OverlayOtaFixtures.overlayMembers(files))
        val manifest = OverlayOtaFixtures.releaseJson(bundle, "0.1.$versionCode", versionCode, minApp)
        return Release(bundle, manifest, OverlayOtaFixtures.sign(manifest, signer.private), versionCode)
    }

    private fun publish(release: Release, served: ByteArray = release.bundle) {
        fetcher.assets["overlay.json"] = release.manifest
        fetcher.assets["overlay.json.sig"] = release.signature
        fetcher.assets[release.bundleName] = served
    }

    private fun updater() = OverlayOtaUpdater(store, verifier, fetcher, installed, clock = { 1_000L })

    private fun coldStart(): GuestOverlaySync.Result = GuestOverlaySync.run(guest, apk, store, verifier, installed)

    private fun guestText(path: String) = File(guest, path).readText()

    private fun failed(outcome: OverlayOtaUpdater.Outcome): OverlayOtaUpdater.Outcome.Failed =
        outcome as? OverlayOtaUpdater.Outcome.Failed ?: error("expected a failure, got $outcome")

    private val newFiles = mapOf(
        "etc/phoshdroid/start.sh" to "#!/bin/sh\necho ota start\n",
        "etc/phoshdroid/new.sh" to "#!/bin/sh\necho brand new\n",
    )

    @Test
    fun `a verified newer bundle is promoted and the next cold start writes it instead of the APK files`() {
        assertEquals("apk", coldStart().origin)
        assertEquals("#!/bin/sh\necho apk start\n", guestText("etc/phoshdroid/start.sh"))

        publish(release(newFiles))
        val outcome = updater().check()
        assertTrue(outcome is OverlayOtaUpdater.Outcome.Updated, outcome.text)
        assertEquals(2, (outcome as OverlayOtaUpdater.Outcome.Updated).files)

        val result = coldStart()
        assertEquals("ota 0.1.108 (108)", result.origin)
        assertNull(result.fellBackBecause)
        assertEquals("#!/bin/sh\necho ota start\n", guestText("etc/phoshdroid/start.sh"))
        assertEquals("#!/bin/sh\necho brand new\n", guestText("etc/phoshdroid/new.sh"))
        // Same writer as the APK path: scripts come out executable.
        assertTrue(File(guest, "etc/phoshdroid/new.sh").canExecute())
        assertEquals(1_000L, store.lastStatus()?.atMillis)
    }

    @Test
    fun `with no release published the APK baseline overlay is used unchanged`() {
        val outcome = failed(updater().check())
        assertEquals(Reason.NOT_PUBLISHED, outcome.reason)
        assertEquals("No guest-script update is published.", outcome.text)

        val result = coldStart()
        assertEquals("apk", result.origin)
        for ((path, text) in apkFiles) assertEquals(text, guestText(path))
        assertNull(store.resolve(verifier, installed))
    }

    @Test
    fun `a fresh install that never reaches the network syncs exactly as it does without the feature`() {
        val control = File(work, "control").apply { mkdirs() }
        GuestOverlay.sync(apk, control)
        fetcher.failure = { OverlayOtaException(Reason.NETWORK, "no route to host") }
        assertEquals(Reason.NETWORK, failed(updater().check()).reason)
        coldStart()
        fun tree(root: File) = root.walkTopDown().filter { it.isFile && it.name != GuestOverlay.STATE_FILE }
            .associate { it.relativeTo(root).path to it.readText() }
        fun recorded(root: File) = File(root, GuestOverlay.STATE_FILE).readLines().drop(1).map { it.substringBefore('\t') }.sorted()
        assertEquals(tree(control), tree(guest))
        // The state records mtimes, which differ between two roots; the paths it records must not.
        assertEquals(recorded(control), recorded(guest))
    }

    @Test
    fun `an HTTP failure part way through leaves the previous overlay active`() {
        publish(release(newFiles, versionCode = 108))
        updater().check()
        coldStart()

        publish(release(mapOf("etc/phoshdroid/start.sh" to "#!/bin/sh\necho newer\n"), versionCode = 109))
        fetcher.failure = { name -> if (name.endsWith(".tar.zst")) OverlayOtaException(Reason.NETWORK, "HTTP 503") else null }
        assertEquals(Reason.NETWORK, failed(updater().check()).reason)

        assertEquals(108, store.resolve(verifier, installed)?.release?.versionCode)
        assertEquals("ota 0.1.108 (108)", coldStart().origin)
        assertEquals("#!/bin/sh\necho ota start\n", guestText("etc/phoshdroid/start.sh"))
    }

    @Test
    fun `a bundle whose bytes do not match the signed sha256 is rejected and the old overlay stays active`() {
        publish(release(newFiles, versionCode = 108))
        updater().check()
        coldStart()

        val next = release(mapOf("etc/phoshdroid/start.sh" to "#!/bin/sh\necho malicious\n"), versionCode = 109)
        val sameSize = next.bundle.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
        publish(next, served = sameSize)
        val outcome = failed(updater().check())
        assertEquals(Reason.BAD_DOWNLOAD, outcome.reason)
        assertTrue(outcome.text.contains("Nothing changed"))

        assertEquals(108, store.resolve(verifier, installed)?.release?.versionCode)
        assertEquals("ota 0.1.108 (108)", coldStart().origin)
        assertEquals("#!/bin/sh\necho ota start\n", guestText("etc/phoshdroid/start.sh"))
        assertFalse(File(work, "ota/stage").exists(), "the failed download is cleaned up")
    }

    @Test
    fun `a truncated or padded download is rejected`() {
        val next = release(newFiles)
        publish(next, served = next.bundle.copyOf(next.bundle.size - 1))
        assertEquals(Reason.BAD_DOWNLOAD, failed(updater().check()).reason)
        publish(next, served = next.bundle + ByteArray(1))
        assertEquals(Reason.BAD_DOWNLOAD, failed(updater().check()).reason)
        assertNull(store.resolve(verifier, installed))
        assertEquals("apk", coldStart().origin)
    }

    @Test
    fun `a correctly signed bundle with a path traversal or absolute member is rejected and never applied`() {
        val hostile = listOf(
            "guest-overlay/etc/phoshdroid/../../escape",
            "/etc/phoshdroid/start.sh",
            "guest-overlay/etc/passwd",
        )
        for (name in hostile) {
            publish(release(newFiles, members = OverlayOtaFixtures.overlayMembers(newFiles) + FileMember(name, "x".toByteArray())))
            assertEquals(Reason.UNSAFE_BUNDLE, failed(updater().check()).reason, name)
            assertNull(store.resolve(verifier, installed), name)
        }
        assertEquals("apk", coldStart().origin)
        assertFalse(File(work, "escape").exists())
    }

    @Test
    fun `a release that needs a newer app than the installed one is refused with a clear status`() {
        publish(release(newFiles, versionCode = 108, minApp = 200))
        val outcome = failed(updater().check())
        assertEquals(Reason.APP_TOO_OLD, outcome.reason)
        assertTrue(outcome.text.contains("200") && outcome.text.contains("$installed"), outcome.text)
        assertFalse(fetcher.requested.any { it.endsWith(".tar.zst") }, "nothing was downloaded")
        assertEquals("apk", coldStart().origin)
        assertEquals(outcome.text, store.lastStatus()?.text)
    }

    @Test
    fun `a release no newer than the app or the overlay already applied is up to date`() {
        for (code in listOf(107, 106)) {
            publish(release(newFiles, versionCode = code))
            assertTrue(updater().check() is OverlayOtaUpdater.Outcome.UpToDate, "$code")
        }
        assertFalse(fetcher.requested.any { it.endsWith(".tar.zst") })

        publish(release(newFiles, versionCode = 110))
        assertTrue(updater().check() is OverlayOtaUpdater.Outcome.Updated)
        for (code in listOf(110, 109)) {
            publish(release(mapOf("etc/phoshdroid/start.sh" to "#!/bin/sh\necho downgrade\n"), versionCode = code))
            assertTrue(updater().check() is OverlayOtaUpdater.Outcome.UpToDate, "$code")
        }
        assertEquals(110, store.resolve(verifier, installed)?.release?.versionCode)
    }

    @Test
    fun `a manifest that fails its signature is rejected before any bundle is downloaded`() {
        val real = release(newFiles)
        val forged = OverlayOtaFixtures.sign(real.manifest, OverlayOtaFixtures.keyPair().private)
        publish(Release(real.bundle, real.manifest, forged, real.versionCode))
        assertEquals(Reason.BAD_SIGNATURE, failed(updater().check()).reason)
        assertEquals(listOf("overlay.json", "overlay.json.sig"), fetcher.requested)

        fetcher.requested.clear()
        val edited = real.manifest.toString(Charsets.UTF_8).replace("\"versionCode\":108", "\"versionCode\":9999").toByteArray()
        publish(Release(real.bundle, edited, real.signature, real.versionCode))
        assertEquals(Reason.BAD_SIGNATURE, failed(updater().check()).reason)
        assertFalse(fetcher.requested.any { it.endsWith(".tar.zst") })
    }

    @Test
    fun `an unexpected error inside the check is a failed outcome, not a crash`() {
        fetcher.failure = { IllegalStateException("boom") }
        assertEquals(Reason.IO, failed(updater().check()).reason)
        assertEquals("apk", coldStart().origin)
    }

    @Test
    fun `an app update that catches up with the stored overlay retires it`() {
        publish(release(newFiles, versionCode = 108))
        updater().check()
        assertEquals("ota 0.1.108 (108)", coldStart().origin)

        val result = GuestOverlaySync.run(guest, apk, store, verifier, installedVersionCode = 108)
        assertEquals("apk", result.origin)
        assertFalse(File(work, "ota/current").exists())
    }

    @Test
    fun `a stored overlay that lost a file or its signature falls back to the APK overlay`() {
        publish(release(newFiles))
        updater().check()
        File(work, "ota/current/guest-overlay/etc/phoshdroid/new.sh").delete()
        assertEquals("apk", coldStart().origin)
        assertFalse(File(work, "ota/current").exists(), "a damaged overlay is dropped so the next check re-downloads it")

        publish(release(newFiles))
        updater().check()
        File(work, "ota/current/overlay.json").appendText(" ")
        assertEquals("apk", coldStart().origin)
    }

    @Test
    fun `a stored overlay whose file content was altered is dropped while syncing and the guest ends on the APK files`() {
        publish(release(newFiles))
        updater().check()
        // Same length, so the cheap size check passes; only the checksum while copying catches it.
        File(work, "ota/current/guest-overlay/etc/phoshdroid/start.sh").writeText("#!/bin/sh\necho otb start\n")
        assertEquals("#!/bin/sh\necho otb start\n".length, "#!/bin/sh\necho ota start\n".length)

        val result = coldStart()
        assertEquals("apk", result.origin)
        assertNotNull(result.fellBackBecause)
        assertEquals("#!/bin/sh\necho apk start\n", guestText("etc/phoshdroid/start.sh"))
        assertFalse(File(work, "ota/current").exists())
    }

    @Test
    fun `a signing key that is no longer trusted retires the stored overlay`() {
        publish(release(newFiles))
        updater().check()
        val rotated = OverlayReleaseVerifier(listOf(OverlayOtaFixtures.keyPair().public))
        val result = GuestOverlaySync.run(guest, apk, store, rotated, installed)
        assertEquals("apk", result.origin)
        assertFalse(File(work, "ota/current").exists())
    }

    @Test
    fun `a build with no trust root never reads the downloaded overlay`() {
        publish(release(newFiles))
        updater().check()
        val result = GuestOverlaySync.run(guest, apk, store, OverlayReleaseVerifier(emptyList()), installed)
        assertEquals("apk", result.origin)
        assertTrue(File(work, "ota/current").isDirectory, "left alone for a build that does trust its key")
    }

    @Test
    fun `an interrupted promotion is recovered from the retired copy`() {
        publish(release(newFiles))
        updater().check()
        assertTrue(File(work, "ota/current").renameTo(File(work, "ota/retired")))
        assertEquals(108, store.resolve(verifier, installed)?.release?.versionCode)
        assertTrue(File(work, "ota/current").isDirectory)
    }

    @Test
    fun `the status line says what is active and what the last check found`() {
        val now = 10_000_000L
        assertEquals(
            "Guest scripts: built into this app (0.1.16-alpha). Not checked yet.",
            OverlayOtaStatus.summary(null, "0.1.16-alpha", null, now),
        )
        publish(release(newFiles))
        updater().check()
        val text = OverlayOtaStatus.summary(store.resolve(verifier, installed)?.release, "0.1.16-alpha", store.lastStatus(), 1_000L + 5 * 60_000)
        assertTrue(text.startsWith("Guest scripts: 0.1.108 (108), downloaded."), text)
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
