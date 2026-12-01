package com.phoshdroid.app.launch

import android.net.LocalSocket
import android.net.LocalSocketAddress
import java.io.File
import java.io.IOException

/**
 * Waits for the in-process X11 server's Unix domain socket to become connectable.
 *
 * Replaces the fixed 500 ms existence poll in [com.phoshdroid.app.LauncherActivity]:
 * returns immediately on the first successful connect (or within one short poll
 * interval) while preserving the same 10 s total timeout budget.
 */
object X11SocketWaiter {
    const val DEFAULT_TIMEOUT_MS = 10_000L
    const val DEFAULT_POLL_INTERVAL_MS = 10L

    data class Result(
        val connectable: Boolean,
        val attempts: Int,
        val elapsedMs: Long,
    )

    fun waitUntilConnectable(
        socketFile: File,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
        clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
        sleepMs: (Long) -> Unit = { Thread.sleep(it) },
        probe: (File) -> Boolean = ::probeLocalSocket,
    ): Result {
        require(timeoutMs >= 0L) { "timeoutMs must be non-negative" }
        require(pollIntervalMs > 0L) { "pollIntervalMs must be positive" }
        val startedAt = clockMs()
        var attempts = 0
        while (true) {
            attempts++
            if (probe(socketFile)) {
                return Result(
                    connectable = true,
                    attempts = attempts,
                    elapsedMs = (clockMs() - startedAt).coerceAtLeast(0L),
                )
            }
            val elapsed = (clockMs() - startedAt).coerceAtLeast(0L)
            val remaining = timeoutMs - elapsed
            if (remaining <= 0L) {
                return Result(
                    connectable = false,
                    attempts = attempts,
                    elapsedMs = elapsed,
                )
            }
            sleepMs(minOf(pollIntervalMs, remaining))
        }
    }

    fun probeLocalSocket(socketFile: File): Boolean {
        if (!socketFile.exists()) return false
        val socket = LocalSocket()
        return try {
            socket.connect(
                LocalSocketAddress(
                    socketFile.absolutePath,
                    LocalSocketAddress.Namespace.FILESYSTEM,
                ),
            )
            true
        } catch (_: IOException) {
            false
        } finally {
            try {
                socket.close()
            } catch (_: IOException) {
                // Best-effort close on probe socket.
            }
        }
    }
}
