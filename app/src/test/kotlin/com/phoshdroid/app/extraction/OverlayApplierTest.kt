package com.phoshdroid.app.extraction

import com.phoshdroid.app.extraction.OverlayFixtures.Member
import com.phoshdroid.app.extraction.OverlayFixtures.NioLinkCreator
import com.phoshdroid.app.extraction.OverlayFixtures.overlayTar
import com.phoshdroid.app.extraction.OverlayFixtures.snapshot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files

/** One overlay against a fixture tree: image-updates-formats.md, sections 2 and 4. */
class OverlayApplierTest {

    @TempDir
    lateinit var tempDir: File

    private val tree: File get() = File(tempDir, "tree").apply { mkdirs() }

    private val applied = OverlayApplier.Outcome.Applied

    private fun apply(
        bytes: ByteArray,
        versionCode: Long = 36,
        available: Long = Long.MAX_VALUE,
        log: MutableList<String> = mutableListOf(),
    ): OverlayApplier.Outcome =
        OverlayApplier(AssetExtractor(NioLinkCreator())).apply(
            open = { ByteArrayInputStream(bytes) },
            treeDir = tree,
            versionCode = versionCode,
            keepExisting = GuestImageInstaller::keepGuestHome,
            availableBytes = available,
            onProgress = {},
            log = { log += it },
        )

    private fun write(path: String, content: String, executable: Boolean = false): File =
        File(tree, path).apply {
            parentFile!!.mkdirs()
            writeText(content)
            if (executable) setExecutable(true)
        }

    @Test
    fun `the removal list deletes a file and a directory and leaves the guest home alone`() {
        write("usr/bin/old-tool", "old")
        write("usr/lib/vapoursynth/libvs.so", "vs")
        write("usr/share/listed-dir/user-file", "not in any image")
        write("home/omarchy/notes.txt", "mine")
        File(tree, "home/omarchy/.cache").mkdirs()
        val log = mutableListOf<String>()

        val outcome =
            apply(
                overlayTar(
                    listOf(
                        "/home/omarchy/.cache",
                        "/home/omarchy/notes.txt",
                        "/usr/bin/old-tool",
                        "/usr/lib/vapoursynth",
                        "/usr/lib/vapoursynth/libvs.so",
                        "/usr/share/listed-dir",
                        "/usr/share/never-there",
                    ),
                ),
                log = log,
            )

        assertSame(applied, outcome)
        assertFalse(File(tree, "usr/bin/old-tool").exists())
        assertFalse(File(tree, "usr/lib/vapoursynth").exists(), "a listed directory goes once its listed children are gone")
        assertTrue(File(tree, "usr/lib").isDirectory, "an unlisted parent stays")
        assertEquals("not in any image", File(tree, "usr/share/listed-dir/user-file").readText())
        assertTrue(log.any { "usr/share/listed-dir" in it && "not empty" in it }, log.toString())
        assertEquals("mine", File(tree, "home/omarchy/notes.txt").readText())
        assertTrue(File(tree, "home/omarchy/.cache").isDirectory)
        // A deleted file goes to the overlay's backup rather than nowhere.
        assertEquals("old", File(OverlayBackup.dir(tree, 36), "usr/bin/old-tool").readText())
    }

    @Test
    fun `applying the same overlay twice leaves the tree identical`() {
        write("etc/os-release", "v1")
        write("usr/bin/tool", "#!/bin/sh\necho v1\n", executable = true)
        write("usr/lib/libgone.so", "gone")
        write("home/omarchy/.bashrc", "edited by the user")
        Files.createSymbolicLink(File(tree, "usr/lib/libfoo.so").toPath(), File("libfoo.so.1").toPath())
        val bytes =
            overlayTar(
                listOf("/usr/lib/libgone.so"),
                Member.Regular("./etc/os-release", "v2"),
                Member.Regular("./usr/bin/tool", "#!/bin/sh\necho v2\n", mode = 0b111_101_101),
                Member.Dir("./usr/share/new"),
                Member.Regular("./usr/share/new/readme", "added"),
                Member.Regular("./usr/lib/libfoo.so.2", "foo 2"),
                Member.Symlink("./usr/lib/libfoo.so", "libfoo.so.2"),
                Member.HardLink("./usr/bin/tool-alias", "./usr/bin/tool"),
                Member.Regular("./home/omarchy/.bashrc", "image default"),
            )

        assertSame(applied, apply(bytes))
        val once = snapshot(tree)
        assertSame(applied, apply(bytes))

        assertEquals(once, snapshot(tree), "a second apply changes nothing, backups included")
        assertEquals("v2", File(tree, "etc/os-release").readText())
        assertTrue(File(tree, "usr/bin/tool").canExecute())
        assertEquals("added", File(tree, "usr/share/new/readme").readText())
        assertEquals("libfoo.so.2", Files.readSymbolicLink(File(tree, "usr/lib/libfoo.so").toPath()).toString())
        assertEquals("#!/bin/sh\necho v2\n", File(tree, "usr/bin/tool-alias").readText())
        assertTrue(File(tree, "usr/bin/tool-alias").canExecute())
        assertEquals("edited by the user", File(tree, "home/omarchy/.bashrc").readText())
        assertFalse(File(tree, "usr/lib/libgone.so").exists())
        assertFalse(File(tree, ".omdroid/remove.txt").exists(), "the overlay's metadata is not extracted")
        val backup = OverlayBackup.dir(tree, 36)
        assertEquals("v1", File(backup, "etc/os-release").readText())
        assertEquals("#!/bin/sh\necho v1\n", File(backup, "usr/bin/tool").readText())
        assertEquals("libfoo.so.1", Files.readSymbolicLink(File(backup, "usr/lib/libfoo.so").toPath()).toString())
        assertFalse(File(backup, "usr/share/new/readme").exists(), "an added file has nothing to back up")
    }

