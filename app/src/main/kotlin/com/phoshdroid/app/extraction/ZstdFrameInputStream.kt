package com.phoshdroid.app.extraction

import com.github.luben.zstd.ZstdDecompressCtx
import com.github.luben.zstd.ZstdInputStream
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Decompresses a zstd stream, several frames at a time when the stream allows it.
 *
 * A zstd stream is one frame or several, and nothing in a frame refers to another. A
 * frame that declares the size of its content, and is small enough for the budget, is
 * read whole and handed to one of the decoding threads while the consumer is still busy
 * with an earlier one. The frames come out in stream order.
 *
 * What is held for the frames in flight, compressed and decoded, stays within the
 * budget: with the budget spent, the thread that reads frames waits for the consumer. A
 * frame may be a quarter of the budget at most, so that two can be decoded while a third
 * is being read.
 *
 * Everything else goes through the streaming decoder on one thread, a
 * [ReadAheadInputStream] stage: a frame that does not declare its size or is too large,
 * bytes that do not parse as such a frame, a stream that ends inside one, and every
 * stream when there are fewer than two decoders. From that point the streaming decoder
 * gets the rest of the stream, with whatever was already read of that frame in front of
 * it, so it is also the one to say what is wrong with the bytes. An image written as a
 * single frame takes this path from its first byte, and no frame thread is started.
 *
 * [stop] ends every thread and leaves [source] open, wherever they left it; [close]
 * closes it as well. One thread may consume at a time.
 */
