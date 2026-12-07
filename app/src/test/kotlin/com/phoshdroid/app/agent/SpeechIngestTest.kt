package com.phoshdroid.app.agent

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SpeechIngestTest {
    @Test
    fun `web pre-split trimmed sentences emit immediately as separate QUEUE_ADD utterances`() {
        val ingest = SpeechIngest()

        assertEquals(
            listOf("Sure, I can help with that."),
            ingest.ingest("Sure, I can help with that."),
        )
        assertEquals(
            listOf("First, let us check the logs."),
            ingest.ingest("First, let us check the logs."),
        )
        assertEquals(
            listOf("Does that sound good?"),
            ingest.ingest("Does that sound good?"),
        )
        assertEquals(
            listOf("Great!"),
            ingest.ingest("Great!"),
        )
        assertEquals("", ingest.pending)
        assertEquals(emptyList<String>(), ingest.flush())
    }

    @Test
    fun `multi-sentence chunk from web splits into separate utterances`() {
        val ingest = SpeechIngest()

        val utterances = ingest.ingest("Yes! That looks much better.")

        assertEquals(listOf("Yes!", "That looks much better."), utterances)
        assertEquals("", ingest.pending)
    }

    @Test
    fun `decimal split across standalone chunks stays whole`() {
        val ingest = SpeechIngest()

        assertEquals(emptyList<String>(), ingest.ingest("Pi is 3."))
        assertEquals(listOf("Pi is 3.14 today."), ingest.ingest("14 today."))
    }

    @Test
    fun `sentence ending in digit flushes separately when next sentence begins with a word`() {
        val ingest = SpeechIngest()

        assertEquals(emptyList<String>(), ingest.ingest("I counted to 3."))
        assertEquals(
            listOf("I counted to 3.", "Then I stopped."),
            ingest.ingest("Then I stopped."),
        )
    }

    @Test
    fun `accumulated prefix streaming diffs without repeating sentences`() {
        val ingest = SpeechIngest()

        assertEquals(emptyList<String>(), ingest.ingest("Hello"))
        assertEquals(emptyList<String>(), ingest.ingest("Hello world."))
        assertEquals(emptyList<String>(), ingest.ingest("Hello world."))
        assertEquals(listOf("Hello world."), ingest.ingest("Hello world. Next sentence"))
        assertEquals(listOf("Next sentence"), ingest.flush())
    }

    @Test
    fun `wrapped multi-word chunks without punctuation get a space instead of fusing words`() {
        val ingest = SpeechIngest()

        assertEquals(emptyList<String>(), ingest.ingest("This is a wrapped first half"))
        assertEquals(
            listOf("This is a wrapped first half and this finishes it."),
            ingest.ingest("and this finishes it."),
        )
    }

    @Test
    fun `raw subword token deltas join without spurious spaces`() {
        val ingest = SpeechIngest()

        assertEquals(emptyList<String>(), ingest.ingest("Hel"))
        assertEquals(emptyList<String>(), ingest.ingest("lo "))
        assertEquals(emptyList<String>(), ingest.ingest("wor"))
        assertEquals(listOf("Hello world."), ingest.ingest("ld."))
    }

    @Test
    fun `title abbreviations wait for the rest of the sentence`() {
        val ingest = SpeechIngest()

        assertEquals(emptyList<String>(), ingest.ingest("Dr."))
        assertEquals(listOf("Dr.", "Smith arrived."), ingest.ingest(" Smith arrived."))
    }

    @Test
    fun `reset clears prefix history so the same reply can be spoken in the next turn`() {
        val ingest = SpeechIngest()

        assertEquals(listOf("Done, all clear."), ingest.ingest("Done, all clear."))
        ingest.reset()
        assertEquals(listOf("Done, all clear."), ingest.ingest("Done, all clear."))
    }
}
