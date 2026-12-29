package com.phoshdroid.app.extraction

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

class BasePackTest {
    @TempDir lateinit var dir: File

    private val payload = ByteArray(3_000_000) { (it * 31 + it / 7).toByte() }
    private val sha = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }

    private fun manifest(bytes: Long = payload.size.toLong(), digest: String = sha) =
        BasePack.Manifest.parse(
            """
            format=1
            repository=example/repo
            tag=base-1
            files=rootfs.bin
            rootfs.bin.bytes=$bytes
            rootfs.bin.sha256=$digest
            """.trimIndent().byteInputStream(),
        )

    /** A server that serves [payload] from the requested offset, optionally cutting off. */
    private class Server(val data: ByteArray) : BasePack.Fetch {
        val offsets = mutableListOf<Long>()
        var cutAfter: Int? = null // bytes per response before the connection drops
        var ignoreRange = false
        var corruptAt: Int? = null
        var failures = 0 // responses that throw before sending anything

        override fun get(url: String, offset: Long): BasePack.Response {
            offsets += offset
            if (failures > 0) { failures--; throw IOException("network down") }
            val start = if (ignoreRange) 0 else offset.toInt()
            val body = data.copyOfRange(start, data.size)
            corruptAt?.let { if (it - start in body.indices) body[it - start] = (body[it - start] + 1).toByte() }
            val sent = cutAfter?.let { body.copyOf(minOf(it, body.size)) } ?: body
            return BasePack.Response(if (ignoreRange || offset == 0L) 200 else 206, ByteArrayInputStream(sent))
        }
    }

    private fun pack(server: BasePack.Fetch, m: BasePack.Manifest = manifest(), apk: Map<String, ByteArray> = emptyMap()) =
        BasePack(dir, m, inApk = { it in apk }, openFromApk = { ByteArrayInputStream(apk.getValue(it)) }, fetch = server, sleep = {})

    private fun InputStream.all() = use { it.readBytes() }

    @Test fun `manifest builds the release asset url`() {
        val e = manifest().files.getValue("rootfs.bin")
        assertEquals("https://github.com/example/repo/releases/download/base-1/rootfs.bin", e.url)
        assertEquals(payload.size.toLong(), e.bytes)
    }

    @Test fun `downloads, verifies and keeps a file, then opens it without the network`() {
        val server = Server(payload)
        val p = pack(server)
        assertFalse(p.available("rootfs.bin"))
        assertEquals(payload.size.toLong(), p.missingBytes(listOf("rootfs.bin")))
        assertArrayEquals(payload, p.open("rootfs.bin").all())
        assertTrue(p.available("rootfs.bin"))
        assertEquals(0L, p.missingBytes(listOf("rootfs.bin")))
        p.open("rootfs.bin").close()
        assertEquals(listOf(0L), server.offsets)
    }

    @Test fun `an interrupted download resumes where it stopped`() {
        val server = Server(payload).apply { cutAfter = 1_000_000 }
        val progress = mutableListOf<Long>()
        pack(server).ensure("rootfs.bin") { progress += it.done }
        assertEquals(listOf(0L, 1_000_000L, 2_000_000L), server.offsets)
        assertArrayEquals(payload, File(dir, "rootfs.bin").readBytes())
        assertEquals(payload.size.toLong(), progress.last())
    }

    @Test fun `a server that ignores the range starts the file over`() {
        File(dir, "rootfs.bin.part").writeBytes(payload.copyOf(500_000))
        val server = Server(payload).apply { ignoreRange = true }
        pack(server).ensure("rootfs.bin")
        assertArrayEquals(payload, File(dir, "rootfs.bin").readBytes())
    }

    @Test fun `a corrupted download is discarded and reported`() {
        val server = Server(payload).apply { corruptAt = 123_456 }
        val e = assertThrows(BasePack.DownloadException::class.java) { pack(server).ensure("rootfs.bin") }
        assertTrue(e.message!!.contains("checksum"))
        assertFalse(File(dir, "rootfs.bin").exists())
        assertFalse(File(dir, "rootfs.bin.part").exists())
    }

    @Test fun `network failures are retried, and give up eventually`() {
        val flaky = Server(payload).apply { failures = 2 }
        pack(flaky).ensure("rootfs.bin")
        assertTrue(File(dir, "rootfs.bin").isFile)
        File(dir, "rootfs.bin").delete()
        File(dir, "rootfs.bin.ok").delete()
        val down = Server(payload).apply { failures = 100 }
        assertThrows(BasePack.DownloadException::class.java) { pack(down).ensure("rootfs.bin") }
    }

    @Test fun `a file the APK carries is read from the APK`() {
        val server = Server(payload)
        val p = pack(server, apk = mapOf("rootfs.bin" to payload))
        assertTrue(p.available("rootfs.bin"))
        assertArrayEquals(payload, p.open("rootfs.bin").all())
        assertTrue(server.offsets.isEmpty())
    }

    @Test fun `a kept file whose record does not match is downloaded again`() {
        val p = pack(Server(payload))
        p.ensure("rootfs.bin")
        File(dir, "rootfs.bin.ok").writeText("0".repeat(64))
        assertFalse(p.available("rootfs.bin"))
        p.ensure("rootfs.bin")
        assertTrue(p.available("rootfs.bin"))
    }

    @Test fun `too little space is refused before downloading`() {
        val server = Server(payload)
        val p = BasePack(dir, manifest(), { false }, { error("no") }, server, freeBytes = { 1_000L }, sleep = {})
        assertThrows(BasePack.DownloadException::class.java) { p.ensure("rootfs.bin") }
        assertTrue(server.offsets.isEmpty())
    }
}