    @Test
    fun `NoSpace touches nothing`() {
        write("etc/os-release", "v1")
        val bytes = overlayTar(listOf("/etc/os-release"), Member.Regular("./usr/share/big", "x".repeat(1000)))
        val before = snapshot(tree)
        val required = OverlayApplier.requiredBytes(1000)

        val outcome = apply(bytes, available = required - 1)

        assertEquals(1200L, required, "uncompressed size plus 20%")
        assertEquals(OverlayApplier.Outcome.NoSpace(1200L, 1199L), outcome)
        assertEquals(before, snapshot(tree))
        assertSame(applied, apply(bytes, available = required))
        assertEquals("x".repeat(1000), File(tree, "usr/share/big").readText())
    }

    @Test
    fun `backup keeps an overwritten file and prune keeps only the listed version`() {
        write("usr/bin/tool", "v1")
        assertSame(applied, apply(overlayTar(emptyList(), Member.Regular("./usr/bin/tool", "v2")), versionCode = 36))
        assertSame(applied, apply(overlayTar(emptyList(), Member.Regular("./usr/bin/tool", "v3")), versionCode = 37))
        assertEquals("v1", File(OverlayBackup.dir(tree, 36), "usr/bin/tool").readText())
        assertEquals("v2", File(OverlayBackup.dir(tree, 37), "usr/bin/tool").readText())
        // A link inside a backup is removed, never followed.
        val outside = File(tempDir, "outside").apply { mkdirs() }
        File(outside, "precious").writeText("keep")
        Files.createSymbolicLink(File(OverlayBackup.dir(tree, 36), "escape").toPath(), outside.toPath())

        assertEquals(listOf(36L), OverlayBackup.prune(tree, keep = setOf(37L)))

        assertFalse(OverlayBackup.dir(tree, 36).exists())
        assertEquals("v2", File(OverlayBackup.dir(tree, 37), "usr/bin/tool").readText())
        assertEquals("keep", File(outside, "precious").readText())
        assertEquals("v3", File(tree, "usr/bin/tool").readText())
        assertEquals(emptyList<Long>(), OverlayBackup.prune(tree, keep = setOf(37L)))
    }

    @Test
    fun `a changed type replaces the old entry without writing through it`() {
        val hostFile = File(tempDir, "host-file").apply { writeText("host") }
        File(tree, "etc").mkdirs()
        Files.createSymbolicLink(File(tree, "etc/thing").toPath(), hostFile.toPath())
        write("usr/lib/python/old.py", "old")
        write("usr/share/doc", "a file that becomes a directory")

        val outcome =
            apply(
                overlayTar(
                    listOf("/usr/lib/python/old.py"),
                    Member.Regular("./etc/thing", "guest file"),
                    Member.Regular("./usr/lib/python", "now a file"),
                    Member.Dir("./usr/share/doc"),
                    Member.Regular("./usr/share/doc/README", "inside"),
                ),
            )

        assertSame(applied, outcome)
        assertFalse(Files.isSymbolicLink(File(tree, "etc/thing").toPath()))
        assertEquals("guest file", File(tree, "etc/thing").readText())
        assertEquals("host", hostFile.readText(), "the old link's target is not written")
        assertEquals("now a file", File(tree, "usr/lib/python").readText())
        assertEquals("inside", File(tree, "usr/share/doc/README").readText())
        assertEquals("a file that becomes a directory", File(OverlayBackup.dir(tree, 36), "usr/share/doc").readText())
    }

    @Test
    fun `an archive that is not an overlay fails before touching the tree`() {
        write("etc/os-release", "v1")
        val before = snapshot(tree)

        val noList = apply(overlayTar(emptyList(), Member.Regular("./etc/os-release", "v2"), withRemoveList = false))
        val corrupt = apply(byteArrayOf(0x28, 0xb5.toByte(), 0x2f, 0xfd.toByte(), 1, 2, 3))

        assertTrue(noList is OverlayApplier.Outcome.Failed, "$noList")
        assertTrue(corrupt is OverlayApplier.Outcome.Failed, "$corrupt")
        assertEquals(before, snapshot(tree))
    }
}
