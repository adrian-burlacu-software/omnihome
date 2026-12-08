package com.phoshdroid.app.extraction

import com.github.luben.zstd.ZstdCompressCtx
import com.github.luben.zstd.ZstdInputStream
import com.github.luben.zstd.ZstdOutputStream
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import java.io.IOException
import java.util.zip.GZIPOutputStream
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.Paths
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermission.*
import java.security.MessageDigest

class AssetExtractorTest {

    @TempDir
    lateinit var tempDir: File

    /**
     * Stands in for the `android.system.Os` syscall on the JVM: records every
     * call and applies it with NIO, so the archive assertions still see real
     * symbolic links on disk.
     */
    private class RecordingLinkCreator : LinkCreator {
        val calls = mutableListOf<Pair<String, String>>()

        override fun create(target: String, link: String) {
            calls += target to link
            val path = Paths.get(link)
            path.parent?.let { Files.createDirectories(it) }
            Files.deleteIfExists(path)
            Files.createSymbolicLink(path, Paths.get(target))
        }
    }

    /** Production constructs a no-arg extractor; JVM tests inject the seam. */
    private fun newExtractor() = AssetExtractor(RecordingLinkCreator())

    /** The two container formats the extractor has to accept. */
    private enum class Codec { GZIP, ZSTD }

    private fun wrap(baos: ByteArrayOutputStream, codec: Codec): OutputStream = when (codec) {
        Codec.GZIP -> GZIPOutputStream(baos)
        Codec.ZSTD -> ZstdOutputStream(baos)
    }

    private fun createTar(files: Map<String, ByteArray>, codec: Codec = Codec.GZIP): ByteArray {
        val baos = ByteArrayOutputStream()
        wrap(baos, codec).use { gz ->
            TarArchiveOutputStream(gz).use { tar ->
                for ((name, content) in files) {
                    val entry = tar.createArchiveEntry(File(name), name)
                    entry.size = content.size.toLong()
                    tar.putArchiveEntry(entry)
                    tar.write(content)
                    tar.closeArchiveEntry()
                }
            }
        }
        return baos.toByteArray()
    }

    private fun createTarWithLinks(
        files: Map<String, ByteArray>,
        links: List<Pair<String, String>>,
        modes: Map<String, Int> = emptyMap(),
        codec: Codec = Codec.GZIP
    ): ByteArray {
        val baos = ByteArrayOutputStream()
        wrap(baos, codec).use { gz ->
            TarArchiveOutputStream(gz).use { tar ->
                for ((name, content) in files) {
                    val entry = TarArchiveEntry(name)
                    entry.mode = modes[name] ?: TarArchiveEntry.DEFAULT_FILE_MODE
                    entry.size = content.size.toLong()
                    tar.putArchiveEntry(entry)
                    tar.write(content)
                    tar.closeArchiveEntry()
                }
                for ((name, linkTarget) in links) {
                    val entry = TarArchiveEntry(name, TarConstants.LF_LINK)
                    entry.linkName = linkTarget
                    tar.putArchiveEntry(entry)
                    tar.closeArchiveEntry()
                }
            }
        }
        return baos.toByteArray()
    }

    /** An archive holding every entry type the real image uses. */
    private fun createMixedTar(codec: Codec): ByteArray {
        val baos = ByteArrayOutputStream()
        wrap(baos, codec).use { gz ->
            TarArchiveOutputStream(gz).use { tar ->
                val exe = TarArchiveEntry("./usr/bin/tool")
                exe.mode = 0b111_101_101
                exe.size = "#!/bin/sh\n".toByteArray().size.toLong()
                tar.putArchiveEntry(exe)
                tar.write("#!/bin/sh\n".toByteArray())
                tar.closeArchiveEntry()

                val data = TarArchiveEntry("./usr/share/data.txt")
                data.mode = 0b110_100_100
                data.size = 6
                tar.putArchiveEntry(data)
                tar.write("hello\n".toByteArray())
                tar.closeArchiveEntry()

                val symlink = TarArchiveEntry("./usr/bin/tool-link", TarConstants.LF_SYMLINK)
                symlink.linkName = "./usr/bin/tool"
                tar.putArchiveEntry(symlink)
                tar.closeArchiveEntry()

                val hardlink = TarArchiveEntry("./usr/bin/tool-copy", TarConstants.LF_LINK)
                hardlink.linkName = "./usr/share/data.txt"
                tar.putArchiveEntry(hardlink)
                tar.closeArchiveEntry()
            }
        }
        return baos.toByteArray()
    }

