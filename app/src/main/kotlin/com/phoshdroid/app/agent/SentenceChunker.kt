package com.phoshdroid.app.agent

/**
 * Cuts streamed assistant text into sentences a text-to-speech engine can start on immediately.
 *
 * The bridge receives text in arbitrary fragments (token deltas, or the whole answer at once), so
 * chunking cannot assume a fragment boundary is a sentence boundary. A sentence is released as
 * soon as its terminator and the separator that follows it have both arrived; a trailing fragment
 * without a separator is held until [flush] (the bridge flushes after a short silence) so decimal
 * numbers such as `3.14` are never split.
 *
 * CJK terminators (`。！？…`) end a sentence even without a following space.
 */
class SentenceChunker(
    private val minChars: Int = 1,
    private val maxChars: Int = 320,
) {
    private val buffer = StringBuilder()

    /** Text received but not yet released as a sentence. */
    val pending: String
        get() = buffer.toString()

    /** Adds [delta] and returns every sentence that is now complete, in order. */
    fun append(delta: String): List<String> {
        if (delta.isNotEmpty()) buffer.append(delta)
        val sentences = mutableListOf<String>()
        while (true) {
            val cut = nextCut()
            if (cut <= 0) break
            val sentence = buffer.substring(0, cut).trim()
            buffer.delete(0, cut)
            if (sentence.isNotEmpty()) sentences.add(sentence)
        }
        return sentences
    }

    /** Releases the unterminated remainder; the buffer is empty afterwards. */
    fun flush(): List<String> {
        val rest = buffer.toString().trim()
        buffer.setLength(0)
        return if (rest.isEmpty()) emptyList() else listOf(rest)
    }

    fun clear() {
        buffer.setLength(0)
    }

    private fun nextCut(): Int {
        val length = buffer.length
        var i = 0
        while (i < length) {
            val ch = buffer[i]
            if (ch == '\n') {
                if (i >= minChars) return i + 1
                i++
                continue
            }
            if (ch in STRONG_TERMINATORS) {
                var run = i + 1
                while (run < length && (buffer[run] in STRONG_TERMINATORS || buffer[run] in CLOSERS)) run++
                return run
            }
            if (ch in ASCII_TERMINATORS) {
                var run = i + 1
                while (run < length && (buffer[run] in ASCII_TERMINATORS || buffer[run] in CLOSERS)) run++
                if (ch == '.' && isDecimalPoint(i, run)) {
                    i = run
                    continue
                }
                if (run >= length) break
                if (buffer[run].isWhitespace()) {
                    var cut = run
                    while (cut < length && buffer[cut].isWhitespace()) cut++
                    return cut
                }
                i = run
                continue
            }
            i++
        }
        return if (length > maxChars) hardCut(length) else 0
    }

    /** `3.14` stays whole: a dot between digits is not a sentence end. */
    private fun isDecimalPoint(index: Int, runEnd: Int): Boolean {
        val before = buffer.getOrNull(index - 1) ?: return false
        val after = buffer.getOrNull(runEnd) ?: return false
        return before.isDigit() && after.isDigit()
    }

    private fun hardCut(length: Int): Int {
        val limit = minOf(length, maxChars)
        var cut = limit
        while (cut > 0 && !buffer[cut - 1].isWhitespace()) cut--
        return if (cut > 0) cut else limit
    }

    private companion object {
        const val ASCII_TERMINATORS = ".!?"
        const val STRONG_TERMINATORS = "。！？…"
        const val CLOSERS = "\"')]”’】」』"
    }
}