internal class ZstdFrameInputStream(
    private val source: BufferedInputStream,
    decoders: Int,
    budgetBytes: Long,
    private val streamThreadName: String,
) : StagedInputStream() {
    private class Frame(val contentSize: Int, var compressed: ByteBuffer) {
        var decoded: ByteBuffer? = null

        /** What the budget still counts for the compressed side. */
        var compressedHeld = 0L

        @Volatile var failure: Throwable? = null
        val done = CountDownLatch(1)

        fun append(bytes: ByteArray, count: Int) {
            if (compressed.remaining() < count) {
                val larger = ByteBuffer.allocateDirect(maxOf(compressed.capacity() * 2, compressed.position() + count))
                compressed.flip()
                larger.put(compressed)
                compressed = larger
            }
            compressed.put(bytes, 0, count)
        }
    }

    /** The streaming decoder takes over; [prefix] is what was already read of the frame it starts with. */
    private class Tail(val prefix: ByteArray)

    private class Failed(val error: Throwable)

    private object End

    private sealed class Peek {
        object End : Peek()

        object Other : Peek()

        class Frame(val headerBytes: Int, val contentSize: Int, val checksum: Boolean) : Peek()
    }

    private class Budget(private val limit: Long) {
        private val lock = ReentrantLock()
        private val freed = lock.newCondition()
        private var held = 0L

        @Volatile var peak = 0L
            private set

        /** Waits until [bytes] fit beside what is held. Alone, a request always fits. */
        fun acquire(bytes: Long) {
            lock.lockInterruptibly()
            try {
                while (held > 0 && held + bytes > limit) freed.await()
                held += bytes
                if (held > peak) peak = held
            } finally {
                lock.unlock()
            }
        }

        fun release(bytes: Long) {
            if (bytes == 0L) return
            lock.withLock {
                held -= bytes
                freed.signalAll()
            }
        }
    }

    private val maxFrameBytes = minOf(budgetBytes / 4, MAX_FRAME_BYTES.toLong())
    private val budget = Budget(budgetBytes)
    private val queue = LinkedBlockingQueue<Any>()
    private val freeDecoded = ConcurrentLinkedQueue<ByteBuffer>()
    private val freeCompressed = ConcurrentLinkedQueue<ByteBuffer>()
    private val handedOver = AtomicInteger()
    private var pool: ExecutorService? = null
    private var feeder: Thread? = null

    @Volatile private var stopping = false

    // The consuming thread's.
    private var current: Frame? = null

    @Volatile private var tail: ReadAheadInputStream? = null
    private var ended = false
    private var failed: IOException? = null
    private var stopped = false
    private var closed = false
    private val single = ByteArray(1)

    /** Frames that were decompressed whole, beside one another. */
    val parallelFrames: Int get() = handedOver.get()

    /** True once the streaming decoder has the rest of the stream. */
    val streamed: Boolean get() = tail != null

    /** The most that was held for frames in flight at one time, in bytes. */
    val peakHeldBytes: Long get() = budget.peak

    init {
        if (decoders >= 2 && peek() is Peek.Frame) {
            pool = Executors.newFixedThreadPool(decoders) { task -> Thread(task, DECODER_THREAD).apply { isDaemon = true } }
            feeder = Thread(::feed, FEEDER_THREAD).apply {
                isDaemon = true
                start()
            }
        } else {
            startTail(NO_PREFIX)
        }
    }

    override fun read(): Int = if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 0xff

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        while (true) {
            tail?.let { return it.read(buffer, offset, length) }
            val frame = current
            if (frame == null) {
                if (!advance()) return -1
                continue
            }
            val decoded = checkNotNull(frame.decoded)
            if (decoded.hasRemaining()) {
                val count = minOf(length, decoded.remaining())
                decoded.get(buffer, offset, count)
                if (!decoded.hasRemaining()) release(frame)
                return count
            }
            // A frame without content.
            release(frame)
        }
    }

    override fun stop() {
        if (stopped) return
        stopped = true
        stopping = true
        var interrupted = false
        feeder?.let { thread ->
            thread.interrupt()
            while (true) {
                try {
                    thread.join()
                    break
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            }
        }
        pool?.let { executor ->
            executor.shutdownNow()
            while (true) {
                try {
                    if (executor.awaitTermination(1, TimeUnit.MINUTES)) break
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            }
        }
        tail?.stop()
        current = null
        queue.clear()
        freeDecoded.clear()
        freeCompressed.clear()
        if (interrupted) Thread.currentThread().interrupt()
    }

    override fun close() {
        if (closed) return
        closed = true
        stop()
        // The streaming decoder closes the source underneath it.
        val stream = tail
        if (stream != null) stream.close() else source.close()
    }

    /** Moves to the next frame, or to the streaming decoder; false at the end of the stream. */
    private fun advance(): Boolean {
        failed?.let { throw it }
        if (ended) return false
        if (stopped) throw IOException("Stream closed")
        when (val item = take()) {
            is Frame -> {
                await(item)
                item.failure?.let { fail(it) }
                current = item
            }
            is Tail -> {
                // The frame thread has put this as its last act; it reads nothing after it.
                join(checkNotNull(feeder))
                startTail(item.prefix)
            }
            is Failed -> fail(item.error)
            else -> {
                ended = true
                return false
            }
        }
        return true
    }

    private fun fail(error: Throwable): Nothing {
        val thrown = error as? IOException ?: IOException("zstd frame could not be decoded: ${error.message}", error)
        failed = thrown
        throw thrown
    }

    private fun release(frame: Frame) {
        current = null
        frame.decoded?.let(freeDecoded::offer)
        budget.release(frame.contentSize.toLong())
    }

    private fun startTail(prefix: ByteArray) {
        val rest: InputStream = if (prefix.isEmpty()) source else SequenceInputStream(ByteArrayInputStream(prefix), source)
        tail = ReadAheadInputStream(ZstdInputStream(rest), streamThreadName)
    }

    private fun take(): Any {
        var interrupted = false
        try {
            while (true) {
                try {
                    return queue.take()
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
    }

    private fun await(frame: Frame) {
        var interrupted = false
        while (true) {
            try {
                frame.done.await()
                break
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
    }

    private fun join(thread: Thread) {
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

    /** The frame thread: cuts whole frames out of the stream and queues them in order. */
    private fun feed() {
        try {
            val scratch = ByteArray(BLOCK_MAX)
            while (!stopping) {
                when (val next = peek()) {
                    Peek.End -> {
                        queue.put(End)
                        return
                    }
                    Peek.Other -> {
                        queue.put(Tail(NO_PREFIX))
                        return
                    }
                    is Peek.Frame -> {
                        // While it is being read a frame may need its content size twice
                        // over: once decoded, and once more if it does not compress.
                        val reserved = 2L * next.contentSize
                        budget.acquire(reserved)
                        val frame = Frame(next.contentSize, compressedBuffer(next.contentSize))
                        if (!readFrame(next, frame, scratch)) {
                            budget.release(reserved)
                            queue.put(Tail(bytesOf(frame.compressed)))
                            return
                        }
                        frame.compressedHeld = minOf(frame.compressed.position().toLong(), next.contentSize.toLong())
                        budget.release(next.contentSize - frame.compressedHeld)
                        if (stopping) return
                        handedOver.incrementAndGet()
                        queue.put(frame)
                        checkNotNull(pool).execute { decode(frame) }
                    }
                }
            }
        } catch (_: InterruptedException) {
            // stop(): the consumer does not want the rest.
        } catch (error: Throwable) {
            queue.put(Failed(error))
        }
    }

    /** Looks at the next frame's header and leaves the stream in front of it. */
    private fun peek(): Peek {
        val head = ByteArray(HEADER_MAX)
        source.mark(HEADER_MAX)
        var got = 0
        while (got < head.size) {
            val count = source.read(head, got, head.size - got)
            if (count < 0) break
            got += count
        }
        source.reset()
        if (got == 0) return Peek.End
        if (got <= MAGIC.size || !MAGIC.indices.all { head[it] == MAGIC[it] }) return Peek.Other
        val descriptor = head[MAGIC.size].toInt() and 0xff
        val singleSegment = descriptor and 0x20 != 0
        // A reserved bit, or a dictionary this reader does not have.
        if (descriptor and 0x08 != 0 || descriptor and 0x03 != 0) return Peek.Other
        val sizeBytes =
            when (descriptor ushr 6) {
                0 -> if (singleSegment) 1 else 0
                1 -> 2
                2 -> 4
                else -> 8
            }
        if (sizeBytes == 0) return Peek.Other
        val at = MAGIC.size + 1 + if (singleSegment) 0 else 1
        if (got < at + sizeBytes) return Peek.Other
        var size = 0L
        for (i in sizeBytes - 1 downTo 0) size = (size shl 8) or (head[at + i].toLong() and 0xff)
        if (sizeBytes == 2) size += 256
        if (size < 0 || size > maxFrameBytes) return Peek.Other
        return Peek.Frame(at + sizeBytes, size.toInt(), descriptor and 0x04 != 0)
    }

    /**
     * Copies one frame from the stream into [frame]. False when the bytes are not a frame
     * of the size its header declared, or the stream ends first; what was read is in the
     * frame's buffer either way, so nothing is lost for the streaming decoder.
     */
    private fun readFrame(header: Peek.Frame, frame: Frame, scratch: ByteArray): Boolean {
        val limit = header.contentSize.toLong() + (header.contentSize ushr 7) + FRAME_SLACK_BYTES
        if (!copy(frame, scratch, header.headerBytes)) return false
        while (true) {
            if (stopping) throw InterruptedException()
            if (!copy(frame, scratch, BLOCK_HEADER)) return false
            val word =
                (scratch[0].toInt() and 0xff) or
                    ((scratch[1].toInt() and 0xff) shl 8) or
                    ((scratch[2].toInt() and 0xff) shl 16)
            val type = (word ushr 1) and 0x03
            val size = word ushr 3
            if (type == BLOCK_RESERVED || size > BLOCK_MAX) return false
            // A run-length block is one byte, however long the run it stands for.
            if (!copy(frame, scratch, if (type == BLOCK_RUN_LENGTH) 1 else size)) return false
            if (frame.compressed.position() > limit) return false
            if (word and 0x01 != 0) break
        }
        return !header.checksum || copy(frame, scratch, CHECKSUM_BYTES)
    }

    /** Moves [count] bytes from the stream to the end of [frame]'s buffer; false when the stream ends first. */
    private fun copy(frame: Frame, scratch: ByteArray, count: Int): Boolean {
        var done = 0
        while (done < count) {
            val read = source.read(scratch, done, count - done)
            if (read < 0) break
            done += read
        }
        frame.append(scratch, done)
        return done == count
    }

    private fun decode(frame: Frame) {
        val compressed = frame.compressed
        try {
            val decoded = decodedBuffer(frame.contentSize)
            frame.decoded = decoded
            val count =
                ZstdDecompressCtx().use { context ->
                    context.decompressDirectByteBuffer(decoded, 0, frame.contentSize, compressed, 0, compressed.position())
                }
            if (count != frame.contentSize) {
                throw IOException("zstd frame holds $count bytes and declares ${frame.contentSize}")
            }
            decoded.clear()
            decoded.limit(frame.contentSize)
        } catch (error: Throwable) {
            frame.failure = error
        } finally {
            freeCompressed.offer(compressed)
            budget.release(frame.compressedHeld)
            frame.done.countDown()
        }
    }

    private fun compressedBuffer(contentSize: Int): ByteBuffer {
        val pooled = freeCompressed.poll()
        if (pooled != null) {
            pooled.clear()
            return pooled
        }
        // Grown by the frame that needs more.
        return ByteBuffer.allocateDirect(maxOf(contentSize / 2, BLOCK_MAX) + FRAME_SLACK_BYTES)
    }

    private fun decodedBuffer(contentSize: Int): ByteBuffer {
        while (true) {
            val pooled = freeDecoded.poll() ?: break
            if (pooled.capacity() >= contentSize) {
                pooled.clear()
                return pooled
            }
        }
        return ByteBuffer.allocateDirect(maxOf(contentSize, 1))
    }

    private fun bytesOf(buffer: ByteBuffer): ByteArray {
        val view = buffer.duplicate()
        view.flip()
        return ByteArray(view.remaining()).also(view::get)
    }

    private companion object {
        val MAGIC = byteArrayOf(0x28, 0xb5.toByte(), 0x2f, 0xfd.toByte())

        /** Magic, descriptor, window, dictionary id and content size at their largest. */
        const val HEADER_MAX = 18
        const val BLOCK_HEADER = 3
        const val BLOCK_MAX = 128 * 1024
        const val BLOCK_RUN_LENGTH = 1
        const val BLOCK_RESERVED = 3
        const val CHECKSUM_BYTES = 4

        /** Room for the headers and the checksum on top of content that does not compress. */
        const val FRAME_SLACK_BYTES = 64 * 1024
        const val MAX_FRAME_BYTES = 1 shl 30
        const val FEEDER_THREAD = "guest-image-frames"
        const val DECODER_THREAD = "guest-image-frame-decoder"
        val NO_PREFIX = ByteArray(0)
    }
}
