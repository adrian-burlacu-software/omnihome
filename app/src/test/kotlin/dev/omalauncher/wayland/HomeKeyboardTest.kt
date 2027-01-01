package dev.omalauncher.wayland

import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class HomeKeyboardTest {
    @TempDir lateinit var cache: File

    @Test fun `all printable US characters have a distinct evdev stroke`() {
        val strokes = (' '..'~').map { checkNotNull(Keys.forChar(it)) }
        assertEquals(95, strokes.distinct().size)
        assertEquals(13 to true, Keys.forChar('+'))
        assertEquals(28 to false, Keys.forChar('\n'))
        assertEquals(15 to false, Keys.forChar('\t'))
        assertNull(Keys.forChar('β'))
    }

    @Test fun `a Unicode keymap is private to the document task and released with it`() {
        val first = Keymap(US_KEYMAP, cache.resolve("one"))
        val second = Keymap(US_KEYMAP, cache.resolve("two"))
        first.slotFor('β'.code)
        assertTrue(first.file.readText().contains("key <OW0> { [ U03B2 ] };"))
        assertEquals(US_KEYMAP + '\u0000', second.file.readText())
        first.release()
        assertFalse(cache.resolve("one").exists())
        assertTrue(second.file.exists())
        second.release()
    }

    @Test fun `an occupied keymap directory stays intact`() {
        val sentinel = cache.resolve("keymap-0.xkb")
        sentinel.writeText("existing")
        assertThrows(IllegalStateException::class.java) { Keymap(US_KEYMAP, cache) }
        assertEquals("existing", sentinel.readText())
    }
}
