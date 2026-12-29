package com.phoshdroid.app.update

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.TimeUnit

/** omnihome-update-route.sh turns Omdroid's `omarchy update` dead end into Omnihome's update. */
class UpdateRouteScriptTest {
    @TempDir
    lateinit var dir: File

    private val script: File =
        generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "rootfs/overlay/etc/phoshdroid/complete/omnihome-update-route.sh") }
            .first { it.isFile }

    // omarchy-update as Omdroid 0.0.37's guest ships it (rootfs/patches/omarchy/0001-android-runtime.patch).
    private val upstream =
        """
        #!/bin/bash
        # omarchy:requires-sudo=true

        # Omdroid ships the tested guest desktop and graphics stack together.
        if [[ ${'$'}{OMARCHY_PROOT:-0} == 1 ]]; then
          echo "Update the Omdroid Android app to update this desktop."
          exit 0
        fi

        set -e
        """.trimIndent() + "\n"

    private fun route(file: File) {
        val p = ProcessBuilder("bash", script.path, file.path).redirectErrorStream(true).start()
        assertTrue(p.waitFor(10, TimeUnit.SECONDS))
        assertEquals(0, p.exitValue(), p.inputStream.bufferedReader().readText())
    }

    @Test
    fun `the dead end runs Omnihome's update and keeps everything else`() {
        val f = File(dir, "omarchy-update").apply { writeText(upstream); setExecutable(true) }
        route(f)
        val text = f.readText()
        assertFalse(text.contains("Update the Omdroid Android app"))
        assertTrue(text.contains("  bash /etc/phoshdroid/complete/omnihome-update.sh \"${'$'}@\"\n  exit 0\nfi\n"))
        assertEquals(upstream.lines().size, text.lines().size)
        assertTrue(f.canExecute())
        // Idempotent: a second session start changes nothing.
        route(f)
        assertEquals(text, f.readText())
    }

    @Test
    fun `the earlier Omnihome route (app update only) is brought up to date`() {
        val earlier =
            upstream.replace(
                "  echo \"Update the Omdroid Android app to update this desktop.\"",
                "  echo \"Omnihome updates this desktop together with the app.\"; bash /etc/phoshdroid/complete/omnihome-post-update.sh",
            )
        val f = File(dir, "omarchy-update").apply { writeText(earlier); setExecutable(true) }
        route(f)
        val text = f.readText()
        assertFalse(text.contains("omnihome-post-update.sh"))
        assertTrue(text.contains("  bash /etc/phoshdroid/complete/omnihome-update.sh \"${'$'}@\"\n"))
    }

    @Test
    fun `a file without the dead end is left alone`() {
        val f = File(dir, "omarchy-update").apply { writeText("#!/bin/bash\nset -e\necho real update\n") }
        route(f)
        assertEquals("#!/bin/bash\nset -e\necho real update\n", f.readText())
        route(File(dir, "missing"))
    }
}
