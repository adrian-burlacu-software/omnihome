package com.phoshdroid.app.extraction

import com.github.luben.zstd.ZstdCompressCtx
import com.github.luben.zstd.ZstdInputStream
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

class ZstdFrameInputStreamTest {

    /**
     * Noise, a long run of one byte and text, over and over: a frame cut from it holds
     * raw, run-length and compressed blocks, which are measured three different ways.
     */
    private fun mixed(size: Int): ByteArray {
        val random = java.util.Random(11)
        val out = ByteArrayOutputStream()
        var kind = 0
        while (out.size() < size) {
            val piece = ByteArray(minOf(size - out.size(), if (kind % 3 == 2) 250_000 else 300_000))
            when (kind++ % 3) {
                0 -> random.nextBytes(piece)
                1 -> piece.fill(7)
                else -> for (i in piece.indices) piece[i] = ('a'.code + (i * 7 + i / 13) % 23).toByte()
            }
            out.write(piece)
        }
        return out.toByteArray()
    }

    private fun frame(content: ByteArray, declareSize: Boolean = true): ByteArray =
        ZstdCompressCtx().use { context ->
            context.setLevel(3)
            context.setChecksum(true)
            context.setContentSize(declareSize)
            context.compress(content)
        }

    private fun frames(data: ByteArray, frameBytes: Int, declareSize: (index: Int) -> Boolean = { true }): List<ByteArray> {
        val result = mutableListOf<ByteArray>()
        var at = 0
        while (at < data.size) {
            val end = minOf(data.size, at + frameBytes)
            result += frame(data.copyOfRange(at, end), declareSize(result.size))
            at = end
        }
        return result
    }

    private fun join(frames: List<ByteArray>): ByteArray =
        ByteArrayOutputStream().also { out -> frames.forEach(out::write) }.toByteArray()

    private fun open(bytes: ByteArray, decoders: Int = 3, budget: Long = 8L shl 20) =
        ZstdFrameInputStream(BufferedInputStream(ByteArrayInputStream(bytes)), decoders, budget, "guest-image-decoder")

    /** Where a frame's content size field starts, and how many bytes it has. */
    private fun sizeField(frame: ByteArray): Pair<Int, Int> {
        val descriptor = frame[4].toInt() and 0xff
        val single = descriptor and 0x20 != 0
        val bytes =
            when (descriptor ushr 6) {
                0 -> if (single) 1 else 0
                1 -> 2
                2 -> 4
                else -> 8
            }
        return (5 + if (single) 0 else 1) to bytes
    }

    /** The block types of one frame, walked by the format's rules; fails unless the walk ends where the frame does. */
    private fun blockTypes(frame: ByteArray): List<Int> {
        val (start, bytes) = sizeField(frame)
        var at = start + bytes
        val types = mutableListOf<Int>()
        while (true) {
            val word =
                (frame[at].toInt() and 0xff) or
                    ((frame[at + 1].toInt() and 0xff) shl 8) or
                    ((frame[at + 2].toInt() and 0xff) shl 16)
            val type = (word ushr 1) and 3
            types += type
            at += 3 + if (type == 1) 1 else word ushr 3
            if (word and 1 != 0) break
        }
        if (frame[4].toInt() and 0x04 != 0) at += 4
        assertEquals(frame.size, at, "the walk ends where the frame does")
        return types
    }

    private fun liveThreads(prefix: String): List<String> =
        Thread.getAllStackTraces().keys.filter { it.isAlive && it.name.startsWith(prefix) }.map { it.name }

    private fun assertNoThreads() {
        var live = emptyList<String>()
        repeat(400) {
            live = liveThreads("guest-image-")
            if (live.isEmpty()) return
            Thread.sleep(5)
        }
        fail<Unit>("threads still alive: $live")
    }