    private fun extract(bytes: ByteArray, target: File = tempDir) {
        newExtractor().extract(
            input = ByteArrayInputStream(bytes),
            totalBytes = bytes.size.toLong(),
            targetDir = target
        )
    }

    @Test
    fun `extracts single file from tar zst`() {
        val content = "hello world".toByteArray()
        val archive = createTar(mapOf("test.txt" to content))

        val extractor = newExtractor()
        extractor.extract(
            input = ByteArrayInputStream(archive),
            totalBytes = archive.size.toLong(),
            targetDir = tempDir
        )

        val extracted = File(tempDir, "test.txt")
        assertTrue(extracted.exists())
        assertEquals("hello world", extracted.readText())
    }

    @Test
    fun `extracts nested directory structure`() {
        val archive = createTar(mapOf(
            "usr/bin/hello" to "#!/bin/sh".toByteArray(),
            "etc/config" to "key=value".toByteArray()
        ))

        val extractor = newExtractor()
        extractor.extract(
            input = ByteArrayInputStream(archive),
            totalBytes = archive.size.toLong(),
            targetDir = tempDir
        )

        assertTrue(File(tempDir, "usr/bin/hello").exists())
        assertEquals("key=value", File(tempDir, "etc/config").readText())
    }

    @Test
    fun `reports progress during extraction`() {
        val largeContent = ByteArray(10_000) { it.toByte() }
        val archive = createTar(mapOf("big.bin" to largeContent))

        val progressValues = mutableListOf<Int>()
        val extractor = newExtractor()
        extractor.extract(
            input = ByteArrayInputStream(archive),
            totalBytes = archive.size.toLong(),
            targetDir = tempDir,
            onProgress = { percent -> progressValues.add(percent) }
        )

        assertTrue(progressValues.isNotEmpty())
        assertEquals(100, progressValues.last())
        for (i in 1 until progressValues.size) {
            assertTrue(progressValues[i] >= progressValues[i - 1])
        }
    }

    @Test
    fun `copies a hard link member as a file with the same content`() {
        val content = "elf payload".toByteArray()
        val archive = createTarWithLinks(
            files = mapOf("./usr/bin/ld.bfd" to content),
            links = listOf("./usr/bin/ld" to "./usr/bin/ld.bfd")
        )

        val extractor = newExtractor()
        extractor.extract(
            input = ByteArrayInputStream(archive),
            totalBytes = archive.size.toLong(),
            targetDir = tempDir
        )

        val link = File(tempDir, "usr/bin/ld")
        assertTrue(link.exists())
        assertTrue(Files.isRegularFile(link.toPath()))
        assertFalse(Files.isSymbolicLink(link.toPath()))
        assertArrayEquals(content, link.readBytes())
    }

    @Test
    fun `the copy is independent of its target`() {
        val content = "original bytes".toByteArray()
        val archive = createTarWithLinks(
            files = mapOf("./usr/bin/ld.bfd" to content),
            links = listOf("./usr/bin/ld" to "./usr/bin/ld.bfd")
        )

        val extractor = newExtractor()
        extractor.extract(
            input = ByteArrayInputStream(archive),
            totalBytes = archive.size.toLong(),
            targetDir = tempDir
        )

        File(tempDir, "usr/bin/ld.bfd").writeText("replaced")

        assertEquals("original bytes", File(tempDir, "usr/bin/ld").readText())
    }

    @Test
    fun `keeps the executable bit on a copied hard link`() {
        val archive = createTarWithLinks(
            files = mapOf("./usr/bin/ld.bfd" to "#!/bin/sh\n".toByteArray()),
            links = listOf("./usr/bin/ld" to "./usr/bin/ld.bfd"),
            modes = mapOf("./usr/bin/ld.bfd" to 0b111_101_101)
        )

        val extractor = newExtractor()
        extractor.extract(
            input = ByteArrayInputStream(archive),
            totalBytes = archive.size.toLong(),
            targetDir = tempDir
        )

        assertTrue(File(tempDir, "usr/bin/ld").canExecute())
        assertTrue(Files.getPosixFilePermissions(File(tempDir, "usr/bin/ld").toPath())
            .containsAll(setOf(OWNER_EXECUTE, GROUP_EXECUTE, OTHERS_EXECUTE)))
    }

