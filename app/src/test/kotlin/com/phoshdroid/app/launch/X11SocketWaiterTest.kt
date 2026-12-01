package com.phoshdroid.app.launch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class X11SocketWaiterTest {

    @TempDir
    lateinit var tempDir: File

    @Test
    fun `returns immediately without sleeping when socket is already connectable`() {
        var now = 1_000L
        val sleeps = mutableListOf<Long>()

        val result =
            X11SocketWaiter.waitUntilConnectable(
                socketFile = File(tempDir, "X0"),
                clockMs = { now },
                sleepMs = { ms ->
                    sleeps.add(ms)
                    now += ms
                },
                probe = { true },
            )

        assertTrue(result.connectable)
        assertEquals(1, result.attempts)
        assertEquals(0L, result.elapsedMs)
        assertTrue(sleeps.isEmpty())
    }

    @Test
    fun `polls at short interval and returns as soon as socket becomes connectable`() {
        var now = 0L
        val sleeps = mutableListOf<Long>()
        var calls = 0

        val result =
            X11SocketWaiter.waitUntilConnectable(
                socketFile = File(tempDir, "X0"),
                timeoutMs = 10_000L,
                pollIntervalMs = 10L,
                clockMs = { now },
                sleepMs = { ms ->
                    sleeps.add(ms)
                    now += ms
                },
                probe = {
                    calls++
                    calls >= 3
                },
            )

        assertTrue(result.connectable)
        assertEquals(3, result.attempts)
        assertEquals(listOf(10L, 10L), sleeps)
        assertEquals(20L, result.elapsedMs)
    }

    @Test
    fun `respects total timeout budget without oversleeping`() {
        var now = 0L
        val sleeps = mutableListOf<Long>()

        val result =
            X11SocketWaiter.waitUntilConnectable(
                socketFile = File(tempDir, "X0"),
                timeoutMs = 35L,
                pollIntervalMs = 10L,
                clockMs = { now },
                sleepMs = { ms ->
                    sleeps.add(ms)
                    now += ms
                },
                probe = { false },
            )

        assertFalse(result.connectable)
        assertEquals(listOf(10L, 10L, 10L, 5L), sleeps)
        assertEquals(5, result.attempts)
        assertEquals(35L, result.elapsedMs)
    }

    @Test
    fun `probeLocalSocket returns false immediately when socket file is absent`() {
        val missing = File(tempDir, "missing-X0")
        assertFalse(X11SocketWaiter.probeLocalSocket(missing))
    }

    @Test
    fun `wakes well before old 500 ms poll when listener appears after a brief delay`() {
        val socketFile = File(tempDir, "X0")
        val server = AtomicReference<ServerSocket?>(null)
        val port = AtomicInteger(-1)
        val starter =
            Thread {
                Thread.sleep(30)
                val s = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
                port.set(s.localPort)
                server.set(s)
                socketFile.createNewFile()
            }
        starter.start()
        try {
            val result =
                X11SocketWaiter.waitUntilConnectable(
                    socketFile = socketFile,
                    timeoutMs = 2_000L,
                    pollIntervalMs = 10L,
                    probe = { file ->
                        val p = port.get()
                        if (!file.exists() || p <= 0) {
                            false
                        } else {
                            try {
                                Socket(InetAddress.getLoopbackAddress(), p).use { true }
                            } catch (_: IOException) {
                                false
                            }
                        }
                    },
                )
            assertTrue(result.connectable)
            assertTrue(result.attempts >= 2, "expected multiple short probes, got ${result.attempts}")
            assertTrue(result.elapsedMs < 400L, "expected wake well below 500 ms, took ${result.elapsedMs}ms")
        } finally {
            starter.join(1_000L)
            server.get()?.close()
        }
    }
}