    /** Reads to the end or to the failure; the bytes that came before it are in [into]. */
    private fun readAll(stream: InputStream, into: ByteArrayOutputStream) {
        val buffer = ByteArray(8192)
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            into.write(buffer, 0, count)
        }
    }

    private class TrackedSource(bytes: ByteArray) : ByteArrayInputStream(bytes) {
        var closed = false

        override fun close() {
            closed = true
        }
    }

    @Test
    fun `frames come out in order and equal the streaming decoder`() {
        val data = mixed(2_500_000)
        val bytes = join(frames(data, 100_000))

        open(bytes).use { stream ->
            assertArrayEquals(data, stream.readBytes())
            assertEquals(25, stream.parallelFrames)
            assertFalse(stream.streamed)
        }
        assertArrayEquals(data, ZstdInputStream(ByteArrayInputStream(bytes)).use { it.readBytes() })
        assertNoThreads()
    }

    @Test
    fun `raw and run-length blocks are measured right`() {
        val data = mixed(3_000_000)
        val cut = frames(data, 700_000)
        assertEquals(setOf(0, 1, 2), cut.flatMap(::blockTypes).toSet(), "raw, run-length and compressed blocks all occur")

        open(join(cut)).use { stream ->
            assertArrayEquals(data, stream.readBytes())
            assertEquals(5, stream.parallelFrames)
            assertFalse(stream.streamed, "every frame was cut where it ends")
        }
        assertNoThreads()
    }

    @Test
    fun `serves single byte and short reads across frame boundaries`() {
        val data = mixed(400_000)
        val out = ByteArrayOutputStream()

        open(join(frames(data, 30_000))).use { stream ->
            repeat(1000) { out.write(stream.read()) }
            val buffer = ByteArray(7777)
            while (true) {
                val count = stream.read(buffer, 3, 7000)
                if (count < 0) break
                out.write(buffer, 3, count)
            }
            assertEquals(-1, stream.read())
            assertEquals(14, stream.parallelFrames)
        }
        assertArrayEquals(data, out.toByteArray())
    }

    @Test
    fun `a frame without a declared size sends the rest through the streaming decoder`() {
        val data = mixed(2_500_000)
        val bytes = join(frames(data, 100_000) { it != 3 })

        open(bytes).use { stream ->
            assertArrayEquals(data, stream.readBytes())
            assertEquals(3, stream.parallelFrames)
            assertTrue(stream.streamed)
        }
        assertNoThreads()
    }

    @Test
    fun `a single frame without a declared size starts no frame thread`() {
        val data = mixed(900_000)

        open(frame(data, declareSize = false)).use { stream ->
            assertTrue(stream.streamed)
            assertEquals(emptyList<String>(), liveThreads("guest-image-frame"))
            assertArrayEquals(data, stream.readBytes())
            assertEquals(0, stream.parallelFrames)
        }
        assertNoThreads()
    }

    @Test
    fun `a frame too large for the budget is streamed`() {
        val data = mixed(1_800_000)

        open(join(frames(data, 600_000)), budget = 1L shl 20).use { stream ->
            assertArrayEquals(data, stream.readBytes())
            assertEquals(0, stream.parallelFrames)
            assertTrue(stream.streamed)
        }
    }

    @Test
    fun `fewer than two decoders stream`() {
        val data = mixed(600_000)

        open(join(frames(data, 100_000)), decoders = 1).use { stream ->
            assertArrayEquals(data, stream.readBytes())
            assertEquals(0, stream.parallelFrames)
            assertTrue(stream.streamed)
        }
        assertNoThreads()
    }

    @Test
    fun `a frame that fails its checksum fails the read after the frames before it`() {
        val data = mixed(2_500_000)
        val cut = frames(data, 100_000).toMutableList()
        cut[5] = cut[5].copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 0x55).toByte() }
        val out = ByteArrayOutputStream()

        assertThrows(IOException::class.java) { open(join(cut)).use { readAll(it, out) } }

        assertArrayEquals(data.copyOf(500_000), out.toByteArray())
        assertNoThreads()
    }

    @Test
    fun `a frame that holds more than it declares fails the read`() {
        val data = mixed(1_000_000)
        val cut = frames(data, 100_000).toMutableList()
        val (at, bytes) = sizeField(cut[2])
        assertEquals(4, bytes)
        val less = 100_000 - 1000
        cut[2] = cut[2].copyOf().also { for (i in 0 until 4) it[at + i] = (less ushr (8 * i)).toByte() }
        val out = ByteArrayOutputStream()

        assertThrows(IOException::class.java) { open(join(cut)).use { readAll(it, out) } }

        assertArrayEquals(data.copyOf(200_000), out.toByteArray())
        assertNoThreads()
    }

    @Test
    fun `a stream cut inside a frame fails after the frames before it`() {
        val data = mixed(2_500_000)
        val cut = frames(data, 100_000)
        val whole = join(cut)
        val bytes = whole.copyOf(cut.take(5).sumOf { it.size } + cut[5].size / 2)
        val out = ByteArrayOutputStream()

        assertThrows(IOException::class.java) { open(bytes).use { readAll(it, out) } }

        val got = out.toByteArray()
        assertTrue(got.size in 500_000 until 600_000, "five frames and at most part of the sixth: ${got.size}")
        assertArrayEquals(data.copyOf(got.size), got)
        assertNoThreads()
    }

    @Test
    fun `never holds more than its budget`() {
        val frameBytes = 64 * 1024
        val budget = 4L * frameBytes
        val data = mixed(40 * frameBytes)

        open(join(frames(data, frameBytes)), decoders = 4, budget = budget).use { stream ->
            // Let the frame thread run as far ahead as the budget lets it.
            Thread.sleep(150)
            assertArrayEquals(data, stream.readBytes())
            assertEquals(40, stream.parallelFrames)
            assertFalse(stream.streamed)
            assertTrue(stream.peakHeldBytes <= budget, "held ${stream.peakHeldBytes} of $budget")
            assertTrue(stream.peakHeldBytes > 2L * frameBytes, "more than one frame was in flight: ${stream.peakHeldBytes}")
        }
        assertNoThreads()
    }

    @Test
    fun `stop ends the threads and leaves the source open`() {
        val source = TrackedSource(join(frames(mixed(2_500_000), 100_000)))
        val buffered = BufferedInputStream(source)
        val stream = ZstdFrameInputStream(buffered, 3, 8L shl 20, "guest-image-decoder")
        assertEquals(1000, stream.read(ByteArray(1000)))

        stream.stop()

        assertNoThreads()
        assertFalse(source.closed)
        assertThrows(IOException::class.java) { stream.read(ByteArray(10)) }
        // The caller reads on from wherever the threads left the source.
        buffered.read(ByteArray(10))
        stream.close()
        assertTrue(source.closed)
    }

    @Test
    fun `close ends the threads and closes the source on either path`() {
        val data = mixed(600_000)
        for (bytes in listOf(join(frames(data, 100_000)), frame(data, declareSize = false))) {
            val source = TrackedSource(bytes)
            val stream = ZstdFrameInputStream(BufferedInputStream(source), 3, 8L shl 20, "guest-image-decoder")
            stream.read()

            stream.close()

            assertNoThreads()
            assertTrue(source.closed)
        }
    }
}
