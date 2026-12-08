package com.phoshdroid.app.extraction

import java.io.IOException
import java.io.InputStream

/** What the extractor does with a member; decided the way the reference reader decides it. */
internal enum class TarKind { FILE, DIRECTORY, SYMLINK, HARD_LINK }

/** One archive member, with only what the extractor needs of it. */
internal class TarMember(
    val name: String,
    val linkName: String,
    val size: Long,
    val mode: Int,
    val kind: TarKind,
)

/**
 * A sequential tar reader for the guest images: ustar and GNU headers, GNU long names
 * and long link names, pax extended headers (`path`, `linkpath`, `size`), octal and
 * base-256 numbers.
 *
 * The general-purpose reader builds an entry object with a dozen decoded fields per
 * member. On a phone, for the 68,000 members of the desktop image, that header work
 * took as long as decompressing the whole image (4.9 s of a 9.8 s read-only pass;
 * docs/omarchy/first-load-report.md), though it does not show on a desktop JVM. This
 * reader decodes the two names a member has and nothing else.
 *
 * It keeps the reference reader's rules where they decide the result: a member is a
 * directory when its type says so or its name ends in a slash, a prefix is joined for
 * every header that is not old-GNU, and unknown member types are plain files. Sparse
 * members, which neither packager writes, are refused instead of being unpacked wrong.
 */
internal class TarReader(private val input: InputStream) {
    private val header = ByteArray(BLOCK)
    private val scratch = ByteArray(SCRATCH_BYTES)

    /** Unread data bytes of the current member, and the fill after them up to the block boundary. */
    private var remaining = 0L
    private var padding = 0

    /** Passes over whatever is left of the current member and returns the next, or null at the end. */
    fun next(): TarMember? {
        skipFully(remaining + padding)
        remaining = 0
        padding = 0
        var longName: String? = null
        var longLink: String? = null
        var paxSize: Long? = null
        while (true) {
            if (!readHeader()) return null
            val type = header[TYPE_OFFSET].toInt()
            val size = number(SIZE_OFFSET, SIZE_LENGTH)
            when (type) {
                TYPE_GNU_LONG_NAME -> {
                    longName = text(readData(size))
                    continue
                }
                TYPE_GNU_LONG_LINK -> {
                    longLink = text(readData(size))
                    continue
                }
                TYPE_PAX, TYPE_PAX_SOLARIS -> {
                    val records = pax(readData(size))
                    if (records.keys.any { it.startsWith("GNU.sparse.") }) throw IOException("Sparse tar members are not supported")
                    records["path"]?.let { longName = it }
                    records["linkpath"]?.let { longLink = it }
                    records["size"]?.let { paxSize = it.toLongOrNull() ?: throw IOException("Malformed pax size") }
                    continue
                }
                TYPE_PAX_GLOBAL -> {
                    skipFully(size + fill(size))
                    continue
                }
                TYPE_GNU_SPARSE -> throw IOException("Sparse tar members are not supported")
            }
            val name = longName ?: headerName()
            val dataSize = paxSize ?: size
            val kind =
                when {
                    type == TYPE_DIRECTORY || name.endsWith("/") -> TarKind.DIRECTORY
                    type == TYPE_SYMLINK -> TarKind.SYMLINK
                    type == TYPE_HARD_LINK -> TarKind.HARD_LINK
                    else -> TarKind.FILE
                }
            remaining = dataSize
            padding = fill(dataSize)
            return TarMember(
                name = name,
                linkName = longLink ?: field(LINK_OFFSET, NAME_LENGTH),
                size = dataSize,
                mode = number(MODE_OFFSET, MODE_LENGTH).toInt(),
                kind = kind,
            )
        }
    }

