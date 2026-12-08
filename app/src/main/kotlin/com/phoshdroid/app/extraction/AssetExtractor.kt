package com.phoshdroid.app.extraction

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.github.luben.zstd.ZstdInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import java.util.zip.GZIPInputStream
import kotlin.concurrent.withLock

/**
 * Creates one symbolic link. `android.system.Os` exists only on Android, so the
 * syscall sits behind this seam: production runs [OsLinkCreator], the JVM tests
 * inject a fake that records the calls.
 */
internal fun interface LinkCreator {
    fun create(target: String, link: String)
}

/**
 * [Os.symlink] for the guest image's symlink members. Android's `ln` was only
 * ever a fork/exec of this syscall, and the two images carry 6,656 symlinks, so
 * one process per link was most of the first-launch extraction time.
 *
 * The syscall fails with [OsConstants.EEXIST] when the path is already there (a
 * re-run over a partially extracted tree), so the existing entry is removed
 * exactly then: `ln -sf` semantics without a delete for every entry.
 */
internal object OsLinkCreator : LinkCreator {
    override fun create(target: String, link: String) {
        try {
            Os.symlink(target, link)
        } catch (existing: ErrnoException) {
            if (existing.errno != OsConstants.EEXIST) throw existing
            File(link).delete()
            Os.symlink(target, link)
        }
    }
}

/** The shape of a tar member the extractor is about to materialise; see [MemberHooks]. */
internal enum class MemberKind { DIRECTORY, SYMLINK, HARD_LINK, FILE }

/**
 * The overlay applier's seam into the one extraction loop. A full image runs with
 * [NONE] and behaves exactly as before; `OverlayApplier` uses it to leave its own
 * metadata out of the tree, back up what a member replaces, clear a path whose
 * type changed and leave an identical file alone.
 */
internal interface MemberHooks {
    /** True consumes the member without writing anything. */
    fun skip(name: String): Boolean

    /**
     * Called just before [entry] is written at [file] (for a regular file, only
     * once the keep-existing rule has let it through). False consumes the member
     * without writing it.
     */
    fun beforeWrite(entry: TarArchiveEntry, file: File, kind: MemberKind): Boolean

    companion object {
        val NONE: MemberHooks =
            object : MemberHooks {
                override fun skip(name: String): Boolean = false

                override fun beforeWrite(entry: TarArchiveEntry, file: File, kind: MemberKind): Boolean = true
            }
    }
}

