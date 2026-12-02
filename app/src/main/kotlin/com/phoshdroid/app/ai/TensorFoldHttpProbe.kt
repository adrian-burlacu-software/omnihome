package com.phoshdroid.app.ai

import java.net.HttpURLConnection
import java.net.URL

/** Snapshot of one non-blocking readiness probe against the local proxy and engine ports. */
data class TensorFoldProbeResult(
    val proxyReachable: Boolean,
    val engineAnswering: Boolean,
)

/**
 * Probes the local chat proxy (`127.0.0.1:8081`) and TensorFold engine (`127.0.0.1:8080/v1/models`).
 *
 * Uses short timeouts and standard `HttpURLConnection` so polling runs safely on `Dispatchers.IO`
 * with no extra HTTP library dependency.
 */
object TensorFoldHttpProbe {
    private const val CONNECT_TIMEOUT_MS = 1_000
    private const val READ_TIMEOUT_MS = 1_500

    fun probe(
        proxyUrl: String = TensorFoldEndpoints.CHAT_UI_URL,
        engineModelsUrl: String = TensorFoldEndpoints.ENGINE_MODELS_URL,
    ): TensorFoldProbeResult {
        val proxyCode = httpGetStatus(proxyUrl)
        val proxyReachable = proxyCode != null && proxyCode in 200..399
        val engineCode = httpGetStatus(engineModelsUrl)
        val engineAnswering = engineCode == 200
        return TensorFoldProbeResult(
            proxyReachable = proxyReachable,
            engineAnswering = engineAnswering,
        )
    }

    private fun httpGetStatus(urlString: String): Int? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = false
                useCaches = false
            }
            conn.responseCode
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
