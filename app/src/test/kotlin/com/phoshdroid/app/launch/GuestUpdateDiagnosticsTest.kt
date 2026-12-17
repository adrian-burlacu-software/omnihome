package com.phoshdroid.app.launch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.AccessDeniedException

class GuestUpdateDiagnosticsTest {
    @TempDir
    lateinit var tempDir: File

    @Test fun `shows pre-transaction error without reading unrelated logs`() {
        val txDir = File(tempDir, "guest-update-transactions").apply { mkdirs() }
        val staleDir = File(txDir, "omarchy-runtime-old").apply { mkdirs() }
        File(staleDir, "transaction.log").writeText("stale failure from an earlier attempt\n")

        val text = GuestUpdateDiagnostics.format(
            headline = "Update failed.",
            transactionsDir = txDir,
            candidateName = null,
            error = AccessDeniedException("/mnt/qwen4"),
        )

        assertTrue(text.contains("Update failed."))
        assertTrue(text.contains("AccessDeniedException: /mnt/qwen4"))
        assertFalse(text.contains("stale failure"))
    }

    @Test fun `extracts pacman conflict lines ahead of Python traceback`() {
        val txDir = File(tempDir, "guest-update-transactions").apply { mkdirs() }
        val candidate = "omarchy-runtime-6af67162c73d-bb581131"
        val candidateDir = File(txDir, candidate).apply { mkdirs() }
        File(candidateDir, "transaction.log").writeText(
            """
            checking for file conflicts...
            error: failed to commit transaction (conflicting files)
            quickshell: /usr/share/libalpm/hooks/quickshell-check.hook exists in filesystem
            Errors occurred, no packages were upgraded.
            Traceback (most recent call last):
              File "/run/omdroid-update/upgrade.py", line 413, in <module>
                apply(a.inputs.resolve(), a.cohort)
            subprocess.CalledProcessError: Command ['pacman', '${"x".repeat(500)}'] returned non-zero exit status 1.
            """.trimIndent() + "\n",
        )

        val text = GuestUpdateDiagnostics.format(
            headline = "Update failed.",
            transactionsDir = txDir,
            candidateName = candidate,
            error = IllegalStateException("Guest package transaction failed (1); details: transaction.log"),
        )

        assertTrue(text.contains("error: failed to commit transaction (conflicting files)"))
        assertTrue(text.contains("quickshell-check.hook exists in filesystem"))
        assertFalse(text.contains("CalledProcessError"))
    }

    @Test fun `rejects path traversal in candidate name`() {
        val txDir = File(tempDir, "guest-update-transactions").apply { mkdirs() }
        File(tempDir, "transaction.log").writeText("outside\n")

        val text = GuestUpdateDiagnostics.format(
            headline = "Update failed.",
            transactionsDir = txDir,
            candidateName = "..",
        )

        assertEquals("Update failed.", text)
    }
}
