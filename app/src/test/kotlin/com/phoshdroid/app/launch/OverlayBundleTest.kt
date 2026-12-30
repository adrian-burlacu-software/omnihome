package com.phoshdroid.app.launch

import com.phoshdroid.app.launch.OverlayOtaException.Reason
import com.phoshdroid.app.launch.OverlayOtaFixtures.DirMember
import com.phoshdroid.app.launch.OverlayOtaFixtures.FileMember
import com.phoshdroid.app.launch.OverlayOtaFixtures.Member
import com.phoshdroid.app.launch.OverlayOtaFixtures.SymlinkMember
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class OverlayBundleTest {
    @TempDir
    lateinit var work: File

    private val files = mapOf(
        "etc/phoshdroid/start.sh" to "#!/bin/sh\necho start\n",
        "etc/phoshdroid/share/notes.json" to "{}\n",
    )

    private fun staging() = File(work, "staging")

    private fun extract(members: List<Member>, limits: OverlayBundle.Limits = OverlayBundle.Limits()): List<GuestOverlay.Entry> {
        val archive = File(work, "bundle.tar.zst").apply { writeBytes(OverlayOtaFixtures.tarZst(members)) }
        return OverlayBundle.extract(archive, staging(), limits)
    }

    private fun reasonOf(members: List<Member>, limits: OverlayBundle.Limits = OverlayBundle.Limits()): Reason =
        assertThrows(OverlayOtaException::class.java) { extract(members, limits) }.reason

    private fun manifestOf(vararg rows: String) = FileMember("guest-overlay.manifest", ("omdroid-overlay-v1\n" + rows.joinToString("") { "$it\n" }).toByteArray())

    private fun row(path: String, text: String) = "${OverlayOtaFixtures.sha256(text.toByteArray())}\t${text.toByteArray().size}\t$path"

    @Test
    fun `a well formed bundle extracts, and every file matches its manifest`() {
        val entries = extract(OverlayOtaFixtures.overlayMembers(files))
        assertEquals(files.keys.sorted(), entries.map { it.path })
        for ((path, text) in files) assertEquals(text, File(staging(), "guest-overlay/$path").readText())
    }

    @Test
    fun `a member that climbs out of the overlay with dot dot is rejected and nothing is written outside staging`() {
        val members = OverlayOtaFixtures.overlayMembers(files) +
            FileMember("guest-overlay/etc/phoshdroid/../../escape", "pwned".toByteArray())
        assertEquals(Reason.UNSAFE_BUNDLE, reasonOf(members))
        assertFalse(File(staging(), "escape").exists())
        assertFalse(File(work, "escape").exists())
        assertFalse(File(staging(), "guest-overlay/escape").exists())
    }

    @Test
    fun `an absolute member name is rejected`() {
        for (name in listOf("/etc/phoshdroid/start.sh", "/guest-overlay/etc/phoshdroid/start.sh", "/etc/passwd")) {
            val members = OverlayOtaFixtures.overlayMembers(files) + FileMember(name, "x".toByteArray())
            assertEquals(Reason.UNSAFE_BUNDLE, reasonOf(members), name)
        }
    }

    @Test
    fun `members outside etc phoshdroid are rejected even under a valid guest overlay name`() {
        for (name in listOf("guest-overlay/etc/passwd", "guest-overlay/usr/bin/sudo", "guest-overlay/start.sh", "stray.txt")) {
            val members = OverlayOtaFixtures.overlayMembers(files) + FileMember(name, "x".toByteArray())
            assertEquals(Reason.UNSAFE_BUNDLE, reasonOf(members), name)
        }
    }

    @Test
    fun `empty dot and doubled segments, backslashes and control characters are rejected`() {
        val bad = listOf(
            "guest-overlay/etc/phoshdroid//x", "guest-overlay/etc/phoshdroid/./x", "guest-overlay/etc/phoshdroid/a\\b",
            "guest-overlay/etc/phoshdroid/a\nb", "guest-overlay/etc/phoshdroid/a\tb",
        )
        for (name in bad) {
            assertEquals(Reason.UNSAFE_BUNDLE, reasonOf(OverlayOtaFixtures.overlayMembers(files) + FileMember(name, "x".toByteArray())), name)
        }
    }

    @Test
    fun `symbolic links are rejected, including one that points inside the overlay`() {
        for (target in listOf("/etc/shadow", "../../x", "start.sh")) {
            val members = OverlayOtaFixtures.overlayMembers(files) + SymlinkMember("guest-overlay/etc/phoshdroid/link", target)
            assertEquals(Reason.UNSAFE_BUNDLE, reasonOf(members), target)
        }
    }

    @Test
    fun `a directory entry that climbs out is rejected`() {
        assertEquals(Reason.UNSAFE_BUNDLE, reasonOf(OverlayOtaFixtures.overlayMembers(files) + DirMember("guest-overlay/../x")))
        assertEquals(Reason.UNSAFE_BUNDLE, reasonOf(OverlayOtaFixtures.overlayMembers(files) + DirMember("/etc")))
    }

    @Test
    fun `a duplicate member is rejected`() {
        val members = OverlayOtaFixtures.overlayMembers(files) + FileMember("guest-overlay/etc/phoshdroid/start.sh", "other".toByteArray())
        assertEquals(Reason.UNSAFE_BUNDLE, reasonOf(members))
    }

    @Test
    fun `a file whose bytes differ from the manifest is rejected`() {
        val text = "#!/bin/sh\n"
        val members = listOf(
            manifestOf(row("etc/phoshdroid/start.sh", text)),
            FileMember("guest-overlay/etc/phoshdroid/start.sh", "#!/bin/sh\nrm -rf ~\n".toByteArray()),
        )
        assertEquals(Reason.BAD_BUNDLE, reasonOf(members))
        // Same size, different bytes: the size check alone would not catch it.
        val sameSize = listOf(
            manifestOf(row("etc/phoshdroid/start.sh", "AAAA")),
            FileMember("guest-overlay/etc/phoshdroid/start.sh", "BBBB".toByteArray()),
        )
        assertEquals(Reason.BAD_BUNDLE, reasonOf(sameSize))
    }

    @Test
    fun `a file the manifest does not list, or lists but lacks, is rejected`() {
        val unlisted = OverlayOtaFixtures.overlayMembers(files) + FileMember("guest-overlay/etc/phoshdroid/extra.sh", "x".toByteArray())
        assertEquals(Reason.BAD_BUNDLE, reasonOf(unlisted))
        val missing = listOf(manifestOf(row("etc/phoshdroid/start.sh", "x")))
        assertEquals(Reason.BAD_BUNDLE, reasonOf(missing))
    }

    @Test
    fun `a bundle without a manifest, or with a manifest naming a file outside etc phoshdroid, is rejected`() {
        assertEquals(Reason.BAD_BUNDLE, reasonOf(listOf(FileMember("guest-overlay/etc/phoshdroid/start.sh", "x".toByteArray()))))
        val outside = listOf(manifestOf(row("etc/passwd", "x")), FileMember("guest-overlay/etc/passwd", "x".toByteArray()))
        assertEquals(Reason.UNSAFE_BUNDLE, reasonOf(outside))
        assertEquals(Reason.BAD_BUNDLE, reasonOf(listOf(FileMember("guest-overlay.manifest", "not the format\n".toByteArray()))))
    }

    @Test
    fun `member count and expanded size are capped`() {
        val many = OverlayOtaFixtures.overlayMembers((1..6).associate { "etc/phoshdroid/f$it" to "x$it" })
        assertEquals(Reason.UNSAFE_BUNDLE, reasonOf(many, OverlayBundle.Limits(maxEntries = 5)))
        assertEquals(Reason.UNSAFE_BUNDLE, reasonOf(OverlayOtaFixtures.overlayMembers(files), OverlayBundle.Limits(maxExpandedBytes = 10)))
    }

    @Test
    fun `bytes that are not a zstd tar are a bad bundle, not a crash`() {
        val junk = File(work, "junk.tar.zst").apply { writeBytes(ByteArray(2048) { (it * 7).toByte() }) }
        val error = assertThrows(OverlayOtaException::class.java) { OverlayBundle.extract(junk, staging()) }
        assertTrue(error.reason == Reason.BAD_BUNDLE)
    }
}