class AssetExtractor internal constructor(
    private val linkCreator: LinkCreator,
    /** Threads that write small files beside the reading thread; 0 writes everything on the reader. */
    private val writerThreads: Int,
    /** Threads that decompress the frames of a framed zstd image side by side; fewer than 2 decode on one thread. */
    private val frameDecoders: Int,
    /** What may be held of such frames at one time, compressed and decoded, in bytes. */
    private val frameBudgetBytes: Long,
) {

    internal constructor(linkCreator: LinkCreator, writerThreads: Int) :
        this(linkCreator, writerThreads, defaultFrameDecoders(), defaultFrameBudgetBytes())

    internal constructor(linkCreator: LinkCreator) : this(linkCreator, defaultWriterThreads())

    constructor() : this(OsLinkCreator)

    /** Members that could not be materialised: hard links without their target, links the kernel refused. */
    var skippedLinks: Int = 0
        private set

    /** Frames of the last image that were decompressed side by side; 0 for an image that is one frame. */
    var parallelFrames: Int = 0
        private set

    /**
     * Extracts the archive into [targetDir], **over whatever is already there**:
     * image files are replaced, and a member the image does not carry is left
     * alone, so a tree the user has been working in survives an image update. A
     * half-written tree from an earlier failed run converges on the next run
     * (symlinks are re-created with `ln -sf` semantics, regular files rewritten).
     *
     * Returns the SHA-256 of the bytes read, i.e. of the asset file itself, so
     * the caller can record it without a second pass over the image.
     *
     * [keepExisting] decides per member whether an already-present file wins over
     * the image's copy (the guest launcher keeps the user's home); its bytes are
     * still read, so the digest is unaffected.
     *
     * A full image is unpacked by a pipeline. One thread reads the asset and
     * hashes it ([ReadAheadInputStream]). The calling thread decompresses what
     * that thread read - on one thread, or several when the image is written as
     * zstd frames ([ZstdFrameInputStream]) - walks the archive in order with
     * [TarReader], and creates every directory, symlink and hard-link copy
     * itself. It writes no file data:
     * small regular files (nearly all of the members, a fifth of the bytes) go
     * whole to [writerThreads] writers, and a larger file goes chunk by chunk to
     * one more thread that keeps its chunks in order. So neither the tens of
     * thousands of file creations nor the bulk writes wait behind the decoder, or
     * make it wait. Archive order still decides the result: a member whose name is
     * on its way to disk is waited for before anything else touches that path, and
     * a hard link waits for every write.
     */
    fun extract(
        input: InputStream,
        totalBytes: Long,
        targetDir: File,
        keepExisting: (member: String) -> Boolean = { false },
        onProgress: (percent: Int) -> Unit = {}
    ): String = extract(input, totalBytes, targetDir, keepExisting, onProgress, MemberHooks.NONE)

    /** [extract] with the overlay applier's [hooks] around every member. */
    internal fun extract(
        input: InputStream,
        totalBytes: Long,
        targetDir: File,
        keepExisting: (member: String) -> Boolean,
        onProgress: (percent: Int) -> Unit,
        hooks: MemberHooks,
    ): String {
        skippedLinks = 0
        parallelFrames = 0
        targetDir.mkdirs()
        var lastPercent = -1
        val digest = MessageDigest.getInstance("SHA-256")
        val report = { count: Long ->
            val percent = if (totalBytes > 0) ((count * 100) / totalBytes).toInt().coerceAtMost(100) else 0
            if (percent != lastPercent) {
                lastPercent = percent
                onProgress(percent)
            }
        }
        // The overlay applier's hooks read the tree as it is being written and take the
        // reference reader's entries, so an overlay keeps the strictly serial path.
        val pipelined = writerThreads > 0 && hooks === MemberHooks.NONE
        val hashed = DigestInputStream(input, digest)
        // The serial path reports progress as the bytes are read. On the pipelined path
        // another thread reads them, so the walk asks for the count instead: [onProgress]
        // is only ever called on the calling thread.
        val counting = if (pipelined) CountingInputStream(hashed, null) else CountingInputStream(hashed, report)
        // The asset is read and hashed on a thread of its own, ahead of the decoder. The
        // digest of the 1 GB desktop image is most of a second (0.9 s on the test phone)
        // that used to sit between two decoder calls.
        val reader = if (pipelined) ReadAheadInputStream(counting, READER_THREAD) else null
        try {
            val buffered = BufferedInputStream(reader ?: counting)
            if (pipelined && peekMagic(buffered).contentEquals(ZSTD_MAGIC)) {
                // A zstd image goes through the frame reader: a frame that can be handed
                // over whole is decompressed on a thread of its own, beside the walk.
                // Closing it ends those threads first, then closes what is underneath.
                ZstdFrameInputStream(buffered, frameDecoders, frameBudgetBytes).use { decoded ->
                    extractPipelined(decoded, targetDir, keepExisting, DECODED_BUFFER_BYTES) { report(counting.count) }
                    // The decoders may be a little past the end of the archive. Their
                    // threads have to end before this one reads the compressed side below.
                    decoded.stop()
                    parallelFrames = decoded.parallelFrames
                    drain(buffered)
                }
            } else {
                // As in step 4: the decoder runs on this thread, and the read-ahead stage
                // serves it. Giving the decoder a thread of its own behind a second stage
                // was measured on the test phone and did not pay: only a fifth of a warm
                // extraction is left beside it, and the copy between the two costs that.
                decompress(buffered).use { decoder ->
                    if (pipelined) {
                        extractPipelined(decoder, targetDir, keepExisting, DECODED_BUFFER_BYTES) {
                            report(counting.count)
                        }
                    } else {
                        extractSerial(decoder, targetDir, keepExisting, hooks)
                    }
                    drain(buffered)
                }
            }
        } finally {
            // Also when no decoder was opened. Once this has returned the reading thread
            // has ended, so the digest it fed is complete and safe to read here.
            reader?.close()
        }

        onProgress(100)
        return digest.digest().toHex()
    }

    /**
     * The full-image path. This thread walks the decoded archive with [TarReader] and
     * creates every directory, symlink and hard-link copy itself, in archive order. It
     * writes no file data: [FileWriters] writes on its own threads. Where the decoding
     * happens depends on the image: on this thread for a single stream, on the frame
     * reader's threads for a framed image.
     */
    private fun extractPipelined(
        decoded: InputStream,
        targetDir: File,
        keepExisting: (member: String) -> Boolean,
        bufferBytes: Int,
        onMember: () -> Unit,
    ) {
        val createdDirs = HashSet<String>()
        val writers = FileWriters(writerThreads, ::applyMode)
        try {
            // A buffer in front of the decoder, so the 512-byte headers and the small
            // files cost an array copy instead of a call into it. A framed image has its
            // frames in memory already and reads them without one.
            val tar = TarReader(if (bufferBytes > 0) BufferedInputStream(decoded, bufferBytes) else decoded)
            var member = tar.next()
            while (member != null) {
                onMember()
                val name = member.name
                val outFile = File(targetDir, name)
                when (member.kind) {
                    TarKind.DIRECTORY -> {
                        createdDirs.add(outFile.path)
                        outFile.mkdirs()
                    }
                    TarKind.SYMLINK -> {
                        ensureParent(outFile, createdDirs)
                        writers.awaitMember(name)
                        try {
                            linkCreator.create(member.linkName, outFile.absolutePath)
                        } catch (_: ErrnoException) {
                            // As on the serial path: a refused link is counted, not fatal.
                            skippedLinks++
                        }
                    }
                    TarKind.HARD_LINK -> {
                        ensureParent(outFile, createdDirs)
                        // The target is an earlier member and may still be queued.
                        writers.drain()
                        outFile.delete()
                        val target = File(targetDir, member.linkName)
                        try {
                            if (target.isFile) {
                                target.copyTo(outFile, overwrite = true)
                                restoreExecutePermissions(outFile, Files.getPosixFilePermissions(target.toPath()))
                            } else {
                                skippedLinks++
                            }
                        } catch (_: Exception) {
                            skippedLinks++
                        }
                    }
                    TarKind.FILE -> {
                        ensureParent(outFile, createdDirs)
                        writers.awaitMember(name)
                        if (keepExisting(name) && outFile.exists()) {
                            // The user's file wins; next() passes over the member's bytes.
                        } else if (member.size <= SMALL_FILE_BYTES) {
                            val buffer = writers.acquireBuffer()
                            val size = member.size.toInt()
                            var length = 0
                            while (length < size) {
                                val read = tar.read(buffer, length, size - length)
                                if (read < 0) break
                                length += read
                            }
                            writers.writeSmall(name, outFile, buffer, length, member.mode)
                        } else {
                            writers.beginLarge(name, outFile)
                            var remaining = member.size
                            while (remaining > 0) {
                                val buffer = writers.acquireBuffer()
                                val want = minOf(remaining, buffer.size.toLong()).toInt()
                                var length = 0
                                while (length < want) {
                                    val read = tar.read(buffer, length, want - length)
                                    if (read < 0) break
                                    length += read
                                }
                                writers.writeLarge(buffer, length)
                                if (length < want) break
                                remaining -= length
                            }
                            writers.endLarge(name, outFile, member.mode)
                        }
                    }
                }
                member = tar.next()
            }
            // Every queued file is on disk, or its failure is thrown here.
            writers.drain()
        } finally {
            writers.close()
        }
    }

    /**
     * The overlay path, and the reference the pipelined path is tested against: one
     * thread, the commons-compress reader, every member written before the next is read.
     */
    private fun extractSerial(
        decoded: InputStream,
        targetDir: File,
        keepExisting: (member: String) -> Boolean,
        hooks: MemberHooks,
    ) {
        // One copy buffer and one directory cache for the whole run: a fresh
        // BufferedOutputStream plus a fresh copy buffer per file (what
        // InputStream.copyTo allocates) and a mkdirs for every entry are paid
        // tens of thousands of times.
        val copyBuffer = ByteArray(COPY_BUFFER_BYTES)
        val createdDirs = HashSet<String>()
        // Not closed here: extract() still drains the asset stream underneath it.
        val tar = TarArchiveInputStream(decoded)
        var entry = tar.nextEntry
        while (entry != null) {
            if (hooks.skip(entry.name)) {
                // The reader skips the member's data on the next call.
                entry = tar.nextEntry
                continue
            }
            val outFile = File(targetDir, entry.name)
            if (entry.isDirectory) {
                if (hooks.beforeWrite(entry, outFile, MemberKind.DIRECTORY)) {
                    createdDirs.add(outFile.path)
                    outFile.mkdirs()
                }
            } else if (entry.isSymbolicLink) {
                ensureParent(outFile, createdDirs)
                if (hooks.beforeWrite(entry, outFile, MemberKind.SYMLINK)) {
                    try {
                        linkCreator.create(entry.linkName, outFile.absolutePath)
                    } catch (_: ErrnoException) {
                        // `ln -sf` ignored its exit status, so a link the
                        // kernel refuses leaves the member missing instead
                        // of failing the whole extraction; count it so the
                        // real-image test can see it.
                        skippedLinks++
                    }
                }
            } else if (entry.isLink) {
                // Hard-link member into the archive (terminfo and zoneinfo
                // aliases); the entry carries no data, so the member has to
                // be materialised from its target. Android denies apps hard
                // links inside app data, and the old `ln -f` failed without
                // throwing, which silently left these members missing on
                // device; copy the target instead (all copies together are
                // only a few megabytes).
                ensureParent(outFile, createdDirs)
                if (hooks.beforeWrite(entry, outFile, MemberKind.HARD_LINK)) {
                    outFile.delete()
                    val target = File(targetDir, entry.linkName)
                    try {
                        if (target.isFile) {
                            target.copyTo(outFile, overwrite = true)
                            restoreExecutePermissions(outFile, Files.getPosixFilePermissions(target.toPath()))
                        } else {
                            skippedLinks++
                        }
                    } catch (_: Exception) {
                        skippedLinks++
                    }
                }
            } else {
                ensureParent(outFile, createdDirs)
                // The name is tested first: it is a string compare, and for
                // every member outside the kept tree it saves the stat.
                if ((keepExisting(entry.name) && outFile.exists()) ||
                    !hooks.beforeWrite(entry, outFile, MemberKind.FILE)
                ) {
                    // The user's file wins (or the overlay found the same
                    // bytes already there). Its archive member still has
                    // to be consumed so the next header lands right, and
                    // the bytes still pass through the digest.
                    var remaining = entry.size
                    while (remaining > 0) {
                        val read = tar.read(copyBuffer, 0, minOf(remaining, copyBuffer.size.toLong()).toInt())
                        if (read < 0) break
                        remaining -= read
                    }
                } else {
                    FileOutputStream(outFile).use { out ->
                        var read = tar.read(copyBuffer)
                        while (read > 0) {
                            out.write(copyBuffer, 0, read)
                            read = tar.read(copyBuffer)
                        }
                    }
                    applyMode(outFile, entry.mode)
                }
            }
            entry = tar.nextEntry
        }
    }

    private fun applyMode(file: File, mode: Int) {
        if (mode and 0b001_001_001 != 0) {
            restoreExecutePermissions(file, EXECUTE_BITS.filterKeys { mode and it != 0 }.values.toSet())
        }
    }

    /**
     * Creates [file]'s parent directory once per run instead of once per entry:
     * every member of the same directory shares the cache key.
     */
    private fun ensureParent(file: File, createdDirs: MutableSet<String>) {
        val parent = file.parentFile ?: return
        // The path as written is the key, the same form a directory member records.
        // Building a normalised Path for each of ~70k members cost more than the
        // few repeated mkdirs it avoided.
        if (createdDirs.add(parent.path)) {
            parent.mkdirs()
        }
    }

    /**
     * Keep the archive's execute bits for each permission class. Hyprland's
     * executable lookup checks OTHER_EXECUTE, so File.setExecutable(true)
     * leaves Xwayland undiscoverable in a freshly extracted image. Read/write
     * permissions and the private Android parent directories stay unchanged.
     */
    private fun restoreExecutePermissions(file: File, source: Set<PosixFilePermission>) {
        val permissions = Files.getPosixFilePermissions(file.toPath()).toMutableSet()
        permissions.removeAll(EXECUTE_PERMISSIONS)
        permissions.addAll(source.intersect(EXECUTE_PERMISSIONS))
        Files.setPosixFilePermissions(file.toPath(), permissions)
    }

    /**
     * Picks the decompressor from the stream's own magic bytes: gzip for
     * `bootstrap.bin` (and every `rootfs.bin` up to 0.0.17) and zstd for the
     * 0.0.18 guest image, so an updated APK still extracts an old asset and the
     * bootstrap keeps its format. Unknown bytes fail loudly instead of letting
     * the tar reader report a truncated archive.
     */
    internal fun decompress(input: BufferedInputStream): InputStream {
        val magic = peekMagic(input)
        return when {
            magic.size >= 2 && magic[0] == GZIP_MAGIC_0 && magic[1] == GZIP_MAGIC_1 ->
                // The default inflater input buffer is 512 bytes: 180k refills for the bootstrap.
                GZIPInputStream(input, GZIP_BUFFER_BYTES)
            magic.contentEquals(ZSTD_MAGIC) ->
                ZstdInputStream(input)
            else ->
                throw IOException(
                    "unknown image compression: " +
                        magic.joinToString(" ") { "%02x".format(it) }
                )
        }
    }

    /** The first bytes of [input], [MAGIC_BYTES] of them unless it is shorter. It is left where it was. */
    private fun peekMagic(input: BufferedInputStream): ByteArray {
        input.mark(MAGIC_BYTES)
        val magic = ByteArray(MAGIC_BYTES)
        var read = 0
        while (read < magic.size) {
            val n = input.read(magic, read, magic.size - read)
            if (n < 0) break
            read += n
        }
        input.reset()
        return magic.copyOf(read)
    }

    /**
     * A decompressor stops where its last block ends, not necessarily at the stream's
     * end; this reads the rest so the digest covers every byte of the asset the caller
     * will compare.
     */
    private fun drain(compressed: InputStream) {
        val sink = ByteArray(COPY_BUFFER_BYTES)
        while (compressed.read(sink) >= 0) {
            // discard
        }
    }

    private companion object {
        val EXECUTE_BITS = mapOf(
            0b001_000_000 to PosixFilePermission.OWNER_EXECUTE,
            0b000_001_000 to PosixFilePermission.GROUP_EXECUTE,
            0b000_000_001 to PosixFilePermission.OTHERS_EXECUTE,
        )
        val EXECUTE_PERMISSIONS = EXECUTE_BITS.values.toSet()
        const val MAGIC_BYTES = 4

        /** Large enough that a whole regular file usually lands in one write. */
        const val COPY_BUFFER_BYTES = 256 * 1024
        const val GZIP_BUFFER_BYTES = 64 * 1024

        const val READER_THREAD = "guest-image-reader"
        /**
         * Decoded bytes are read through a buffer this size, so the 512-byte headers and
         * the small files cost an array copy each instead of a call into the decoder.
         */
        const val DECODED_BUFFER_BYTES = 256 * 1024

        /**
         * One core stays with the reader. More than four writers bought nothing:
         * the reader cannot feed them faster.
         */
        fun defaultWriterThreads(): Int = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 4)

        /**
         * Half the cores less one, three at most: the reader, the walk and the writers run
         * beside the decoders. With fewer than two the image is decoded on one thread.
         */
        fun defaultFrameDecoders(): Int = (Runtime.getRuntime().availableProcessors() / 2 - 1).coerceIn(1, 3)

        /**
         * A quarter of what this process may allocate, 128 MiB at most. The frames sit in
         * direct buffers, and Android takes those from the same heap as everything else.
         */
        fun defaultFrameBudgetBytes(): Long = minOf(FRAME_BUDGET_MAX_BYTES, Runtime.getRuntime().maxMemory() / 4)

        const val FRAME_BUDGET_MAX_BYTES = 128L * 1024 * 1024

        val GZIP_MAGIC_0: Byte = 0x1f
        val GZIP_MAGIC_1: Byte = 0x8b.toByte()
        val ZSTD_MAGIC = byteArrayOf(0x28, 0xb5.toByte(), 0x2f, 0xfd.toByte())
    }
}

