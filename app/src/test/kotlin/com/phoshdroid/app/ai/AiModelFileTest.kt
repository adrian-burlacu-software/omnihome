package com.phoshdroid.app.ai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class AiModelFileTest {
    @TempDir
    lateinit var rootfs: File

    @Test
    fun `writes the model directory name into home omarchy config omdroid ai-model`() {
        val file = AiModelFile(rootfs)

        file.write("Qwen3.5-9B-MLX-4bit")

        val onDisk = File(rootfs, "home/omarchy/.config/omdroid/ai-model")
        assertEquals("Qwen3.5-9B-MLX-4bit\n", onDisk.readText())
        assertEquals("Qwen3.5-9B-MLX-4bit", file.read())
        assertFalse(File(onDisk.parentFile, "ai-model.tmp").exists())
    }

    @Test
    fun `returns null when ai-model is missing or blank`() {
        val file = AiModelFile(rootfs)
        assertNull(file.read())

        val onDisk = File(rootfs, AiModelFile.PATH)
        onDisk.parentFile!!.mkdirs()
        onDisk.writeText("   \n\n")
        assertNull(file.read())
    }

    @Test
    fun `overwrites an existing selection cleanly`() {
        val file = AiModelFile(rootfs)

        file.write("Qwen3.5-2B-MLX-4bit")
        file.write("Qwen3.5-9B-MLX-4bit")

        assertEquals("Qwen3.5-9B-MLX-4bit", file.read())
        assertEquals("Qwen3.5-9B-MLX-4bit\n", File(rootfs, AiModelFile.PATH).readText())
    }

    @Test
    fun `rejects invalid or path-escaping model directory names`() {
        val file = AiModelFile(rootfs)

        for (bad in listOf("", "   ", ".", "..", "../models", "dir/model", "a\nb")) {
            assertThrows(IllegalArgumentException::class.java, { file.write(bad) }, "input='$bad'")
        }
        assertFalse(File(rootfs, AiModelFile.PATH).exists())
    }
}
