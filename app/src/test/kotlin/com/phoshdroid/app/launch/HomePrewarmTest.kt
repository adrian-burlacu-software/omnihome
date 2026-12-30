package com.phoshdroid.app.launch

import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class HomePrewarmTest {
    @TempDir lateinit var parent: File
    private val root get() = File(parent, "omarchy")
    private val graphics = "test cohort"
    private val requirement = GuestRuntimeCompatibility.Requirement(
        "1-1", MessageDigest.getInstance("SHA-256").digest(graphics.toByteArray()).joinToString("") { "%02x".format(it) },
        "a".repeat(64),
    )

    private fun file(path: String, text: String = "") = File(root, path).apply {
        parentFile!!.mkdirs()
        writeText(text)
    }

    private fun install() {
        file(".extraction_complete")
        file("var/lib/pacman/local/omdroid-graphics-runtime-1-1/desc",
            "%NAME%\nomdroid-graphics-runtime\n\n%VERSION%\n1-1\n\n%ARCH%\naarch64\n")
        file("usr/share/omdroid/graphics-runtime.json", graphics)
        file("usr/share/omdroid/runtime-target", checkNotNull(requirement.targetId))
        file("usr/bin/dbus-daemon", "1234")
    }

    private fun read(imageReady: Boolean = true, keepReading: () -> Boolean = { true }) =
        HomePrewarm.read(GuestRootUpdate(parent, "omarchy"), requirement, { imageReady }, keepReading)

    @Test fun `skips an absent workspace without creating or extracting anything`() {
        assertNull(read())
        assertFalse(root.exists())
    }

    @Test fun `skips pending resets overlays and desktop recovery`() {
        install()
        val reset = File(parent, ".omarchy-reset-requested").apply { writeText("reset") }
        assertNull(read())
        assertTrue(reset.delete())
        assertNull(read(imageReady = false))
        val journal = file("usr/share/.omdroid-desktop-transaction", "unconfirmed")
        assertNull(read())
        assertEquals("unconfirmed", journal.readText())
    }

    @Test fun `an unconfirmed migrated guest is left untouched`() {
        install()
        val roots = GuestRootUpdate(parent, "omarchy", availableBytes = { Long.MAX_VALUE })
        roots.prepare("a".repeat(64)) { }
        assertTrue(roots.pending)
        assertNull(read())
        assertTrue(roots.pending)
    }

    @Test fun `bounds reads and never reuses an earlier target check`() {
        install()
        assertEquals(4, read())
        file("usr/lib/libc.so.6").outputStream().channel.use { channel ->
            channel.position(5 * 1024 * 1024L)
            channel.write(java.nio.ByteBuffer.wrap(byteArrayOf(1)))
        }
        assertEquals(4 * 1024 * 1024, read())
        assertEquals(0, read { false })
        file("usr/share/omdroid/runtime-target", "b".repeat(64))
        assertThrows(IllegalStateException::class.java) { read() }
    }

    @Test fun `ignores file and directory redirects and rejects oversized metadata`() {
        install()
        val outside = File(parent, "outside").apply { mkdir() }
        val libc = File(outside, "libc.so.6").apply { writeText("do not read") }
        Files.createSymbolicLink(File(root, "usr/lib").toPath(), outside.toPath())
        Files.createSymbolicLink(File(root, "usr/bin/bash").toPath(), libc.toPath())
        assertEquals(4, read())
        file(".extraction_complete", "x".repeat(4097))
        assertNull(read())
    }

    @Test fun `only concrete APK assets may defer pinning the Agent page`() {
        val entries = mutableMapOf(
            "etc/phoshdroid/ai/web/index.html" to "<head></head>",
            "etc/phoshdroid/ai/web/assets/main.js" to "verified",
        )
        val pinned = PhoneGuest.pinPage(object : GuestOverlaySource {
            override val origin = "apk"
            override fun manifest() = entries.map { GuestOverlay.Entry(it.key, it.value.length.toLong(), "") }
            override fun open(path: String) = entries.getValue(path).byteInputStream()
        })
        assertTrue(pinned.isInitialized())
        entries.clear()
        assertEquals("verified", pinned.value.asset("/assets/main.js")?.bufferedReader()?.readText())
    }
}
