package com.phoshdroid.app.launch

import com.phoshdroid.app.BuildConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * `rootfs/overlay/GENERATION` is the one number the APK's baseline and the packer share, and
 * `rootfs/overlay-generation.py` is the one parser both go through (app/build.gradle.kts for the APK,
 * rootfs/pack-overlay.sh for the bundle). These tests run that script for real.
 */
class OverlayGenerationFileTest {
    @TempDir
    lateinit var work: File

    private val repoRoot: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "rootfs/overlay-generation.py").isFile }
    private val script = File(repoRoot, "rootfs/overlay-generation.py")

    private class Ran(val exit: Int, val out: String, val err: String)

    private fun run(vararg command: String, env: Map<String, String?> = emptyMap(), dir: File? = null): Ran {
        val builder = ProcessBuilder(*command).also { if (dir != null) it.directory(dir) }
        for ((key, value) in env) if (value == null) builder.environment().remove(key) else builder.environment()[key] = value
        val out = File(work, "out.${System.nanoTime()}")
        val err = File(work, "err.${System.nanoTime()}")
        val process = builder.redirectOutput(out).redirectError(err).start()
        check(process.waitFor(60, TimeUnit.SECONDS)) { "timed out: ${command.toList()}" }
        return Ran(process.exitValue(), out.readText(), err.readText())
    }

    private fun read(file: File) = run("python3", script.path, "read", file.path)

    private fun fileWith(text: String, name: String = "GENERATION") = File(work, name).apply { writeText(text) }

    @Test
    fun `a file holding one integer reads as that integer`() {
        for ((text, expected) in listOf("0\n" to 0, "0" to 0, "7\n" to 7, "7" to 7, "42\n" to 42, "999999999\n" to 999_999_999)) {
            val ran = read(fileWith(text))
            assertEquals(0, ran.exit, "'$text': ${ran.err}")
            assertEquals("$expected\n", ran.out, "'$text'")
        }
    }

    @Test
    fun `a missing, empty or malformed file fails loudly with nothing on stdout, never as 0`() {
        val malformed = listOf(
            "", "\n", "\n\n", "abc\n", "-1\n", "+1\n", "1.5\n", "07\n", "00\n", " 7\n", "7 \n", "7\n8\n", "7\n\n", "7\r\n",
            "1000000000\n", "99999999999999999999\n", "0x7\n", "# 7\n", "7 # the generation\n", "seven\n", "\uFF17\n", "7\u0000",
        )
        for (text in malformed) {
            val file = fileWith(text)
            val ran = read(file)
            assertEquals(1, ran.exit, "'${text.replace("\n", "\\n")}' must be refused")
            assertEquals("", ran.out, "nothing on stdout that a build could mistake for a value")
            assertTrue(ran.err.contains(file.path) && ran.err.startsWith("overlay-generation:"), ran.err)
        }
        val missing = read(File(work, "no-such-file"))
        assertEquals(1, missing.exit)
        assertEquals("", missing.out)
        assertTrue(missing.err.contains("cannot read"), missing.err)
        assertEquals(1, read(work).exit, "a directory is not a generation either")
        File(work, "big").writeBytes(ByteArray(4096) { '1'.code.toByte() })
        assertEquals(1, read(File(work, "big")).exit)
    }

    @Test
    fun `record raises the file only upward, atomically, and refuses everything else untouched`() {
        val file = fileWith("3\n")
        val ok = run("python3", script.path, "record", file.path, "5")
        assertEquals(0, ok.exit, ok.err)
        assertEquals("5\n", file.readText())

        for (value in listOf("5", "4", "0", "-1", "abc", "6.5", "1000000000", "")) {
            val ran = run("python3", script.path, "record", file.path, value)
            assertEquals(1, ran.exit, "record $value")
            assertEquals("5\n", file.readText(), "'$value' must leave the file as it was")
        }
        val broken = fileWith("garbage\n", "BROKEN")
        assertEquals(1, run("python3", script.path, "record", broken.path, "9").exit, "a malformed file is never overwritten into validity")
        assertEquals("garbage\n", broken.readText())
        assertEquals(listOf("BROKEN", "GENERATION"), work.listFiles()!!.map { it.name }.filter { !it.startsWith("out.") && !it.startsWith("err.") }.sorted(), "no temp file is left behind")
    }

    @Test
    fun `the committed generation file parses, and it is exactly the baseline this build was made with`() {
        val file = File(repoRoot, "rootfs/overlay/GENERATION")
        assertTrue(file.isFile, "the file the APK and the packer both read must be committed")
        val ran = read(file)
        assertEquals(0, ran.exit, ran.err)
        assertEquals(BuildConfig.OVERLAY_BASELINE_GENERATION, ran.out.trim().toInt(), "BuildConfig is derived from the file, not typed in")
        assertFalse(File(repoRoot, "app/build.gradle.kts").readText().contains("\"OVERLAY_BASELINE_GENERATION\", \"0\""), "no literal baseline in the build script")
    }

    /** The packer in a temporary tree of its own, so its generation file can be anything. */
    private fun packer(generationFile: String?, vararg args: String): Ran {
        val tree = File(work, "tree.${System.nanoTime()}")
        File(tree, "rootfs/overlay").mkdirs()
        File(repoRoot, "rootfs/pack-overlay.sh").copyTo(File(tree, "rootfs/pack-overlay.sh"))
        script.copyTo(File(tree, "rootfs/overlay-generation.py"))
        if (generationFile != null) File(tree, "rootfs/overlay/GENERATION").writeText(generationFile)
        return run(
            "bash", File(tree, "rootfs/pack-overlay.sh").path,
            *args, "--version-name", "0.1.1", "--version-code", "1", "--min-app", "0",
            env = mapOf("OMDROID_OVERLAY_SIGNING_KEY" to null),
        )
    }

    @Test
    fun `the packer refuses a generation that is not above the file, and a missing or malformed file, before it looks at any key`() {
        for (generation in listOf("5", "4", "1")) {
            val ran = packer("5\n", "--generation", generation)
            assertEquals(1, ran.exit, "--generation $generation against 5")
            assertTrue(ran.err.contains("is not above this tree's rootfs/overlay/GENERATION (5)"), ran.err)
        }
        // One above passes the generation gate and is then stopped by the (unset) signing key: the order is the point.
        val above = packer("5\n", "--generation", "6")
        assertEquals(1, above.exit)
        assertTrue(above.err.contains("OMDROID_OVERLAY_SIGNING_KEY is not set"), above.err)

        val missing = packer(null, "--generation", "1")
        assertEquals(1, missing.exit)
        assertTrue(missing.err.contains("cannot read") && missing.err.contains("unusable"), missing.err)
        for (text in listOf("", "x\n", "07\n", "-1\n", "1 2\n")) {
            val ran = packer(text, "--generation", "9")
            assertEquals(1, ran.exit, "'$text'")
            assertTrue(ran.err.contains("must hold exactly one integer") && ran.err.contains("unusable"), "'$text': ${ran.err}")
            assertFalse(ran.err.contains("OMDROID_OVERLAY_SIGNING_KEY"), "a broken file must stop it before the key is read: ${ran.err}")
        }
    }
}
