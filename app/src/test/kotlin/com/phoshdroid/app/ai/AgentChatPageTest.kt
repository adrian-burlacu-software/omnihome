package com.phoshdroid.app.ai

import com.phoshdroid.app.AgentRunToken
import com.phoshdroid.app.proot.RootBrokerAuth
import com.phoshdroid.app.launch.GuestOverlay
import com.phoshdroid.app.launch.GuestOverlaySource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class AgentChatPageTest {
    @Test
    fun `reopening the signed chat keeps its assets and uses a separate session key`(@TempDir runtime: File) {
        val root = "etc/phoshdroid/ai/web"
        val files = mutableMapOf(
            "$root/index.html" to "<html><head></head></html>",
            "$root/assets/client.js" to "original",
            "etc/phoshdroid/ai/models.json" to "private",
        )
        val page = AgentChatPage(object : GuestOverlaySource {
            override val origin = "fixture"
            override fun manifest() = files.map { GuestOverlay.Entry(it.key, it.value.length.toLong(), "") }
            override fun open(path: String) = files.getValue(path).byteInputStream()
        })
        val key = AgentRunToken.writeFresh(runtime)
        val broker = RootBrokerAuth.writeFreshToken(runtime)
        assertNotEquals(key, broker)
        assertEquals(key, File(runtime, "omdroid-run.token").readText().trim())
        AgentRunToken.clear(runtime)
        files.clear()
        val html = page.document(key).bufferedReader().readText()
        assertTrue(html.contains("""name="omdroid-runs-v1" content="$key""""))
        assertFalse(html.contains(broker))
        assertEquals("original", page.asset("/assets/client.js")?.bufferedReader()?.readText())
        assertNull(page.asset("/assets/../../models.json"))
        assertTrue(AgentChatPage.headers.getValue("Content-Security-Policy").contains("frame-src 'none'"))
        assertNotEquals(key, AgentRunToken.writeFresh(runtime))
    }
}