private class CountingInputStream(
    private val wrapped: InputStream,
    private val onBytesRead: ((Long) -> Unit)?,
) : InputStream() {

    /** Bytes read so far. One thread reads at a time; any thread may ask. */
    @Volatile
    var count = 0L
        private set

    override fun read(): Int {
        val b = wrapped.read()
        if (b >= 0) {
            count++
            onBytesRead?.invoke(count)
        }
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val n = wrapped.read(b, off, len)
        if (n > 0) {
            count += n
            onBytesRead?.invoke(count)
        }
        return n
    }

    override fun close() = wrapped.close()
}

/** A file this size or smaller is read whole and written by one of the small-file threads. */
private const val SMALL_FILE_BYTES = 256 * 1024

/**
 * Writes regular files off the extractor's reading thread.
 *
 * The reader fills one of a fixed set of buffers and queues it. A small file is one
 * buffer, and any of the small-file threads creates it, writes it and applies its mode.
 * A larger file is a run of buffers on the single bulk thread, which opens it, writes
 * the chunks in the order they were queued and closes it. Every thread returns its
 * buffer when it is done, and the buffer set is the back-pressure: with all of them
 * queued the reader waits, so a few megabytes at most are ever in flight.
 *
 * A failed write is kept and thrown on the reading thread, at the next hand-off or at
 * [drain]; whatever is queued behind it is skipped.
 */
