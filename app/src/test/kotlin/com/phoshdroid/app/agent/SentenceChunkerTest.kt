package com.phoshdroid.app.agent

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SentenceChunkerTest {
    @Test
    fun `releases a sentence only once its separator arrives`() {
        val chunker = SentenceChunker()
        assertEquals(emptyList<String>(), chunker.append("Hello world."))
        assertEquals(listOf("Hello world."), chunker.append(" Next"))
    }

    @Test
    fun `splits a whole answer into one chunk per sentence`() {
        val chunker = SentenceChunker()
        val sentences = chunker.append("One. Two! Three? Done")
        assertEquals(listOf("One.", "Two!", "Three?"), sentences)
        assertEquals(listOf("Done"), chunker.flush())
    }

    @Test
    fun `does not split a decimal number`() {
        val chunker = SentenceChunker()
        assertEquals(emptyList<String>(), chunker.append("Pi is 3.14 and e is 2.72."))
        assertEquals(listOf("Pi is 3.14 and e is 2.72."), chunker.append(" "))
    }

    @Test
    fun `keeps closing quotes and brackets with the sentence`() {
        val chunker = SentenceChunker()
        val sentences = chunker.append("He said \"stop.\" Then (silence.) After")
        assertEquals(listOf("He said \"stop.\"", "Then (silence.)"), sentences)
        assertEquals("After", chunker.pending)
    }

    @Test
    fun `holds the unterminated tail until flush and flushes it once`() {
        val chunker = SentenceChunker()
        chunker.append("A complete sentence. And a tail")
        assertEquals(listOf("And a tail"), chunker.flush())
        assertEquals(emptyList<String>(), chunker.flush())
        assertEquals("", chunker.pending)
    }

    @Test
    fun `wraps an overlong run at a word boundary`() {
        val chunker = SentenceChunker(maxChars = 40)
        val text = "word ".repeat(60).trim()
        val chunks = chunker.append(text).toMutableList()
        chunks.addAll(chunker.flush())
        assertEquals(text, chunks.joinToString(" "))
        assertTrue(chunks.all { it.length <= 40 }, chunks.joinToString(" | "))
        assertTrue(chunks.size > 5)
    }

    @Test
    fun `handles cjk punctuation without following whitespace`() {
        val chunker = SentenceChunker()
        assertEquals(listOf("你好。", "世界！"), chunker.append("你好。世界！"))
        assertEquals(emptyList<String>(), chunker.flush())
    }

    @Test
    fun `treats a newline as a boundary`() {
        val chunker = SentenceChunker()
        assertEquals(listOf("First line"), chunker.append("First line\nSecond"))
        assertEquals(listOf("Second"), chunker.flush())
    }

    @Test
    fun `drops whitespace-only fragments`() {
        val chunker = SentenceChunker()
        assertEquals(emptyList<String>(), chunker.append("   \n\n  "))
        assertEquals(emptyList<String>(), chunker.flush())
    }

    @Test
    fun `streams the first sentence while the rest is still arriving`() {
        val chunker = SentenceChunker()
        assertEquals(listOf("Hello there."), chunker.append("Hello there. And a second sen"))
        assertEquals("And a second sen", chunker.pending)
    }

    @Test
    fun `clear discards pending text`() {
        val chunker = SentenceChunker()
        chunker.append("unfinished")
        chunker.clear()
        assertEquals("", chunker.pending)
        assertEquals(emptyList<String>(), chunker.flush())
    }
}
