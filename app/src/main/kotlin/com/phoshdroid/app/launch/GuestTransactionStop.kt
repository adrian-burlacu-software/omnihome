package com.phoshdroid.app.launch

import com.phoshdroid.app.proot.ProcTree
import java.util.concurrent.TimeUnit

/** Let PRoot kill its tracees, including GPG helpers reparented outside its process tree. */
internal object GuestTransactionStop {
    fun stop(
        process: Process,
        timeoutMs: Long = 5_000,
        signal: (Int, Int) -> Unit = android.os.Process::sendSignal,
    ) {
        if (!process.isAlive) return
        val pid = ProcTree.pidOf(process)
        check(pid > 0) { "Cannot identify the desktop update process" }
        // PRoot handles SIGQUIT by killing every tracee and draining its event loop.
        // SIGTERM is ignored; SIGKILL bypasses that cleanup and can orphan gpg-agent.
        signal(pid, 3)
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        var interrupted = false
        try {
            while (process.isAlive) {
                val remaining = deadline - System.nanoTime()
                check(remaining > 0) { "Desktop update cancellation is still running; restart the app before retrying" }
                try {
                    process.waitFor(remaining, TimeUnit.NANOSECONDS)
                } catch (_: InterruptedException) {
                    // Service teardown may cancel again. Finish cleanup before releasing the root.
                    interrupted = true
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
    }
}
