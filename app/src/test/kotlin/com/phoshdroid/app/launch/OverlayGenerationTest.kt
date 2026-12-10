package com.phoshdroid.app.launch

import com.phoshdroid.app.launch.OverlayOtaException.Reason
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Only the generation orders overlays. `versionCode` and `versionName` are labels, `minAppVersionCode` is a
 * floor on the installed app, and the generation of what is applied survives everything that is not a wipe of
 * the app's data.
 */
class OverlayGenerationTest : OverlayOtaHarness() {

    private fun gen(d: Device, generation: Int, versionCode: Int = generation + 100, minApp: Int = 0, files: Map<String, String> = newFiles) {
        d.publish(release(files, generation = generation, versionCode = versionCode, minApp = minApp))
    }

    @Test
    fun `a newer generation applies whatever the app's versionCode is, on either flavour line`() {
        // omdroid is on 37 and tensorfold on 107: a bundle labelled with either line, or with neither, is
        // judged by its generation alone.
        val cases = listOf(37 to 107, 107 to 37, 37 to 37, 107 to 107, 37 to 5000, 5000 to 37)
        for ((index, case) in cases.withIndex()) {
            val (installed, label) = case
            val d = device("case-$index", versionCode = installed)
            gen(d, generation = 3, versionCode = label)
            val outcome = d.updater().check()
            assertTrue(outcome is OverlayOtaUpdater.Outcome.Updated, "app $installed, bundle labelled $label: ${outcome.text}")
            val result = d.coldStart()
            assertEquals(origin(3, label), result.origin, "app $installed, bundle labelled $label")
            assertEquals("#!/bin/sh\necho ota start\n", d.guestText("etc/phoshdroid/start.sh"))
        }
    }

    @Test
    fun `minAppVersionCode is a pure floor on the installed app and says nothing about which overlay is newer`() {
        val omdroid = device("omdroid", versionCode = 37)
        gen(omdroid, generation = 3, minApp = 107)
        val refused = failed(omdroid.updater().check())
        assertEquals(Reason.APP_TOO_OLD, refused.reason)
        assertTrue(refused.text.contains("107") && refused.text.contains("37"), refused.text)
        assertFalse(omdroid.fetcher.requested.any { it.endsWith(".tar.zst") })

        gen(omdroid, generation = 3, minApp = 37)
        assertTrue(omdroid.updater().check() is OverlayOtaUpdater.Outcome.Updated)

        val tensorfold = device("tensorfold", versionCode = 107)
        gen(tensorfold, generation = 3, minApp = 37)
        assertTrue(tensorfold.updater().check() is OverlayOtaUpdater.Outcome.Updated)
    }

    @Test
    fun `an equal generation is up to date, whatever its versionCode, versionName or files say`() {
        main.publish(release(generation = 5))
        assertTrue(main.updater().check() is OverlayOtaUpdater.Outcome.Updated)
        main.fetcher.requested.clear()

        // Same generation, a much higher label and different scripts: still the same overlay as far as ordering goes.
        main.publish(release(mapOf("etc/phoshdroid/start.sh" to "#!/bin/sh\necho relabelled\n"), generation = 5, versionCode = 9999))
        val outcome = main.updater().check()
        assertTrue(outcome is OverlayOtaUpdater.Outcome.UpToDate, outcome.text)
        assertFalse(main.fetcher.requested.any { it.endsWith(".tar.zst") }, "nothing was downloaded")
        assertEquals(origin(5), main.coldStart().origin)
        assertEquals("#!/bin/sh\necho ota start\n", main.guestText("etc/phoshdroid/start.sh"))

        // Equal to the APK's own baseline is up to date too.
        val caughtUp = device("caught-up", versionCode = 107, baselineGeneration = 5)
        gen(caughtUp, generation = 5)
        assertTrue(caughtUp.updater().check() is OverlayOtaUpdater.Outcome.UpToDate)
        assertFalse(caughtUp.fetcher.requested.any { it.endsWith(".tar.zst") })
    }