private class FileWriters(threads: Int, private val applyMode: (File, Int) -> Unit) {
    private val capacity = (threads + 1) * BUFFERS_PER_THREAD
    private val free = ArrayBlockingQueue<ByteArray>(capacity)
    private var allocated = 0
    private val small = Executors.newFixedThreadPool(threads) { task -> worker(task, "guest-image-writer") }
    private val bulk = Executors.newSingleThreadExecutor { task -> worker(task, "guest-image-bulk") }
    private val inFlight: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val lock = ReentrantLock()
    private val idle = lock.newCondition()
    private var active = 0
    private val failure = AtomicReference<Throwable?>(null)

    /** The large file being written: the bulk thread's, and [close]'s once that thread has ended. */
    @Volatile private var bulkOut: FileOutputStream? = null

    /** Reader only. Blocks while every buffer is queued. */
    fun acquireBuffer(): ByteArray {
        rethrow()
        free.poll()?.let { return it }
        if (allocated < capacity) {
            allocated++
            return ByteArray(SMALL_FILE_BYTES)
        }
        var interrupted = false
        try {
            while (true) {
                try {
                    return free.take()
                } catch (_: InterruptedException) {
                    // Extraction is not cancellable part-way; keep the flag for the caller.
                    interrupted = true
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
    }

    fun writeSmall(name: String, file: File, buffer: ByteArray, length: Int, mode: Int) {
        val key = key(name)
        inFlight.add(key)
        submit(small, key, buffer) {
            FileOutputStream(file).use { it.write(buffer, 0, length) }
            applyMode(file, mode)
        }
    }

    fun beginLarge(name: String, file: File) {
        inFlight.add(key(name))
        submit(bulk, null, null) { bulkOut = FileOutputStream(file) }
    }

    fun writeLarge(buffer: ByteArray, length: Int) {
        submit(bulk, null, buffer) { checkNotNull(bulkOut).write(buffer, 0, length) }
    }

    fun endLarge(name: String, file: File, mode: Int) {
        submit(bulk, key(name), null) {
            bulkOut?.close()
            bulkOut = null
            applyMode(file, mode)
        }
    }

    /** Waits when a member of this name is still queued, so a repeated name keeps archive order. */
    fun awaitMember(name: String) {
        if (inFlight.contains(key(name))) drain()
    }

    /** Returns once nothing is queued or being written; throws the first write failure. */
    fun drain() {
        lock.withLock { while (active > 0) idle.awaitUninterruptibly() }
        rethrow()
    }

    fun close() {
        small.shutdownNow()
        bulk.shutdownNow()
        try {
            small.awaitTermination(CLOSE_WAIT_SECONDS, TimeUnit.SECONDS)
            bulk.awaitTermination(CLOSE_WAIT_SECONDS, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        // Left open only when the run was abandoned part-way through a large file.
        try {
            bulkOut?.close()
        } catch (_: IOException) {
            // The run has already failed with its own error.
        }
        bulkOut = null
    }

    /**
     * Queues [work]; when it has run, been skipped or failed, [doneKey] stops being in
     * flight and [buffer] goes back to the reader.
     */
    private fun submit(
        executor: java.util.concurrent.Executor,
        doneKey: String?,
        buffer: ByteArray?,
        work: () -> Unit,
    ) {
        lock.withLock { active++ }
        executor.execute {
            try {
                if (failure.get() == null) work()
            } catch (error: Throwable) {
                failure.compareAndSet(null, error)
            } finally {
                if (doneKey != null) inFlight.remove(doneKey)
                if (buffer != null) free.offer(buffer)
                lock.withLock { if (--active == 0) idle.signalAll() }
            }
        }
    }

    private fun worker(task: Runnable, name: String) = Thread(task, name).apply { isDaemon = true }

    private fun rethrow() {
        failure.get()?.let { throw it }
    }

    private fun key(name: String): String = name.removePrefix("./")

    private companion object {
        const val BUFFERS_PER_THREAD = 8
        const val CLOSE_WAIT_SECONDS = 60L
    }
}