    /** Data of the current member; -1 once it has all been read. */
    fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (remaining == 0L) return -1
        val count = input.read(buffer, offset, minOf(length.toLong(), remaining).toInt())
        if (count < 0) throw IOException("Truncated tar archive")
        remaining -= count
        return count
    }

    /** False at the end of the archive: the zero block, or the stream ending on a block boundary. */
    private fun readHeader(): Boolean {
        var read = 0
        while (read < BLOCK) {
            val count = input.read(header, read, BLOCK - read)
            if (count < 0) break
            read += count
        }
        if (read == 0) return false
        if (read < BLOCK) throw IOException("Truncated tar archive")
        var unsigned = 0
        var signed = 0
        var zero = true
        for (index in 0 until BLOCK) {
            val byte = header[index].toInt()
            if (byte != 0) zero = false
            if (index in CHECKSUM_OFFSET until CHECKSUM_OFFSET + CHECKSUM_LENGTH) {
                unsigned += ' '.code
                signed += ' '.code
            } else {
                unsigned += byte and 0xff
                signed += byte
            }
        }
        if (zero) return false
        val stored = number(CHECKSUM_OFFSET, CHECKSUM_LENGTH)
        if (stored != unsigned.toLong() && stored != signed.toLong()) throw IOException("Corrupt tar header")
        return true
    }

    private fun headerName(): String {
        val name = field(NAME_OFFSET, NAME_LENGTH)
        // Old-GNU headers keep times and sparse data where the others keep a prefix.
        if (matches(MAGIC_OFFSET, GNU_MAGIC)) return name
        val xstar = matches(MAGIC_OFFSET, POSIX_MAGIC) && matches(XSTAR_MAGIC_OFFSET, XSTAR_MAGIC)
        val prefix = field(PREFIX_OFFSET, if (xstar) XSTAR_PREFIX_LENGTH else PREFIX_LENGTH)
        return if (prefix.isEmpty()) name else "$prefix/$name"
    }

    private fun matches(offset: Int, expected: ByteArray): Boolean {
        for (index in expected.indices) if (header[offset + index] != expected[index]) return false
        return true
    }

    /** A NUL-terminated header field. The packagers write UTF-8 names. */
    private fun field(offset: Int, length: Int): String {
        var end = offset
        val limit = offset + length
        while (end < limit && header[end] != 0.toByte()) end++
        return String(header, offset, end - offset, Charsets.UTF_8)
    }

    private fun number(offset: Int, length: Int): Long {
        val first = header[offset].toInt()
        if (first and 0x80 != 0) {
            // GNU base-256, for values an octal field cannot hold.
            var value = (first and 0x7f).toLong()
            for (index in 1 until length) value = (value shl 8) or (header[offset + index].toLong() and 0xff)
            return value
        }
        var index = offset
        val limit = offset + length
        while (index < limit && header[index] == ' '.code.toByte()) index++
        var value = 0L
        while (index < limit) {
            val digit = header[index].toInt() - '0'.code
            if (digit < 0 || digit > 7) break
            value = (value shl 3) + digit
            index++
        }
        return value
    }

    /** The data of a metadata member (a long name or pax records), and past its fill. */
    private fun readData(size: Long): ByteArray {
        if (size < 0 || size > MAX_METADATA_BYTES) throw IOException("Oversized tar metadata member")
        val data = ByteArray(size.toInt())
        var read = 0
        while (read < data.size) {
            val count = input.read(data, read, data.size - read)
            if (count < 0) throw IOException("Truncated tar archive")
            read += count
        }
        skipFully(fill(size).toLong())
        return data
    }

    private fun text(data: ByteArray): String {
        var end = data.size
        while (end > 0 && data[end - 1] == 0.toByte()) end--
        return String(data, 0, end, Charsets.UTF_8)
    }

    /** pax records: `<length> <key>=<value>\n`, the length counting the whole record. */
    private fun pax(data: ByteArray): Map<String, String> {
        val records = HashMap<String, String>()
        var position = 0
        while (position < data.size) {
            var cursor = position
            var length = 0
            while (cursor < data.size && data[cursor] != ' '.code.toByte()) {
                val digit = data[cursor].toInt() - '0'.code
                if (digit < 0 || digit > 9) throw IOException("Malformed pax header")
                length = length * 10 + digit
                cursor++
            }
            val end = position + length
            if (length <= 0 || cursor >= data.size || end > data.size) throw IOException("Malformed pax header")
            val start = cursor + 1
            var equals = start
            while (equals < end && data[equals] != '='.code.toByte()) equals++
            if (equals >= end) throw IOException("Malformed pax header")
            val valueEnd = if (data[end - 1] == '\n'.code.toByte()) end - 1 else end
            records[String(data, start, equals - start, Charsets.UTF_8)] =
                String(data, equals + 1, maxOf(valueEnd - equals - 1, 0), Charsets.UTF_8)
            position = end
        }
        return records
    }

    private fun fill(size: Long): Int = ((BLOCK - (size % BLOCK)) % BLOCK).toInt()

    private fun skipFully(count: Long) {
        var left = count
        while (left > 0) {
            val read = input.read(scratch, 0, minOf(left, scratch.size.toLong()).toInt())
            if (read < 0) throw IOException("Truncated tar archive")
            left -= read
        }
    }

    private companion object {
        const val BLOCK = 512
        const val SCRATCH_BYTES = 64 * 1024
        const val MAX_METADATA_BYTES = 1024 * 1024L

        const val NAME_OFFSET = 0
        const val NAME_LENGTH = 100
        const val MODE_OFFSET = 100
        const val MODE_LENGTH = 8
        const val SIZE_OFFSET = 124
        const val SIZE_LENGTH = 12
        const val CHECKSUM_OFFSET = 148
        const val CHECKSUM_LENGTH = 8
        const val TYPE_OFFSET = 156
        const val LINK_OFFSET = 157
        const val MAGIC_OFFSET = 257
        const val PREFIX_OFFSET = 345
        const val PREFIX_LENGTH = 155
        const val XSTAR_PREFIX_LENGTH = 131
        const val XSTAR_MAGIC_OFFSET = 508

        val GNU_MAGIC = "ustar ".toByteArray(Charsets.US_ASCII)
        val POSIX_MAGIC = byteArrayOf('u'.code.toByte(), 's'.code.toByte(), 't'.code.toByte(), 'a'.code.toByte(), 'r'.code.toByte(), 0)
        val XSTAR_MAGIC = byteArrayOf('t'.code.toByte(), 'a'.code.toByte(), 'r'.code.toByte(), 0)

        const val TYPE_HARD_LINK = '1'.code
        const val TYPE_SYMLINK = '2'.code
        const val TYPE_DIRECTORY = '5'.code
        const val TYPE_GNU_LONG_LINK = 'K'.code
        const val TYPE_GNU_LONG_NAME = 'L'.code
        const val TYPE_GNU_SPARSE = 'S'.code
        const val TYPE_PAX = 'x'.code
        const val TYPE_PAX_SOLARIS = 'X'.code
        const val TYPE_PAX_GLOBAL = 'g'.code
    }
}