    @Test
    fun `a lower generation is refused however high its versionCode is`() {
        main.publish(release(generation = 5))
        main.updater().check()
        main.coldStart()
        main.fetcher.requested.clear()

        main.publish(release(mapOf("etc/phoshdroid/start.sh" to "#!/bin/sh\necho rolled back\n"), generation = 4, versionCode = 99_999))
        val outcome = failed(main.updater().check())
        assertEquals(Reason.OLDER_GENERATION, outcome.reason)
        assertTrue(outcome.text.contains("4") && outcome.text.contains("5") && outcome.text.contains("Nothing changed"), outcome.text)
        assertFalse(main.fetcher.requested.any { it.endsWith(".tar.zst") }, "nothing was downloaded")
        assertEquals(5, main.appliedGeneration())
        assertEquals(origin(5), main.coldStart().origin)
        assertEquals(outcome.text, main.store.lastStatus()?.text)

        // Below the APK's own baseline is refused as well, with no downloaded bundle at all.
        val newerApp = device("newer-app", versionCode = 107, baselineGeneration = 7)
        gen(newerApp, generation = 6)
        assertEquals(Reason.OLDER_GENERATION, failed(newerApp.updater().check()).reason)
    }

    @Test
    fun `the applied generation survives a restart`() {
        main.publish(release(generation = 5))
        main.updater().check()
        main.coldStart()
        assertEquals(listOf(OverlayOtaStore.HIGH_WATER_HEADER, "${fingerprint(signer)}\t5"), main.highWaterFile.readLines())

        // "Restart": every object is new, only the directory remains.
        val restarted = OverlayOtaStore(main.otaDir)
        assertEquals(5, restarted.highWaterGeneration(verifier))
        assertEquals(5, restarted.resolve(verifier, main.install)?.release?.generation)
        assertEquals(origin(5), main.coldStart().origin)

        main.publish(release(generation = 4))
        assertEquals(Reason.OLDER_GENERATION, failed(main.updater().check()).reason)
        main.publish(release(generation = 5))
        assertTrue(main.updater().check() is OverlayOtaUpdater.Outcome.UpToDate)
        main.publish(release(generation = 6))
        assertTrue(main.updater().check() is OverlayOtaUpdater.Outcome.Updated)
        assertEquals(6, OverlayOtaStore(main.otaDir).highWaterGeneration(verifier))
    }

    @Test
    fun `dropping a damaged bundle does not let an older release in, and the same generation heals it`() {
        main.publish(release(generation = 7))
        main.updater().check()
        File(main.otaDir, "current/guest-overlay/etc/phoshdroid/new.sh").delete()
        assertEquals("apk", main.coldStart().origin)
        assertFalse(File(main.otaDir, "current").exists())
        assertEquals(7, main.highWater(), "discarding the bundle keeps what it earned")

        main.publish(release(generation = 6))
        assertEquals(Reason.OLDER_GENERATION, failed(main.updater().check()).reason)
        assertFalse(File(main.otaDir, "current").exists())

        // Generation 7 itself is not older than anything this device has had, and nothing of it is left: fetch it again.
        main.publish(release(generation = 7))
        assertTrue(main.updater().check() is OverlayOtaUpdater.Outcome.Updated)
        assertEquals(origin(7), main.coldStart().origin)
    }

    @Test
    fun `an app update neither loses the generation nor lets a higher versionCode retire the bundle`() {
        main.publish(release(generation = 5))
        main.updater().check()
        main.coldStart()

        // Same data directory, a much higher versionCode and a baseline below the bundle: the bundle is still the source.
        main.install = OverlayInstall(versionCode = 5_000, baselineGeneration = 3)
        assertEquals(origin(5), main.coldStart().origin)
        assertEquals(5, main.highWater())

        // An APK that carries generation 5 itself has caught up: the bundle is retired, the high-water mark is not.
        main.install = OverlayInstall(versionCode = 5_001, baselineGeneration = 5)
        assertEquals("apk", main.coldStart().origin)
        assertFalse(File(main.otaDir, "current").exists())
        assertEquals(5, main.highWater())
        main.publish(release(generation = 4))
        assertEquals(Reason.OLDER_GENERATION, failed(main.updater().check()).reason)
        main.publish(release(generation = 5))
        assertTrue(main.updater().check() is OverlayOtaUpdater.Outcome.UpToDate)
    }

