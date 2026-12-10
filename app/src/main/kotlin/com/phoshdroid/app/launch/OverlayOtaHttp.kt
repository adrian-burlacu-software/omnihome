package com.phoshdroid.app.launch

import com.phoshdroid.app.launch.OverlayOtaException.Reason
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Reads the three release assets over HTTPS from a GitHub Release. HTTPS only: the signature, not the
 * transport, is the trust, but a cleartext fetch would still hand a network attacker a free denial of
 * service and the right to see which build asks. An asset that is not there (404/410) is
 * [Reason.NOT_PUBLISHED]; any other failure is [Reason.NETWORK]. GitHub answers a release-asset URL with a
 * redirect to its object store; `HttpURLConnection` follows it only while it stays on HTTPS.
 */
class HttpOverlayFetcher(
    private val baseUrl: String,
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 30_000,
) : OverlayFetcher {
    init {
        require(baseUrl.startsWith("https://") && baseUrl.endsWith("/")) { "The overlay release URL must be an https directory" }
    }

    override fun open(name: String, maxBytes: Long): InputStream {
        require(name.matches(NAME)) { "Invalid release asset name: $name" }
        val connection = try {
            URL(baseUrl + name).openConnection() as HttpURLConnection
        } catch (e: IOException) {
            throw OverlayOtaException(Reason.NETWORK, e.message ?: "cannot open $name", e)
        }
        connection.connectTimeout = connectTimeoutMs
        connection.readTimeout = readTimeoutMs
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", "Omdroid-overlay-ota")
        try {
            val code = connection.responseCode
            if (code == 404 || code == 410) throw OverlayOtaException(Reason.NOT_PUBLISHED, "$name: HTTP $code")
            if (code !in 200..299) throw OverlayOtaException(Reason.NETWORK, "$name: HTTP $code")
            val length = connection.contentLengthLong
            if (length > maxBytes) throw OverlayOtaException(Reason.BAD_DOWNLOAD, "$name is $length bytes, more than the $maxBytes allowed")
            return object : FilterInputStream(connection.inputStream) {
                override fun close() {
                    try {
                        super.close()
                    } finally {
                        connection.disconnect()
                    }
                }
            }
        } catch (e: OverlayOtaException) {
            connection.disconnect()
            throw e
        } catch (e: IOException) {
            connection.disconnect()
            throw OverlayOtaException(Reason.NETWORK, e.message ?: "cannot read $name", e)
        }
    }

    private companion object {
        val NAME = Regex("[A-Za-z0-9][A-Za-z0-9._+-]{0,127}")
    }
}
