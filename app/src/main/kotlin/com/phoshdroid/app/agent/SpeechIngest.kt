package com.phoshdroid.app.agent

import java.util.Locale

/**
 * Pure JVM ingest stage between `window.OmdroidVoice.speak(text)` and `TextToSpeech.speak(..., QUEUE_ADD)`.
 *
 * Callers send text in three shapes:
 * 1. **Pre-split trimmed sentences** — the web UI's `SpeechChunker` + `speakText()` calls
 *    `speak("First sentence.")`, `speak("Second sentence?")`, each trimmed with no trailing space.
 * 2. **Accumulated prefix** — `speak("Hello")`, `speak("Hello world.")`, `speak("Hello world. Next")`.
 * 3. **Raw token deltas** — `speak("Pi is 3.")`, `speak("14 today.")`, `speak(" Next")`.
 *
 * Without this stage, two consecutive trimmed sentences from the web UI (`"First."` then `"Second."`)
 * were concatenated inside [SentenceChunker] without whitespace (`"First.Second."`), held until the
 * idle flush timer, and spoken as one glued utterance instead of separate `QUEUE_ADD` utterances.
 */
class SpeechIngest(
    private val chunker: SentenceChunker = SentenceChunker(),
) {
    private var lastReceivedText = ""

    /** Text held back waiting for the rest of a sentence or a flush. */
    val pending: String
        get() = chunker.pending

    /**
     * Ingests one `speak(value)` call and returns every utterance ready to be queued immediately
     * via `TextToSpeech.QUEUE_ADD`.
     */
    fun ingest(value: String): List<String> {
        if (value.isBlank()) {
            return chunker.flush()
        }
        if (lastReceivedText.isNotEmpty() && value == lastReceivedText) {
            return emptyList()
        }
        if (lastReceivedText.isNotEmpty() && value.startsWith(lastReceivedText)) {
            val delta = value.substring(lastReceivedText.length)
            lastReceivedText = value
            return chunker.append(delta)
        }

        // Standalone chunk or raw token delta.
        lastReceivedText =
            if (lastReceivedText.isEmpty()) value else lastReceivedText + value

        val out = mutableListOf<String>()
        val pendingBefore = chunker.pending
        if (pendingBefore.isNotEmpty() && !value.first().isWhitespace() && !isDecimalContinuation(pendingBefore, value)) {
            if (endsWithSentenceTerminator(pendingBefore)) {
                out.addAll(chunker.flush())
            } else if (needsInterChunkSpace(pendingBefore, value)) {
                out.addAll(chunker.append(" "))
            }
        }

        out.addAll(chunker.append(value))

        val pendingAfter = chunker.pending
        if (pendingAfter.isNotEmpty() && shouldReleaseStandaloneSentence(value, pendingAfter)) {
            out.addAll(chunker.flush())
        }
        return out
    }

    /** Releases any unterminated remainder at end-of-stream or after the idle timer. */
    fun flush(): List<String> = chunker.flush()

    /** Clears pending text and prefix history at turn boundaries or barge-in. */
    fun reset() {
        chunker.clear()
        lastReceivedText = ""
    }

    private fun shouldReleaseStandaloneSentence(
        incoming: String,
        pendingText: String,
    ): Boolean {
        val trimmed = pendingText.trim()
        if (trimmed.isEmpty()) return false
        // Only eagerly flush when the caller sent a chunk without trailing whitespace
        // (matching web speakText(chunk.trim())); fragments ending with whitespace have already
        // been split by SentenceChunker.
        if (incoming.last().isWhitespace()) return false
        val endIdx = lastNonCloserIndex(trimmed)
        if (endIdx < 0) return false
        val term = trimmed[endIdx]
        if (term == '!' || term == '?') return hasBalancedQuotes(trimmed)
        if (term != '.') return false
        // Keep `"Pi is 3."` buffered briefly in case `"14"` is the very next token.
        val before = trimmed.getOrNull(endIdx - 1) ?: return false
        if (before.isDigit()) return false
        // Ellipsis (`...`) is always a clean pause/end.
        if (before == '.') return hasBalancedQuotes(trimmed)
        // Avoid eager-flushing a single-word title/initial token such as `"Mr."`, `"Dr."`, `"A."`.
        val lastWord = extractWordBeforeDot(trimmed, endIdx)
        if (lastWord.length <= 1 || lastWord.lowercase(Locale.ROOT) in ABBREVIATIONS) {
            return false
        }
        return hasBalancedQuotes(trimmed)
    }

    private fun endsWithSentenceTerminator(text: String): Boolean {
        val trimmed = text.trimEnd()
        val endIdx = lastNonCloserIndex(trimmed)
        if (endIdx < 0) return false
        return trimmed[endIdx] in TERMINATORS
    }

    private fun isDecimalContinuation(
        pendingText: String,
        incoming: String,
    ): Boolean {
        val trimmed = pendingText.trimEnd()
        if (trimmed.length < 2 || trimmed.last() != '.') return false
        val beforeDot = trimmed[trimmed.length - 2]
        val firstIncoming = incoming.firstOrNull() ?: return false
        return beforeDot.isDigit() && firstIncoming.isDigit()
    }

    /**
     * When the web chunker wraps a long sentence at 240 chars without terminal punctuation, both
     * halves are multi-word trimmed strings (`"first half ..."` then `"second half."`). Insert a
     * space between them so words never fuse, while keeping single-token splits (`"Hel"` + `"lo"`)
     * untouched.
     */
    private fun needsInterChunkSpace(
        pendingText: String,
        incoming: String,
    ): Boolean {
        if (pendingText.last().isWhitespace() || incoming.first().isWhitespace()) return false
        if (pendingText.none { it.isWhitespace() }) return false
        val first = incoming.first()
        if (first in CLOSERS || first in TERMINATORS || first == ',' || first == ';' || first == ':') {
            return false
        }
        return incoming.any { it.isWhitespace() }
    }

    private fun lastNonCloserIndex(text: String): Int {
        var idx = text.length - 1
        while (idx >= 0 && text[idx] in CLOSERS) idx--
        return idx
    }

    private fun extractWordBeforeDot(
        text: String,
        dotIndex: Int,
    ): String {
        var start = dotIndex
        while (start > 0 && text[start - 1].isLetter()) start--
        return text.substring(start, dotIndex)
    }

    private fun hasBalancedQuotes(text: String): Boolean {
        val straightQuotes = text.count { it == '"' }
        return straightQuotes % 2 == 0
    }

    private companion object {
        const val TERMINATORS = ".!?。！？…"
        const val CLOSERS = "\"')]”’】」』"
        val ABBREVIATIONS = setOf("mr", "mrs", "ms", "dr", "prof", "sr", "jr", "st", "vs", "eg", "ie")
    }
}