    @Test
    fun `a guest re-extraction does not lose the generation, and the bundle is written into the fresh guest`() {
        main.publish(release(generation = 5))
        main.updater().check()
        main.coldStart()

        // Reset to factory / re-extraction replaces the guest root; the overlay store is not inside it.
        main.guest.deleteRecursively()
        main.guest.mkdirs()
        assertEquals(5, OverlayOtaStore(main.otaDir).highWaterGeneration(verifier))
        val result = main.coldStart()
        assertEquals(origin(5), result.origin)
        assertEquals("#!/bin/sh\necho ota start\n", main.guestText("etc/phoshdroid/start.sh"))
        assertEquals("#!/bin/sh\necho brand new\n", main.guestText("etc/phoshdroid/new.sh"))
    }

    @Test
    fun `a high-water file that was lost or garbled reads as unknown and is restored from the verified bundle`() {
        main.publish(release(generation = 5))
        main.updater().check()
        val file = main.highWaterFile
        val expected = listOf(OverlayOtaStore.HIGH_WATER_HEADER, "${fingerprint(signer)}\t5")

        assertTrue(file.delete())
        assertEquals(0, main.highWater())
        main.coldStart()
        assertEquals(expected, file.readLines(), "the next cold start puts it back from the signed bundle")

        val fp = fingerprint(signer)
        val junk = listOf(
            "banana\n", "", "5\n", // a bare integer is the pre-signer format: unknown, never a generation
            "${OverlayOtaStore.HIGH_WATER_HEADER}\n$fp\t-4\n", "${OverlayOtaStore.HIGH_WATER_HEADER}\n$fp\t0\n",
            "${OverlayOtaStore.HIGH_WATER_HEADER}\n$fp\t99999999999999\n", "${OverlayOtaStore.HIGH_WATER_HEADER}\n$fp 5\n",
            "${OverlayOtaStore.HIGH_WATER_HEADER}\nnot-a-fingerprint\t5\n", "wrong-header\n$fp\t5\n",
            "${OverlayOtaStore.HIGH_WATER_HEADER}\n${fingerprint(signerB)}\t5\n", // another key's mark does not count for this ring
        )
        for (text in junk) {
            file.writeText(text)
            assertEquals(0, main.highWater(), "'${text.replace("\n", "|")}' must not read as a generation")
            // ...and the verified bundle still decides, and puts the mark back at the next cold start.
            main.publish(release(generation = 4))
            assertEquals(Reason.OLDER_GENERATION, failed(main.updater().check()).reason)
            main.coldStart()
            assertEquals(5, main.highWater(), "restored after '${text.replace("\n", "|")}'")
        }
    }

    @Test
    fun `a failed promotion records the generation first, so a half finished update cannot be undone by an older release`() {
        // The swap needs the new tree to exist; hand promote a tree that does not, as a failed rename would.
        val nine = release(generation = 9)
        val verified = verifier.verify(nine.manifest, nine.signature)
        val ghost = File(work, "no-such-tree")
        val failure = runCatching { main.store.promote(ghost, verified, verifier) }
        assertTrue(failure.isFailure)
        assertEquals(9, main.highWater())
        main.publish(release(generation = 8))
        assertEquals(Reason.OLDER_GENERATION, failed(main.updater().check()).reason)
        main.publish(nine)
        assertTrue(main.updater().check() is OverlayOtaUpdater.Outcome.Updated)
    }
}
