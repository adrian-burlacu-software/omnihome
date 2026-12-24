package com.phoshdroid.app.ai

import com.phoshdroid.app.launch.GuestOverlaySource
import java.io.InputStream

/**
 * Pin the small chat bundle while the verified overlay is locked for sync. A later
 * download, a guest write or a different listener on 8081 cannot supply bridge code.
 */
internal class AgentChatPage(source: GuestOverlaySource) {
    private val index = source.open("$ROOT/index.html").bufferedReader().use { it.readText() }
    private val resources =
        source.manifest().map { it.path }.filter { it.startsWith("$ROOT/assets/") }.associate {
            it.removePrefix(ROOT) to source.open(it).use { stream -> stream.readBytes() }
        }

    fun document(token: String): InputStream {
        require(token.matches(Regex("[0-9a-f]{64}")))
        val meta = """<meta name="omdroid-runs-v1" content="$token">"""
        return index.replaceFirst("<head>", "<head>$meta").byteInputStream()
    }

    fun asset(path: String): InputStream? = resources[path]?.inputStream()

    companion object {
        private const val ROOT = "etc/phoshdroid/ai/web"
        val headers = mapOf(
            "Cache-Control" to "no-store",
            "Content-Security-Policy" to "default-src 'self'; frame-src 'none'; object-src 'none'; " +
                "base-uri 'none'; form-action 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'",
        )
    }
}
