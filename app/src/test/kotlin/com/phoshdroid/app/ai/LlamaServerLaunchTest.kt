package com.phoshdroid.app.ai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class LlamaServerLaunchTest {
    private fun value(
        args: List<String>,
        flag: String,
    ): String? = args.indexOf(flag).takeIf { it >= 0 }?.let { args.getOrNull(it + 1) }

    @Test
    fun `always loads with -lm mmap and -nr whatever the entry, port and threads`() {
        val entries =
            listOf(
                LlamaCppFixtures.entry(),
                LlamaCppFixtures.entry(context = 512, ubatch = 4),
                LlamaCppFixtures.entry(pager = MoePagerSpec(pool = 8, bias = 0.0, readers = 1)),
            )
        val plans = listOf(ThreadPlan(1), ThreadPlan(4), ThreadPlan(2, "0xc0"))
        for (entry in entries) {
            for (plan in plans) {
                for (port in listOf(1024, 41_234, 65_535)) {
                    val args = LlamaServerLaunch.build(entry, port, plan).args
                    assertEquals("mmap", value(args, "-lm"), "$args")
                    assertTrue("-nr" in args, "$args")
                    assertFalse(args.any { it == "--repack" || it == "--mlock" || it == "none" || it == "dio" }, "$args")
                }
            }
        }
    }

    @Test
    fun `passes the catalogue context and ubatch and the memory-safety flags`() {
        val spec = LlamaServerLaunch.build(LlamaCppFixtures.entry(context = 8192, ubatch = 4), 41_234, ThreadPlan(4))
        val args = spec.args
        assertEquals("/home/omarchy/models/Qwen4-Test-GGUF/Qwen4-Test-00001-of-00002.gguf", value(args, "-m"))
        assertEquals("Qwen4-Test-GGUF", value(args, "--alias"))
        assertEquals("/run/user/1000/omdroid-llama.sock", value(args, "--host"))
        assertFalse("--port" in args, "$args")
        assertEquals("8192", value(args, "-c"))
        assertEquals("4", value(args, "-ub"))
        assertEquals("1", value(args, "-np"))
        assertEquals("0", value(args, "-cram"))
        assertEquals("off", value(args, "-fit"))
        assertEquals("off", value(args, "-rea"))
        assertEquals("4", value(args, "-t"))
        assertTrue("--no-warmup" in args)
        assertTrue("--no-webui" in args)
        assertNull(value(args, "-C"))
    }

    @Test
    fun `launches llama-server on the runtime unix socket and never on a port`() {
        val spec = LlamaServerLaunch.build(LlamaCppFixtures.entry(), 41_234, ThreadPlan(4))
        val host = value(spec.args, "--host")
        // The socket lives in the guest session runtime dir, which is wiped before every session.
        assertEquals(LlamaServerLaunch.UNIX_SOCKET_PATH, host)
        assertTrue(host!!.startsWith("/run/user/1000/"), host)
        assertTrue(host.endsWith(".sock"), host)
        assertFalse(spec.args.any { it == "--port" || it == "41234" }, "${spec.args}")
        // The launch file still records the fallback port so a desktop guest can start TCP explicitly.
        assertEquals(41_234, spec.port)
    }

    @Test
    fun `exports the pager environment from the catalogue`() {
        val env = LlamaServerLaunch.build(LlamaCppFixtures.entry(), 41_234, ThreadPlan(4)).env
        assertEquals(
            linkedMapOf(
                "GGML_MOE_PAGER" to "1",
                "GGML_MOE_POOL" to "64",
                "GGML_MOE_BIAS" to "0.005",
                "GGML_MOE_READERS" to "4",
                "GGML_MOE_OVERLAP" to "1",
            ),
            env,
        )
        val plain =
            LlamaServerLaunch.build(
                LlamaCppFixtures.entry(pager = MoePagerSpec(pool = 24, bias = 0.0001, readers = 2)),
                41_234,
                ThreadPlan(4),
            ).env
        assertEquals("0.0001", plain["GGML_MOE_BIAS"])
        assertEquals("24", plain["GGML_MOE_POOL"])
        assertFalse("GGML_MOE_OVERLAP" in plain)
    }

    @Test
    fun `pins threads to the fast cores on a mixed-core phone`() {
        // Two big cores (6, 7) and six little ones, like the 7.4 GB phone smolmaxxing measured on.
        val plan = LlamaThreadPlan.decide(listOf(250, 250, 250, 250, 250, 250, 1024, 1024), 8, docked = false)
        assertEquals(ThreadPlan(threads = 2, cpuMask = "0xc0"), plan)
        val args = LlamaServerLaunch.build(LlamaCppFixtures.entry(), 41_234, plan).args
        assertEquals("0xc0", value(args, "-C"))
        assertEquals("1", value(args, "--cpu-strict"))
        assertEquals("2", value(args, "-t"))
    }

    @Test
    fun `uses four threads handheld and six docked when every core is fast`() {
        // An all-big eight-core SoC: two prime cores at 1024, six performance cores near 850.
        val capacities = listOf(850, 850, 850, 850, 850, 850, 1024, 1024)
        assertEquals(ThreadPlan(threads = 4), LlamaThreadPlan.decide(capacities, 8, docked = false))
        assertEquals(ThreadPlan(threads = 6), LlamaThreadPlan.decide(capacities, 8, docked = true))
        // Unreadable capacities fall back to the core count, two cores left free.
        assertEquals(ThreadPlan(threads = 4), LlamaThreadPlan.decide(List(8) { null }, 8, docked = false))
        assertEquals(ThreadPlan(threads = 2), LlamaThreadPlan.decide(emptyList(), 4, docked = true))
        assertEquals(ThreadPlan(threads = 1), LlamaThreadPlan.decide(emptyList(), 2, docked = false))
    }

    @Test
    fun `refuses to build a launch for a TensorFold entry or an unusable port`() {
        assertThrows(IllegalArgumentException::class.java) {
            LlamaServerLaunch.build(LlamaCppFixtures.tensorFoldEntry(), 41_234, ThreadPlan(4))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LlamaServerLaunch.build(LlamaCppFixtures.entry(), 80, ThreadPlan(4))
        }
    }

    @Test
    fun `renders the launch file the guest script is tested against`() {
        val spec = LlamaServerLaunch.build(LlamaCppFixtures.entry(), 41_234, ThreadPlan(4))
        assertEquals(LlamaCppFixtures.goldenEngineFile.readText(), AiEngineFile.render(spec))
    }

    @Test
    fun `refuses to render an argument or value that would break the line format`() {
        val spec = LlamaServerLaunch.build(LlamaCppFixtures.entry(), 41_234, ThreadPlan(4))
        assertThrows(IllegalArgumentException::class.java) { AiEngineFile.render(spec.copy(args = spec.args + "a\nb")) }
        assertThrows(IllegalArgumentException::class.java) { AiEngineFile.render(spec.copy(env = mapOf("PATH" to "/x"))) }
        assertThrows(IllegalArgumentException::class.java) { AiEngineFile.render(spec.copy(env = mapOf("GGML_MOE_POOL" to "6\r4"))) }
    }

    @Test
    fun `writes, reads back and clears the launch file`(
        @TempDir rootfs: File,
    ) {
        val file = AiEngineFile(rootfs)
        assertNull(file.readPort())
        assertTrue(file.clear())
        file.write(LlamaServerLaunch.build(LlamaCppFixtures.entry(), 41_234, ThreadPlan(4)))
        assertEquals(41_234, file.readPort())
        assertEquals(LlamaCppFixtures.goldenEngineFile.readText(), File(rootfs, AiEngineFile.PATH).readText())
        assertTrue(file.clear())
        assertFalse(File(rootfs, AiEngineFile.PATH).exists())
        assertNull(file.readPort())
        assertNull(AiEngineFile.parsePort("backend=tensorfold\nport=8080\n"))
    }
}
