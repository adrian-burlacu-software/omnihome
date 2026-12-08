package com.phoshdroid.app.extraction

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest

/**
 * [TarReader] against the commons-compress reader it replaces on the full-image path:
 * the same archive must list the same members, in the same order, with the same bytes.
 */
class TarReaderTest {
    private data class Seen(
        val name: String,
        val kind: TarKind,
        val size: Long,
        val link: String,
        val execute: Int,
        val sha256: String,
    )

    private fun sha(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** The reference reader, with the extractor's own order of kind tests. */
    private fun reference(archive: ByteArray): List<Seen> {
        val seen = mutableListOf<Seen>()
        TarArchiveInputStream(ByteArrayInputStream(archive)).use { tar ->
            var entry = tar.nextEntry
            while (entry != null) {
                val kind =
                    when {
                        entry.isDirectory -> TarKind.DIRECTORY
                        entry.isSymbolicLink -> TarKind.SYMLINK
                        entry.isLink -> TarKind.HARD_LINK
                        else -> TarKind.FILE
                    }
                val data = ByteArrayOutputStream()
                val buffer = ByteArray(700)
                var read = tar.read(buffer)
                while (read > 0) {
                    data.write(buffer, 0, read)
                    read = tar.read(buffer)
                }
                seen += Seen(entry.name.trimStart('/'), kind, entry.size, entry.linkName, entry.mode and 0b001_001_001, sha(data.toByteArray()))
                entry = tar.nextEntry
            }
        }
        return seen
    }

    private fun lean(archive: ByteArray): List<Seen> {
        val seen = mutableListOf<Seen>()
        val tar = TarReader(ByteArrayInputStream(archive))
        var member = tar.next()
        while (member != null) {
            val data = ByteArrayOutputStream()
            val buffer = ByteArray(700)
            var read = tar.read(buffer, 0, buffer.size)
            while (read > 0) {
                data.write(buffer, 0, read)
                read = tar.read(buffer, 0, buffer.size)
            }
            seen += Seen(member.name.trimStart('/'), member.kind, member.size, member.linkName, member.mode and 0b001_001_001, sha(data.toByteArray()))
            member = tar.next()
        }
        return seen
    }

    private val longDirectory = "usr/share/" + "a-rather-long-directory-name/".repeat(5)

    /** Every member shape the images hold, with names on both sides of the 100-byte field. */
    private fun archive(longFileMode: Int, bigNumberMode: Int = TarArchiveOutputStream.BIGNUMBER_ERROR): ByteArray {
        val random = java.util.Random(11)
        val out = ByteArrayOutputStream()
        TarArchiveOutputStream(out).use { tar ->
            tar.setLongFileMode(longFileMode)
            tar.setBigNumberMode(bigNumberMode)
            tar.setAddPaxHeadersForNonAsciiNames(longFileMode == TarArchiveOutputStream.LONGFILE_POSIX)
            fun file(name: String, size: Int, mode: Int = 0b110_100_100) {
                val entry = TarArchiveEntry(name)
                entry.mode = mode
                entry.size = size.toLong()
                tar.putArchiveEntry(entry)
                tar.write(ByteArray(size).also(random::nextBytes))
                tar.closeArchiveEntry()
            }
            fun link(name: String, target: String, type: Byte) {
                val entry = TarArchiveEntry(name, type)
                entry.linkName = target
                tar.putArchiveEntry(entry)
                tar.closeArchiveEntry()
            }
            tar.putArchiveEntry(TarArchiveEntry("./usr/"))
            tar.closeArchiveEntry()
            file("./usr/empty", 0)
            file("./usr/one-block", 512)
            file("./usr/one-over", 513)
            file("./usr/bin/tool", 1999, 0b111_101_101)
            file("./usr/private-tool", 10, 0b111_000_000)
            tar.putArchiveEntry(TarArchiveEntry("./$longDirectory"))
            tar.closeArchiveEntry()
            file("./${longDirectory}a-file-whose-name-is-past-the-header-field.txt", 4097)
            link("./usr/bin/tool-link", "tool", TarConstants.LF_SYMLINK)
            link("./usr/long-link", "../$longDirectory" + "target", TarConstants.LF_SYMLINK)
            link("./usr/bin/tool-copy", "./usr/bin/tool", TarConstants.LF_LINK)
            link("./${longDirectory}long-hard-link", "./${longDirectory}a-file-whose-name-is-past-the-header-field.txt", TarConstants.LF_LINK)
            link("./usr/fifo", "", TarConstants.LF_FIFO)
            if (longFileMode == TarArchiveOutputStream.LONGFILE_POSIX) file("./usr/share/日本語/naïve.txt", 33)
            file("./usr/last", 7)
        }
        return out.toByteArray()
    }

    /** One raw header block: [name] with a ustar [prefix], no tool involved. */
    private fun ustarBlock(name: String, prefix: String, size: Int, type: Char, checksumDelta: Int = 0): ByteArray {
        val block = ByteArray(512)
        fun put(offset: Int, text: String) = text.toByteArray(Charsets.UTF_8).copyInto(block, offset)
        put(0, name)
        put(100, "0000644\u0000")
        put(108, "0000000\u0000")
        put(116, "0000000\u0000")
        put(124, "%011o\u0000".format(size))
        put(136, "00000000000\u0000")
        block[156] = type.code.toByte()
        put(257, "ustar\u000000")
        put(345, prefix)
        for (index in 148 until 156) block[index] = ' '.code.toByte()
        val sum = block.sumOf { it.toInt() and 0xff } + checksumDelta
        put(148, "%06o\u0000 ".format(sum))
        return block
    }

    @Test
    fun `lists a GNU long-name archive like the reference reader`() {
        val bytes = archive(TarArchiveOutputStream.LONGFILE_GNU)
        val expected = reference(bytes)
        assertEquals(14, expected.size)
        assertEquals(expected, lean(bytes))
    }

    @Test
    fun `lists a pax archive like the reference reader`() {
        val bytes = archive(TarArchiveOutputStream.LONGFILE_POSIX, TarArchiveOutputStream.BIGNUMBER_POSIX)
        val expected = reference(bytes)
        assertEquals(15, expected.size)
        assertTrue(expected.any { it.name.endsWith("naïve.txt") })
        assertEquals(expected, lean(bytes))
    }

    @Test
    fun `joins a ustar prefix like the reference reader`() {
        val data = "prefixed".toByteArray()
        val bytes = ustarBlock("file.txt", "some/deep/dir", data.size, '0') + data.copyOf(512) + ByteArray(1024)
        val expected = reference(bytes)
        assertEquals("some/deep/dir/file.txt", expected.single().name)
        assertEquals(expected, lean(bytes))
    }

    @Test
    fun `ends cleanly where the stream stops on a block boundary`() {
        val data = "x".toByteArray()
        val bytes = ustarBlock("only", "", data.size, '0') + data.copyOf(512)
        val tar = TarReader(ByteArrayInputStream(bytes))
        assertEquals("only", tar.next()?.name)
        assertNull(tar.next())
    }

    @Test
    fun `refuses a corrupt header a cut-off member and a sparse member`() {
        val data = ByteArray(600) { 1 }
        val corrupt = ustarBlock("a", "", 0, '0', checksumDelta = 1) + ByteArray(1024)
        assertThrows(IOException::class.java) { TarReader(ByteArrayInputStream(corrupt)).next() }

        val cut = ustarBlock("a", "", data.size, '0') + data.copyOf(300)
        val tar = TarReader(ByteArrayInputStream(cut))
        assertEquals("a", tar.next()?.name)
        assertThrows(IOException::class.java) { tar.next() }

        val halfHeader = ustarBlock("a", "", 0, '0').copyOf(200)
        assertThrows(IOException::class.java) { TarReader(ByteArrayInputStream(halfHeader)).next() }

        val sparse = ustarBlock("a", "", 0, 'S') + ByteArray(1024)
        assertThrows(IOException::class.java) { TarReader(ByteArrayInputStream(sparse)).next() }
    }
}
