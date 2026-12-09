package com.phoshdroid.app.launch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * The seed the Agent APK carries: installed once per seed version under a fixed guest path, with its
 * own recorded state, so a later start stats the file instead of copying 290 MB again
 * (`docs/omarchy/llamacpp-backend.md`, "The baked prefix seed").
 */
class GuestPrefixSeedTest {

    @TempDir
    lateinit var guestRoot: File

    private val model = "Qwen4-35B-A3B-UD-IQ2_XXS-GGUF"

    private fun seedPath(): String = "${GuestPrefixSeed.GUEST_DIR}/$model/prefix.bin"

    private fun propertiesPath(): String = "${GuestPrefixSeed.GUEST_DIR}/$model/seed.properties"

    private fun entry(path: String, text: String): GuestOverlay.Entry {
        val bytes = text.toByteArray()
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        return GuestOverlay.Entry(path, bytes.size.toLong(), sha)
    }

    /** One seed version: its two guest paths and their contents, the way the manifest lists them. */
    private fun version(state: String, properties: String): Map<String, String> =
        mapOf(seedPath() to state, propertiesPath() to properties)

    private fun entriesOf(contents: Map<String, String>): List<GuestOverlay.Entry> =
        contents.map { (path, text) -> entry(path, text) }

    /**
     * Installs one seed version the way the activity does. `opened` records every path the APK asset
     * reader was asked for, so a start that should not read the asset can assert that it did not.
     * The reader is keyed by the path it is given - the guest path, not the content.
     */
    private fun install(contents: Map<String, String>, opened: MutableList<String> = mutableListOf()): List<String> {
        val open: (String) -> InputStream = { path ->
            opened.add(path)
            contents.getValue(path).byteInputStream()
        }
        return GuestPrefixSeed.sync(entriesOf(contents), guestRoot, open)
    }

    @Test
    fun `installs the seed at the path the guest links from`() {
        val changed = install(version("kv-state", "key=9d6a8c4638cbc8e9"))

        assertEquals(listOf(seedPath(), propertiesPath()), changed)
        assertEquals("kv-state", File(guestRoot, seedPath()).readText())
        assertTrue(File(guestRoot, GuestPrefixSeed.STATE_FILE).isFile, "the seed records its own state")
        assertFalse(File(guestRoot, GuestOverlay.STATE_FILE).exists(), "the overlay record is untouched")
    }

    @Test
    fun `a second start reuses the installed seed without opening the APK asset`() {
        val contents = version("kv-state", "key=9d6a8c4638cbc8e9")
        install(contents)
        val before = File(guestRoot, seedPath()).lastModified()
        val opened = mutableListOf<String>()

        val changed = install(contents, opened)

        assertTrue(changed.isEmpty(), "nothing to do on the second start")
        assertTrue(opened.isEmpty(), "an unchanged seed is not read from the APK again: $opened")
        assertEquals(before, File(guestRoot, seedPath()).lastModified(), "the installed seed is not rewritten")
    }

    @Test
    fun `a new bake overwrites the previous seed for the same model instead of adding a file`() {
        install(version("v1", "key=old"))
        val changed = install(version("v2", "key=new"))

        assertEquals(listOf(seedPath(), propertiesPath()), changed)
        assertEquals("v2", File(guestRoot, seedPath()).readText())
        assertEquals(2, File(guestRoot, GuestPrefixSeed.GUEST_DIR).walkTopDown().count { it.isFile })
    }

    @Test
    fun `the asset path drops the dot directory the asset merger would skip`() {
        // Android's asset merger ignores dot directories and the guest path runs through .cache:
        // staging the guest path verbatim put the manifest in the APK and left the seed out.
        assertEquals(
            "$model/prefix.bin",
            GuestPrefixSeed.assetPath("${GuestPrefixSeed.GUEST_DIR}/$model/prefix.bin"),
        )
    }

    @Test
    fun `an APK with no seed does nothing at all`() {
        val changed = GuestPrefixSeed.sync(emptyList(), guestRoot) { error("nothing to open") }

        assertTrue(changed.isEmpty())
        assertEquals(0, guestRoot.listFiles()?.size ?: 0)
    }
}
