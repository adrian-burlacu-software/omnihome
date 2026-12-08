package com.phoshdroid.app.launch

import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class HostRuntimeUpdateTest {
    @TempDir lateinit var directory: File
    private val payload = "verified host archive".toByteArray()
    private fun manifest(bytes: ByteArray = payload) = HostRuntimeUpdate.Manifest(
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }, bytes.size.toLong(), 128,
    )
    private fun extracted(target: File): Boolean {
        for (name in listOf("bin/pulseaudio", "lib/pulseaudio/modules/module-aaudio-sink.so")) {
            File(target, name).apply { parentFile!!.mkdirs(); writeText("audio") }
        }
        return true
    }

    @Test fun `update leaves old prefix and guest data untouched and skips an installed payload`() {
        val guest = File(directory, "usr/var/lib/proot-distro/installed-rootfs/omarchy/home/omarchy/user.txt")
        guest.parentFile!!.mkdirs()
        guest.writeText("keep user data")
        val update = HostRuntimeUpdate(File(directory, "host-runtime"))
        val result = update.prepare(manifest(), { payload.inputStream() }) { _, target -> extracted(target) }
        assertEquals("keep user data", guest.readText())
        assertEquals(result, update.installed(manifest()))
        assertEquals(result, update.prepare(manifest(), { error("must not read asset again") }) { _, _ -> error("must not extract again") })
    }

    @Test fun `bad checksum cannot publish a runtime or invoke the extractor`() {
        val parent = File(directory, "host-runtime")
        assertThrows(IllegalStateException::class.java) {
            HostRuntimeUpdate(parent).prepare(manifest(), { ByteArray(payload.size).inputStream() }) { _, _ -> error("must not extract") }
        }
        assertTrue(parent.listFiles()!!.isEmpty())
    }

    @Test fun `the payload is unpacked straight from the asset with no copy beside the stage`() {
        val parent = File(directory, "host-runtime")
        var during = emptyList<String>()
        HostRuntimeUpdate(parent).prepare(manifest(), { payload.inputStream() }) { input, target ->
            assertArrayEquals(payload, input.readBytes())
            during = parent.list()!!.sorted()
            extracted(target)
        }
        assertEquals(listOf(".stage-${manifest().sha256}"), during)
    }

    @Test fun `a payload that changes between verification and unpacking is not published`() {
        val parent = File(directory, "host-runtime")
        var opened = 0
        assertThrows(IllegalStateException::class.java) {
            HostRuntimeUpdate(parent).prepare(
                manifest(),
                { if (opened++ == 0) payload.inputStream() else ByteArray(payload.size).inputStream() },
            ) { input, target ->
                input.readBytes()
                extracted(target)
            }
        }
        assertEquals(2, opened)
        assertTrue(parent.listFiles()!!.isEmpty())
    }

    @Test fun `an extractor that closes the payload unread is not published`() {
        val parent = File(directory, "host-runtime")
        assertThrows(IllegalStateException::class.java) {
            HostRuntimeUpdate(parent).prepare(manifest(), { payload.inputStream() }) { input, target ->
                input.close()
                extracted(target)
            }
        }
        assertTrue(parent.listFiles()!!.isEmpty())
    }

    @Test fun `a payload copy left by an older build is removed`() {
        val parent = File(directory, "host-runtime").apply { mkdir() }
        File(parent, ".download-${manifest().sha256}").writeText("stale copy")
        HostRuntimeUpdate(parent).prepare(manifest(), { payload.inputStream() }) { _, target -> extracted(target) }
        assertEquals(listOf(manifest().sha256), parent.list()!!.toList())
    }

    @Test fun `interrupted extraction keeps the previous version and retries cleanly`() {
        val parent = File(directory, "host-runtime")
        val update = HostRuntimeUpdate(parent)
        val previous = update.prepare(manifest(), { payload.inputStream() }) { _, target -> extracted(target) }
        val next = "next host archive".toByteArray()
        assertThrows(IllegalStateException::class.java) {
            update.prepare(manifest(next), { next.inputStream() }) { _, target ->
                File(target, "partial").writeText("interrupted")
                error("interrupted")
            }
        }
        assertEquals(previous, update.installed(manifest()))
        assertEquals(listOf(previous), parent.listFiles()!!.toList())
        val current = update.prepare(manifest(next), { next.inputStream() }) { _, target -> extracted(target) }
        assertEquals(current, update.installed(manifest(next)))
        assertTrue(previous.isDirectory)
    }

    @Test fun `cleanup unlinks a leftover staging symlink without traversing it`() {
        val parent = File(directory, "host-runtime").apply { mkdir() }
        val outside = File(directory, "preserved").apply { mkdir() }
        File(outside, "user.txt").writeText("keep")
        Files.createSymbolicLink(File(parent, ".stage-${manifest().sha256}").toPath(), outside.toPath())
        HostRuntimeUpdate(parent).prepare(manifest(), { payload.inputStream() }) { _, target -> extracted(target) }
        assertEquals("keep", File(outside, "user.txt").readText())
    }

    @Test fun `a symlink parent is rejected while an incomplete live dir or live symlink is cleared and replaced`() {
        val outside = File(directory, "preserved").apply { mkdir() }
        File(outside, "user.txt").writeText("keep")
        val parent = File(directory, "host-runtime")
        Files.createSymbolicLink(parent.toPath(), outside.toPath())
        assertThrows(IllegalStateException::class.java) {
            HostRuntimeUpdate(parent).prepare(manifest(), { payload.inputStream() }) { _, target -> extracted(target) }
        }
        Files.delete(parent.toPath())

        // An incomplete live directory (even with a read-only subdir) is deleted and replaced cleanly.
        val live = File(parent, manifest().sha256).apply { mkdirs() }
        val roDir = File(live, "bin").apply { mkdirs() }
        File(roDir, "partial.txt").writeText("incomplete")
        roDir.setWritable(false)
        val result = HostRuntimeUpdate(parent).prepare(manifest(), { payload.inputStream() }) { _, target -> extracted(target) }
        assertEquals(live, result)
        assertEquals(live, HostRuntimeUpdate(parent).installed(manifest()))
        assertFalse(File(live, "bin/partial.txt").exists())

        // A stale symlink at live is unlinked without touching files in its target.
        val next = "next archive after symlink".toByteArray()
        val nextManifest = manifest(next)
        val liveLink = File(parent, nextManifest.sha256)
        Files.createSymbolicLink(liveLink.toPath(), outside.toPath())
        val nextResult = HostRuntimeUpdate(parent).prepare(nextManifest, { next.inputStream() }) { _, target -> extracted(target) }
        assertEquals(liveLink, nextResult)
        assertEquals("keep", File(outside, "user.txt").readText())
    }
}
