package com.phoshdroid.app.extraction

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class ReadAheadInputStreamTest {
    /** Hands out at most three bytes a call, like a source that returns short reads. */
    private class Dribble(bytes: ByteArray) : InputStream() {
        private val wrapped = ByteArrayInputStream(bytes)
        val closed = AtomicBoolean(false)

        override fun read(): Int = wrapped.read()

        override fun read(b: ByteArray, off: Int, len: Int): Int = wrapped.read(b, off, minOf(len, 3))

        override fun close() = closed.set(true)
    }

    /** Never ends, and counts what it was asked for. */
    private class Endless : InputStream() {
        val served = AtomicLong()
        val closed = AtomicBoolean(false)

        override fun read(): Int {
            served.incrementAndGet()
            return 7
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            b.fill(7, off, off + len)
            served.addAndGet(len.toLong())
            return len
        }

        override fun close() = closed.set(true)
    }

    private fun bytes(size: Int) = ByteArray(size) { (it * 31).toByte() }

    /** Waits until [value] has stopped moving, then returns it. */
    private fun settled(value: () -> Long): Long {
        var last = value()
        var quiet = 0
        repeat(400) {
            Thread.sleep(5)
            val now = value()
            if (now == last) {
                if (++quiet == 20) return now
            } else {
                quiet = 0
                last = now
            }
        }
        return last
    }

    private fun awaitEnded(stream: ReadAheadInputStream) {
        repeat(400) {
            if (!stream.reading) return
            Thread.sleep(5)
        }
    }

    @Test
    fun `delivers every byte in order across chunk boundaries`() {
        for (size in listOf(0, 1, 7, 8, 9, 16, 23, 24, 25, 1000)) {
            val expected = bytes(size)
            ReadAheadInputStream(Dribble(expected), "test-reader", chunkBytes = 8, chunks = 3).use { stream ->
                assertArrayEquals(expected, stream.readBytes(), "size $size")
                assertEquals(-1, stream.read())
            }
        }
    }

    @Test
    fun `serves single byte and short reads`() {
        val expected = bytes(50)
        ReadAheadInputStream(ByteArrayInputStream(expected), "test-reader", chunkBytes = 8, chunks = 2).use { stream ->
            val seen = ByteArray(50)
            seen[0] = stream.read().toByte()
            var filled = 1
            while (filled < seen.size) {
                assertEquals(0, stream.read(seen, filled, 0))
                val count = stream.read(seen, filled, minOf(5, seen.size - filled))
                assertTrue(count in 1..5)
                filled += count
            }
            assertArrayEquals(expected, seen)
            assertEquals(-1, stream.read(seen, 0, 5))
        }
    }

    @Test
    fun `throws the source failure after the bytes read before it`() {
        val failure = IOException("source gone")
        val source =
            object : InputStream() {
                private var served = 0

                override fun read(): Int = throw UnsupportedOperationException()

                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (served == 20) throw failure
                    val count = minOf(len, 20 - served)
                    b.fill(1, off, off + count)
                    served += count
                    return count
                }
            }
        ReadAheadInputStream(source, "test-reader", chunkBytes = 8, chunks = 3).use { stream ->
            val seen = ByteArray(20)
            var filled = 0
            while (filled < 20) filled += stream.read(seen, filled, 20 - filled)
            assertArrayEquals(ByteArray(20) { 1 }, seen)
            assertSame(failure, assertThrows(IOException::class.java) { stream.read() })
            assertSame(failure, assertThrows(IOException::class.java) { stream.read(seen, 0, 1) })
        }
    }

    @Test
    fun `never reads further ahead than its chunks`() {
        val source = Endless()
        ReadAheadInputStream(source, "test-reader", chunkBytes = 8, chunks = 3).use { stream ->
            assertEquals(24, settled { source.served.get() })
            // One chunk consumed, one chunk more read.
            assertEquals(8, stream.read(ByteArray(8), 0, 8))
            assertEquals(32, settled { source.served.get() })
        }
    }

    @Test
    fun `close ends the reading thread and closes the source`() {
        val source = Endless()
        val stream = ReadAheadInputStream(source, "test-reader", chunkBytes = 8, chunks = 3)
        settled { source.served.get() }
        assertTrue(stream.reading)
        stream.close()
        assertFalse(stream.reading)
        assertTrue(source.closed.get())
        stream.close()
    }

    @Test
    fun `stop ends the reading thread and leaves the source open`() {
        val source = Endless()
        val stream = ReadAheadInputStream(source, "test-reader", chunkBytes = 8, chunks = 3)
        assertEquals(7, stream.read())
        stream.stop()
        assertFalse(stream.reading)
        assertFalse(source.closed.get())
        // What was read ahead is still served; past it the stream is closed.
        assertThrows(IOException::class.java) { repeat(64) { stream.read() } }
        stream.close()
        assertTrue(source.closed.get())
    }

    @Test
    fun `the reading thread ends by itself at the end of the source`() {
        val stream = ReadAheadInputStream(ByteArrayInputStream(bytes(100)), "test-reader", chunkBytes = 8, chunks = 32)
        awaitEnded(stream)
        assertFalse(stream.reading)
        assertArrayEquals(bytes(100), stream.readBytes())
        stream.close()
    }
}