    @Test
    fun `archive executables retain the execute classes used by guest program discovery`() {
        for (codec in Codec.entries) {
            val target = File(tempDir, codec.name)
            val archive = createTarWithLinks(
                files = mapOf("usr/bin/Xwayland" to "#!/bin/sh\n".toByteArray()),
                links = emptyList(),
                modes = mapOf("usr/bin/Xwayland" to 0b111_101_101),
                codec = codec,
            )
            extract(archive, target)
            val file = File(target, "usr/bin/Xwayland")
            assertTrue(file.canExecute())
            assertTrue(Files.getPosixFilePermissions(file.toPath())
                .containsAll(setOf(OWNER_EXECUTE, GROUP_EXECUTE, OTHERS_EXECUTE)))
        }
    }

    @Test
    fun `private executable hard links do not gain group or other execute permissions`() {
        val archive = createTarWithLinks(
            files = mapOf("usr/bin/private" to "#!/bin/sh\n".toByteArray()),
            links = listOf("usr/bin/private-copy" to "usr/bin/private"),
            modes = mapOf("usr/bin/private" to 0b111_000_000),
        )
        extract(archive)
        for (name in listOf("private", "private-copy")) {
            val permissions = Files.getPosixFilePermissions(File(tempDir, "usr/bin/$name").toPath())
            assertTrue(OWNER_EXECUTE in permissions)
            assertFalse(GROUP_EXECUTE in permissions)
            assertFalse(OTHERS_EXECUTE in permissions)
        }
    }

    @Test
    fun `skips a hard link whose target is missing and still completes`() {
        val archive = createTarWithLinks(
            files = mapOf("etc/hostname" to "guest".toByteArray()),
            links = listOf("./usr/bin/ld" to "./usr/bin/ld.bfd")
        )

        val extractor = newExtractor()
        val digest = extractor.extract(
            input = ByteArrayInputStream(archive),
            totalBytes = archive.size.toLong(),
            targetDir = tempDir
        )

        assertTrue(digest.isNotEmpty())
        assertFalse(File(tempDir, "usr/bin/ld").exists())
        assertEquals(1, extractor.skippedLinks)
    }

    @Test
    fun `counts no skipped links for a normal archive`() {
        val archive = createTarWithLinks(
            files = mapOf("./usr/bin/ld.bfd" to "elf payload".toByteArray()),
            links = listOf("./usr/bin/ld" to "./usr/bin/ld.bfd")
        )

        val extractor = newExtractor()
        extractor.extract(
            input = ByteArrayInputStream(archive),
            totalBytes = archive.size.toLong(),
            targetDir = tempDir
        )

        assertEquals(0, extractor.skippedLinks)
    }

    // The two container formats, each with the full set of entry types.

    @Test
    fun `extracts a gzip image with modes symlinks and hard links`() = assertMixedArchive(Codec.GZIP)

    @Test
    fun `extracts a zstd image with modes symlinks and hard links`() = assertMixedArchive(Codec.ZSTD)

    private fun assertMixedArchive(codec: Codec) {
        extract(createMixedTar(codec))

        assertTrue(File(tempDir, "usr/bin/tool").canExecute(), "$codec: executable bit")
        assertEquals("hello\n", File(tempDir, "usr/share/data.txt").readText())
        val link = File(tempDir, "usr/bin/tool-link")
        assertTrue(Files.isSymbolicLink(link.toPath()), "$codec: symlink not created")
        assertEquals("./usr/bin/tool", Files.readSymbolicLink(link.toPath()).toString())
        val copy = File(tempDir, "usr/bin/tool-copy")
        assertTrue(Files.isRegularFile(copy.toPath()), "$codec: hard link member missing")
        assertEquals("hello\n", copy.readText())
    }

