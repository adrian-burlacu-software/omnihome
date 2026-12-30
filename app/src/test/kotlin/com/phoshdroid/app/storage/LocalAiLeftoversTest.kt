package com.phoshdroid.app.storage

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class LocalAiLeftoversTest {
    @TempDir
    lateinit var filesDir: File

    @Test
    fun `removes read-only models and keeps the chats`() {
        val model = File(filesDir, "models/agent/qwen/model.gguf")
        model.parentFile.mkdirs()
        model.writeText("weights")
        File(filesDir, "models/.agent-models-migrated").writeText("1")
        val chat = File(filesDir, "agent-state/chats/one.json")
        chat.parentFile.mkdirs()
        chat.writeText("{}")
        model.setWritable(false)
        listOf("models/agent/qwen", "models/agent", "models").forEach { File(filesDir, it).setWritable(false) }

        LocalAiLeftovers.remove(filesDir)

        assertFalse(File(filesDir, "models").exists())
        assertTrue(chat.isFile)
    }

    @Test
    fun `nothing to do without models`() {
        LocalAiLeftovers.remove(filesDir)
        assertFalse(File(filesDir, "models").exists())
    }
}
