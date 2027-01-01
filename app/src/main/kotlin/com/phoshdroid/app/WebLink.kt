package com.phoshdroid.app

import java.net.URI
import java.util.UUID

/** The only data accepted in either direction. Never decode the path, query or fragment. */
internal object WebLink {
    const val MAX_BYTES = 8192

    fun parse(text: String?): URI? {
        if (text == null || text.length !in 1..MAX_BYTES || text.toByteArray().size > MAX_BYTES ||
            text.any { it.isISOControl() || it.isWhitespace() || it == '\\' ||
                it.category == CharCategory.FORMAT }) return null
        val url = runCatching { URI(text) }.getOrNull() ?: return null
        val scheme = url.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        if (url.host.isNullOrEmpty() || url.rawUserInfo != null || url.port !in -1..65535 ||
            url.port == 0 || url.rawAuthority.endsWith(':') || '%' in url.rawAuthority) return null
        return URI(scheme + text.substring(text.indexOf(':')))
    }
}

/** One confirmed link may wait for extraction. Only its random ticket travels through
 * the exported launcher. A failed launch cannot replay on an unrelated desktop tap. */
internal class WebLinkInbox(private val clock: () -> Long) {
    private var ticket: String? = null
    private var session: Any? = null
    private var link: String? = null
    private var expires = 0L

    @Synchronized fun request(url: String): String? {
        if (link != null && clock() < expires) return null
        link = WebLink.parse(url)?.toString() ?: return null
        expires = clock() + BOOT_MS
        return UUID.randomUUID().toString().also { ticket = it }
    }

    @Synchronized fun publish(token: String, wake: () -> Any?): Boolean {
        if (ticket != token || clock() >= expires) return false
        ticket = null
        expires = clock() + DELIVERY_MS
        session = wake()
        if (session != null) return true
        clear()
        return false
    }

    @Synchronized fun take(source: Any): String? {
        if (ticket != null || source !== session || clock() >= expires) return null
        return link.also { clear() }
    }

    @Synchronized fun expireDelivery(): Boolean {
        if (ticket != null || link == null || clock() < expires) return false
        clear()
        return true
    }

    @Synchronized fun cancel(token: String) {
        if (ticket == token) clear()
    }

    @Synchronized fun clear() {
        ticket = null
        link = null
        session = null
        expires = 0L
    }

    companion object {
        const val BOOT_MS = 300_000L
        const val DELIVERY_MS = 30_000L
    }
}