    @Test
    fun `returns the sha256 of the asset bytes for both codecs`() {
        for (codec in Codec.values()) {
            val archive = createMixedTar(codec)
            val digest =
                newExtractor().extract(
                    input = ByteArrayInputStream(archive),
                    totalBytes = archive.size.toLong(),
                    targetDir = File(tempDir, "digest-$codec"),
                )
            // The decompressor may stop short of the stream's end; the drain in
            // extract() is what makes this equal to the file's own digest.
            assertEquals(sha256(archive), digest, "$codec: digest must cover the whole asset")
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    @Test
    fun `extracts a directory file symlink and hard link member through the seam`() {
        val payload = "#!/bin/sh\nexit 0\n".toByteArray()
        val baos = ByteArrayOutputStream()
        GZIPOutputStream(baos).use { gz ->
            TarArchiveOutputStream(gz).use { tar ->
                tar.putArchiveEntry(TarArchiveEntry("./usr/lib", TarConstants.LF_DIR))
                tar.closeArchiveEntry()

                val tool = TarArchiveEntry("./usr/lib/tool")
                tool.mode = 0b111_101_101
                tool.size = payload.size.toLong()
                tar.putArchiveEntry(tool)
                tar.write(payload)
                tar.closeArchiveEntry()

                val symlink = TarArchiveEntry("./usr/lib/tool-link", TarConstants.LF_SYMLINK)
                symlink.linkName = "./usr/lib/tool"
                tar.putArchiveEntry(symlink)
                tar.closeArchiveEntry()

                val hardlink = TarArchiveEntry("./usr/lib/tool-copy", TarConstants.LF_LINK)
                hardlink.linkName = "./usr/lib/tool"
                tar.putArchiveEntry(hardlink)
                tar.closeArchiveEntry()
            }
        }
        val archive = baos.toByteArray()
        val links = RecordingLinkCreator()

        AssetExtractor(links).extract(
            input = ByteArrayInputStream(archive),
            totalBytes = archive.size.toLong(),
            targetDir = tempDir
        )

        val dir = File(tempDir, "usr/lib")
        assertTrue(dir.isDirectory, "directory entry not created")
        assertArrayEquals(payload, File(dir, "tool").readBytes(), "regular file bytes")
        assertTrue(File(dir, "tool").canExecute(), "executable bit")

        val call = links.calls.single()
        assertEquals("./usr/lib/tool", call.first, "the seam must get the entry's linkName")
        assertEquals(
            File(dir, "tool-link").toPath().normalize().toString(),
            File(call.second).toPath().normalize().toString(),
            "the seam must get the link's own absolute path"
        )
        assertTrue(Files.isSymbolicLink(File(dir, "tool-link").toPath()))

        val copy = File(dir, "tool-copy")
        assertTrue(Files.isRegularFile(copy.toPath()), "hard link member missing")
        assertArrayEquals(payload, copy.readBytes(), "hard link copy bytes")
    }

    @Test
    fun `copies a file larger than the shared copy buffer intact`() {
        val payload = ByteArray(600_000) { (it * 7).toByte() }
        val archive = createTar(mapOf("./usr/share/big.bin" to payload))

        newExtractor().extract(
            input = ByteArrayInputStream(archive),
            totalBytes = archive.size.toLong(),
            targetDir = tempDir
        )

        assertArrayEquals(payload, File(tempDir, "usr/share/big.bin").readBytes())
    }

    @Test
    fun `rejects a stream that is neither gzip nor zstd`() {
        val bogus = byteArrayOf(0x00, 0x01, 0x02, 0x03, 0x04, 0x05)
        val thrown = assertThrows(IOException::class.java) {
            newExtractor().extract(ByteArrayInputStream(bogus), bogus.size.toLong(), tempDir)
        }
        assertTrue(thrown.message!!.contains("unknown image compression"), thrown.message)
    }

    /**
     * A few hundred members around the small-file limit: empty files, files of exactly
     * the limit, one byte over it and well over it, execute bits, and symlinks and hard
     * links that name a file queued just before them.
     */
    private fun createBulkTar(codec: Codec): ByteArray {
        val random = java.util.Random(7)
        val baos = ByteArrayOutputStream()
        wrap(baos, codec).use { gz ->
            TarArchiveOutputStream(gz).use { tar ->
                for (i in 0 until 400) {
                    val size =
                        when (i % 40) {
                            0 -> 0
                            1 -> 256 * 1024
                            2 -> 256 * 1024 + 1
                            3 -> 300 * 1024
                            else -> random.nextInt(9000)
                        }
                    val content = ByteArray(size).also(random::nextBytes)
                    val name = "./tree/d${i % 23}/file$i"
                    val entry = TarArchiveEntry(name)
                    entry.mode = if (i % 3 == 0) 0b111_101_101 else 0b110_100_100
                    entry.size = size.toLong()
                    tar.putArchiveEntry(entry)
                    tar.write(content)
                    tar.closeArchiveEntry()
                    if (i % 25 == 7) {
                        val link = TarArchiveEntry("./tree/links/copy$i", TarConstants.LF_LINK)
                        link.linkName = name
                        tar.putArchiveEntry(link)
                        tar.closeArchiveEntry()
                    }
                    if (i % 30 == 9) {
                        val symlink = TarArchiveEntry("./tree/links/sym$i", TarConstants.LF_SYMLINK)
                        symlink.linkName = "../d${i % 23}/file$i"
                        tar.putArchiveEntry(symlink)
                        tar.closeArchiveEntry()
                    }
                }
            }
        }
        return baos.toByteArray()
    }

    /** Every path under [root] with what tells two trees apart: kind, bytes or link target, execute bits. */
    private fun snapshot(root: File): Map<String, String> {
        val base = root.toPath()
        val result = sortedMapOf<String, String>()
        Files.walkFileTree(base, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                result[base.relativize(dir).toString()] = "dir"
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                result[base.relativize(file).toString()] =
                    if (attrs.isSymbolicLink) {
                        "link ${Files.readSymbolicLink(file)}"
                    } else {
                        val digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file))
                        val execute = Files.getPosixFilePermissions(file)
                            .filter { it == OWNER_EXECUTE || it == GROUP_EXECUTE || it == OTHERS_EXECUTE }
                            .sorted()
                        "file ${digest.joinToString("") { "%02x".format(it) }} $execute"
                    }
                return FileVisitResult.CONTINUE
            }
        })
        return result
    }

    @Test
    fun `small file writers leave the same tree and digest as the serial path`() {
        for (codec in Codec.values()) {
            val bytes = createBulkTar(codec)
            val serialDir = File(tempDir, "serial-$codec")
            val pooledDir = File(tempDir, "pooled-$codec")
            val serial = AssetExtractor(RecordingLinkCreator(), 0)
            val pooled = AssetExtractor(RecordingLinkCreator(), 4)

            val serialSha = serial.extract(ByteArrayInputStream(bytes), bytes.size.toLong(), serialDir)
            val pooledSha = pooled.extract(ByteArrayInputStream(bytes), bytes.size.toLong(), pooledDir)

            assertEquals(serialSha, pooledSha, "digest must not depend on who writes the files")
            assertEquals(0, serial.skippedLinks)
            assertEquals(0, pooled.skippedLinks)
            val expected = snapshot(serialDir)
            // 400 files, 16 hard-link copies, 14 symlinks, 23 + 2 directories and the root.
            assertEquals(400 + 16 + 14 + 23 + 2 + 1, expected.size)
            assertEquals(expected, snapshot(pooledDir))
        }
    }

    @Test
    fun `a repeated member name keeps archive order with writers`() {
        val baos = ByteArrayOutputStream()
        GZIPOutputStream(baos).use { gz ->
            TarArchiveOutputStream(gz).use { tar ->
                fun file(name: String, text: String) {
                    val entry = TarArchiveEntry(name)
                    entry.size = text.toByteArray().size.toLong()
                    tar.putArchiveEntry(entry)
                    tar.write(text.toByteArray())
                    tar.closeArchiveEntry()
                }
                file("anchor.txt", "anchor")
                for (round in 0 until 40) {
                    // The same name twice in a row: the second arrives while the first is queued.
                    file("dup$round.txt", "first")
                    file("./dup$round.txt", "second")
                    // A file replaced by a symlink of the same name.
                    file("swap$round", "file")
                    val symlink = TarArchiveEntry("swap$round", TarConstants.LF_SYMLINK)
                    symlink.linkName = "anchor.txt"
                    tar.putArchiveEntry(symlink)
                    tar.closeArchiveEntry()
                }
            }
        }
        val bytes = baos.toByteArray()
        val target = File(tempDir, "repeated")

        AssetExtractor(RecordingLinkCreator(), 4).extract(ByteArrayInputStream(bytes), bytes.size.toLong(), target)

        for (round in 0 until 40) {
            assertEquals("second", File(target, "dup$round.txt").readText(), "dup$round.txt")
            assertTrue(Files.isSymbolicLink(File(target, "swap$round").toPath()), "swap$round must end as the link")
        }
    }

    @Test
    fun `a failed small file write fails the extraction on either path`() {
        val bytes =
            createTar(
                linkedMapOf(
                    "a.txt" to "a".toByteArray(),
                    "blocked" to "cannot be created".toByteArray(),
                    "b.txt" to "b".toByteArray(),
                ),
            )
        for (threads in listOf(0, 4)) {
            // A directory already sits where the member has to be written.
            val target = File(tempDir, "blocked-$threads")
            File(target, "blocked").mkdirs()
            assertThrows(IOException::class.java) {
                AssetExtractor(RecordingLinkCreator(), threads)
                    .extract(ByteArrayInputStream(bytes), bytes.size.toLong(), target)
            }
        }
    }

    /** No thread of a finished extraction is still alive. */
    private fun assertNoExtractionThreads() {
        var live = emptyList<String>()
        repeat(400) {
            live = Thread.getAllStackTraces().keys.filter { it.isAlive && it.name.startsWith("guest-image-") }.map { it.name }
            if (live.isEmpty()) return
            Thread.sleep(5)
        }
        fail<Unit>("extraction threads still alive: $live")
    }

    @Test
    fun `a source that fails part-way fails the extraction and ends its threads`() {
        val bytes = createBulkTar(Codec.GZIP)
        val failure = IOException("asset gone")
        val source =
            object : java.io.InputStream() {
                private val wrapped = ByteArrayInputStream(bytes, 0, bytes.size / 2)

                override fun read(): Int = throw UnsupportedOperationException()

                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    val count = wrapped.read(b, off, len)
                    if (count < 0) throw failure
                    return count
                }
            }

        val thrown = assertThrows(IOException::class.java) {
            AssetExtractor(RecordingLinkCreator(), 4).extract(source, bytes.size.toLong(), File(tempDir, "half"))
        }

        assertSame(failure, thrown)
        assertNoExtractionThreads()
    }

    @Test
    fun `an unknown stream and a finished extraction leave no thread behind`() {
        assertThrows(IOException::class.java) {
            AssetExtractor(RecordingLinkCreator(), 4)
                .extract(ByteArrayInputStream(ByteArray(4096) { 0x42 }), 4096, File(tempDir, "unknown"))
        }
        assertNoExtractionThreads()

        val bytes = createBulkTar(Codec.ZSTD)
        AssetExtractor(RecordingLinkCreator(), 4).extract(ByteArrayInputStream(bytes), bytes.size.toLong(), File(tempDir, "done"))
        assertNoExtractionThreads()
    }

    @Test
    fun `an image cut short fails the extraction on either path and ends its threads`() {
        for (codec in Codec.values()) {
            val whole = createBulkTar(codec)
            val bytes = whole.copyOf(whole.size / 2)
            for (threads in listOf(0, 4)) {
                assertThrows(IOException::class.java, {
                    AssetExtractor(RecordingLinkCreator(), threads)
                        .extract(ByteArrayInputStream(bytes), bytes.size.toLong(), File(tempDir, "cut-$codec-$threads"))
                }, "$codec with $threads writers")
            }
            assertNoExtractionThreads()
        }
    }

    /** The decompressed stream of [image] again, cut into zstd frames of [frameBytes] that declare their size. */
    private fun reframe(image: ByteArray, frameBytes: Int): ByteArray {
        val stream = ZstdInputStream(ByteArrayInputStream(image)).use { it.readBytes() }
        val out = ByteArrayOutputStream()
        ZstdCompressCtx().use { context ->
            context.setLevel(3)
            context.setChecksum(true)
            context.setContentSize(true)
            var at = 0
            while (at < stream.size) {
                val end = minOf(stream.size, at + frameBytes)
                out.write(context.compress(stream.copyOfRange(at, end)))
                at = end
            }
        }
        return out.toByteArray()
    }

    @Test
    fun `a framed image unpacks to the same tree as its single frame twin`() {
        val single = createBulkTar(Codec.ZSTD)
        // Cut wherever the bytes fall: in the middle of members and of their headers.
        val framed = reframe(single, 48 * 1024 + 7)
        val expected = File(tempDir, "single")
        AssetExtractor(RecordingLinkCreator(), 4).extract(ByteArrayInputStream(single), single.size.toLong(), expected)
        val tree = snapshot(expected)

        val side = AssetExtractor(RecordingLinkCreator(), 4, 3, 1L shl 20)
        val digest = side.extract(ByteArrayInputStream(framed), framed.size.toLong(), File(tempDir, "framed"))
        assertEquals(tree, snapshot(File(tempDir, "framed")))
        assertEquals(sha256(framed), digest, "the digest is the framed asset's")
        assertTrue(side.parallelFrames > 100, "frames decoded side by side: ${side.parallelFrames}")

        // One decoder, and the serial path: the same frames through the streaming decoder.
        for ((name, extractor) in listOf(
            "one-decoder" to AssetExtractor(RecordingLinkCreator(), 4, 1, 1L shl 20),
            "serial" to AssetExtractor(RecordingLinkCreator(), 0),
        )) {
            assertEquals(sha256(framed), extractor.extract(ByteArrayInputStream(framed), framed.size.toLong(), File(tempDir, name)))
            assertEquals(tree, snapshot(File(tempDir, name)), name)
            assertEquals(0, extractor.parallelFrames, name)
        }
        assertNoExtractionThreads()
    }

    @Test
    fun `a framed image cut short fails the extraction and ends its threads`() {
        val framed = reframe(createBulkTar(Codec.ZSTD), 48 * 1024 + 7)
        for (keep in listOf(framed.size / 2, framed.size - 9)) {
            val bytes = framed.copyOf(keep)
            assertThrows(IOException::class.java, {
                AssetExtractor(RecordingLinkCreator(), 4, 3, 1L shl 20)
                    .extract(ByteArrayInputStream(bytes), bytes.size.toLong(), File(tempDir, "cut-$keep"))
            }, "cut at $keep of ${framed.size}")
            assertNoExtractionThreads()
        }
    }

    @Test
    fun `progress is reported on the calling thread when another thread reads`() {
        val bytes = createBulkTar(Codec.GZIP)
        val caller = Thread.currentThread()
        val threads = HashSet<Thread>()
        val values = mutableListOf<Int>()

        AssetExtractor(RecordingLinkCreator(), 4).extract(
            input = ByteArrayInputStream(bytes),
            totalBytes = bytes.size.toLong(),
            targetDir = File(tempDir, "progress"),
            onProgress = { percent ->
                threads += Thread.currentThread()
                values += percent
            },
        )

        assertEquals(setOf(caller), threads)
        assertEquals(100, values.last())
        assertEquals(values.sorted(), values)
        assertTrue(values.size > 2, "progress moved in steps: $values")
    }

    /**
     * Real-image extraction, off by default: set OMDROID_IMAGE to the packed asset
     * (rootfs.bin) and optionally OMDROID_IMAGE_TARGET to a directory with ~4 GB
     * free (defaults to the JUnit temp dir), and OMDROID_IMAGE_ENTRIES to the
     * expected number of non-directory members to check the count.
     */
    @Test
    fun `extracts the real image when OMDROID_IMAGE names it`() {
        val imagePath = System.getenv("OMDROID_IMAGE")
        assumeTrue(imagePath != null && File(imagePath).isFile, "OMDROID_IMAGE not set")
        val target = File(System.getenv("OMDROID_IMAGE_TARGET") ?: tempDir.path)
        val image = File(requireNotNull(imagePath))

        val extractor = newExtractor()
        val outcome =
            GuestImageInstaller.ensure(
                targetDir = target,
                image = GuestImage(image.name, 1),
                openAsset = { image.inputStream() },
                extractor = extractor,
            )

        // A second run over the same target (the release variant of this task)
        // finds the marker and skips on purpose, so assert the tree either way.
        // Delete OMDROID_IMAGE_TARGET to force a fresh extraction.
        assertTrue(
            outcome is GuestImageOutcome.Extracted || outcome is GuestImageOutcome.Skipped,
            "unexpected outcome $outcome",
        )
        if (outcome is GuestImageOutcome.Extracted) {
            assertEquals(sha256(image), outcome.sha256, "digest must be the asset's")
        }
        assertEquals(image.name, GuestImageStamp.read(File(target, ".extraction_complete"))?.asset)
        assertEquals(0, extractor.skippedLinks, "hard-link members missing from their targets")
        assertTrue(File(target, "etc/phoshdroid/start.sh").isFile, "guest session script missing")
        assertTrue(File(target, "usr/bin/cage").isFile, "parent compositor missing")

        System.getenv("OMDROID_IMAGE_ENTRIES")?.toIntOrNull()?.let { expected ->
            // walkFileTree does not follow symlinks (the guest has directory
            // symlinks that would loop otherwise); every non-directory entry is
            // materialised, hard-link members as copies, plus the marker.
            var count = 0
            Files.walkFileTree(target.toPath(), object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (!attrs.isDirectory) count++
                    return FileVisitResult.CONTINUE
                }
            })
            assertEquals(expected + 1, count, "extracted non-directory members plus the marker")
        }
    }
}
