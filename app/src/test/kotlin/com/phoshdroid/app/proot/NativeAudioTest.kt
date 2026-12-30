package com.phoshdroid.app.proot

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class NativeAudioTest {
    @TempDir lateinit var prefix: File

    private fun runtime(idleModule: Boolean = true, openSl: Boolean = true): File {
        File(prefix, "bin").mkdirs()
        File(prefix, "bin/pulseaudio").createNewFile()
        val modules = File(prefix, "lib/pulseaudio/modules").apply { mkdirs() }
        if (idleModule) File(modules, "module-suspend-on-idle.so").createNewFile()
        if (openSl) File(modules, "module-sles-sink.so").createNewFile()
        return prefix
    }

    private fun command(idleModule: Boolean, openSl: Boolean = true): List<String> {
        lateinit var command: List<String>
        val audio = NativeAudio(File(prefix, "audio"), launch = {
            command = it.command()
            ProcessBuilder("true").start()
        }) {}
        audio.start(runtime(idleModule, openSl))
        assertTrue(audio.waitFor(2000))
        return command
    }

    @Test
    fun `idle audio suspends after five seconds while the listener stays available`() {
        val args = command(true)
        val sink = args.indexOf("--load=module-sles-sink sink_name=AAudio_sink rate=48000 latency=20")
        assertFalse("--load=module-aaudio-sink" in args)
        val suspend = args.indexOf("--load=module-suspend-on-idle timeout=5")
        val listener = args.indexOfFirst { it.startsWith("--load=module-native-protocol-tcp listen=127.0.0.1 port=4715 ") }
        assertTrue(sink >= 0 && suspend > sink && listener > suspend)
        assertTrue("--exit-idle-time=-1" in args && "--daemonize=no" in args)
    }

    @Test
    fun `an older prefix can still play audio without the optional idle module`() {
        val args = command(false)
        assertTrue("--load=module-aaudio-sink" in args)
        assertFalse(args.any { it.contains("suspend-on-idle") })
    }

    @Test
    fun `AAudio fallback never loads the incompatible idle module`() {
        val args = command(idleModule = true, openSl = false)
        assertTrue("--load=module-aaudio-sink" in args)
        assertFalse(args.any { it.contains("suspend-on-idle") || it.contains("sles-sink") })
    }

    @Test
    fun `a delayed startup cannot open audio after teardown`() {
        var launched = false
        val audio = NativeAudio(File(prefix, "audio"), launch = {
            launched = true
            error("Unexpected launch")
        }) {}
        val stop = audio.retire()
        audio.start(runtime())
        assertFalse(launched)
        assertEquals(StopOutcome.ALREADY_DEAD, ProcessStop.stop(stop.process, 25, 25))
    }

    @Test
    fun `shutdown during spawn drains the audio child before a replacement desktop starts`() {
        val spawning = CountDownLatch(1)
        val release = CountDownLatch(1)
        val restarted = CountDownLatch(1)
        val coordinator = SessionSwitchCoordinator(dispatchToMain = { it() })
        val audio = NativeAudio(File(prefix, "audio"), launch = {
            spawning.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            ProcessBuilder("sleep", "20").start()
        }) {}
        val worker = thread { audio.start(runtime()) }
        try {
            assertTrue(spawning.await(2, TimeUnit.SECONDS))
            coordinator.stop(listOf(audio.retire()))
            coordinator.switchTo(emptyList()) { restarted.countDown() }
            assertFalse(restarted.await(50, TimeUnit.MILLISECONDS))
        } finally {
            release.countDown()
        }
        worker.join(2000)
        assertTrue(restarted.await(5, TimeUnit.SECONDS))
        assertFalse(audio.isAlive)
    }

    @Test
    fun `a stubborn server gets an explicit kill only for its own live pid`() {
        val calls = mutableListOf<Pair<Int, Int>>()
        val child = ProcessBuilder("sh", "-c", "trap '' TERM; echo ready; exec sleep 20").start()
        try {
            assertEquals("ready", child.inputStream.bufferedReader().readLine())
            val audio = NativeAudio(File(prefix, "audio"), launch = { child }, signal = { pid, signal ->
                calls += pid to signal
                child.destroyForcibly()
            }) {}
            audio.start(runtime())
            audio.start(prefix)
            assertEquals(StopOutcome.KILLED, ProcessStop.stop(audio.retire().process, 100, 2000))
            audio.destroyForcibly()
            assertEquals(listOf(ProcTree.pidOf(child) to 9), calls)
        } finally {
            child.destroyForcibly()
        }
    }
}
