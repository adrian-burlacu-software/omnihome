package com.phoshdroid.app.extraction

import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ArrayBlockingQueue

/** An input stream that runs threads of its own. [stop] ends them and leaves open what they read from. */
internal abstract class StagedInputStream : InputStream() {
    abstract fun stop()
}

/**
 * Reads [source] on a thread of its own and hands the bytes over in order.
 *
 * Whatever the source does to produce a byte (reading an asset and hashing it,
 * decompressing) then runs beside the consumer instead of in its way. A fixed set of
 * chunks moves between the two: the reading thread fills one and queues it, the consumer
 * empties it and gives it back, and with every chunk queued the reading thread waits. So
 * the source is never read more than `chunks * chunkBytes` ahead of the consumer.
 *
 * A failure of the source is thrown to the consumer, after the bytes read before it.
 * [stop] ends the reading thread and leaves the source open; [close] closes the source
 * as well. Once either has returned the reading thread has ended, so whatever it wrote
 * on the way (a digest, a count) is safe to read from the calling thread.
 *
 * One thread may consume at a time. The consumer's waits ignore interruption and keep
 * the flag for the caller, like the rest of an extraction.
 */
internal class ReadAheadInputStream(
    private val source: InputStream,
    threadName: String,
    private val chunkBytes: Int = CHUNK_BYTES,
    private val chunks: Int = CHUNKS,
) : StagedInputStream() {
    private class Chunk(val bytes: ByteArray) {
        var length = 0
    }

    private val free = ArrayBlockingQueue<Chunk>(chunks)

    /** Every chunk can be queued at once and the end marker still fits. */
    private val ready = ArrayBlockingQueue<Chunk>(chunks + 1)
    private val end = Chunk(ByteArray(0))

    @Volatile private var failure: Throwable? = null

    // The consuming thread's.
    private var current: Chunk? = null
    private var position = 0
    private var ended = false
    private var stopped = false
    private var closed = false
    private val single = ByteArray(1)

    // The reading thread's.
    private var allocated = 0

    private val thread = Thread(::pump, threadName).apply { isDaemon = true }

    init {
        thread.start()
    }

    /** True until the reading thread has ended. */
    val reading: Boolean get() = thread.isAlive

    override fun read(): Int = if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 0xff

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val chunk = current ?: next() ?: return -1
        val count = minOf(length, chunk.length - position)
        System.arraycopy(chunk.bytes, position, buffer, offset, count)
        position += count
        if (position == chunk.length) {
            current = null
            free.offer(chunk)
        }
        return count
    }

    /** Ends the reading thread. The source stays open, wherever that thread left it. */
    override fun stop() {
        if (stopped) return
        stopped = true
        thread.interrupt()
        var interrupted = false
        while (true) {
            try {
                thread.join()
                break
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
    }

    override fun close() {
        if (closed) return
        closed = true
        stop()
        source.close()
    }

    private fun next(): Chunk? {
        if (!ended) {
            if (stopped) throw IOException("Stream closed")
            val chunk = take()
            if (chunk !== end) {
                current = chunk
                position = 0
                return chunk
            }
            ended = true
        }
        failure?.let { throw it }
        return null
    }

    private fun take(): Chunk {
        var interrupted = false
        try {
            while (true) {
                try {
                    return ready.take()
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
    }

    private fun pump() {
        try {
            while (true) {
                val chunk = free.poll() ?: if (allocated < chunks) {
                    allocated++
                    Chunk(ByteArray(chunkBytes))
                } else {
                    free.take()
                }
                var filled = 0
                var error: Throwable? = null
                try {
                    while (filled < chunk.bytes.size) {
                        val count = source.read(chunk.bytes, filled, chunk.bytes.size - filled)
                        if (count < 0) break
                        filled += count
                    }
                } catch (thrown: Throwable) {
                    error = thrown
                }
                // The bytes read before a failure are delivered before it.
                if (filled > 0) {
                    chunk.length = filled
                    ready.put(chunk)
                }
                if (error != null) {
                    failure = error
                    break
                }
                if (filled < chunk.bytes.size) break
            }
        } catch (_: InterruptedException) {
            // stop(): the consumer does not want the rest.
        } finally {
            ready.offer(end)
        }
    }

    private companion object {
        const val CHUNK_BYTES = 256 * 1024
        const val CHUNKS = 16
    }
}
