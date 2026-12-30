package com.phoshdroid.app

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WebLinkTest {
    private var now = 10L
    private val inbox = WebLinkInbox { now }
    private val link = "https://example.org:8080/a%2Fb?q=x%20y&z=%26#part"
    private val session = Any()

    @Test fun `web links preserve escaping query order and fragment`() {
        for (url in listOf(link, "http://localhost/", "https://[::1]:444/ok",
            "https://xn--bcher-kva.example/hello", "https://example.org/猫?a=1&a=2")) {
            assertEquals(url, WebLink.parse(url).toString())
        }
        assertEquals(link, WebLink.parse("HTTPS" + link.drop(5)).toString())
    }

    @Test fun `reject dangerous schemes ambiguous authorities and malformed addresses`() {
        for (bad in listOf(null, "", "https:///host", "https:example.org", "//example.org",
            "file:///etc/passwd", "content://example.org/x", "intent://example.org", "javascript:alert(1)",
            "https://user:secret@example.org/", "https://@example.org", "https://one\\@two/",
            "https://one%2ftwo/", "http://example.org:0", "https://example.org:99999",
            "https://example.org:", "$link\n", " $link", "$link $link", "https://host/\u202efile",
            "https://example.org/?a=%", "$link\u0000")) {
            assertNull(WebLink.parse(bad), bad)
            assertNull(inbox.request(bad.orEmpty()))
        }
    }

    @Test fun `size limit counts UTF8 bytes`() {
        val full = link.padEnd(WebLink.MAX_BYTES, 'x')
        assertNotNull(WebLink.parse(full))
        assertNull(WebLink.parse(full + "x"))
        assertNull(WebLink.parse(full.dropLast(1) + "猫"))
    }

    @Test fun `a confirmed tap waits for the correct handover and the same live session`() {
        val ticket = checkNotNull(inbox.request(link))
        assertNotEquals(link, ticket)
        assertNull(inbox.take(session))
        assertFalse(inbox.publish("bogus") { error("forged token") })
        assertTrue(inbox.publish(ticket) { session })
        assertFalse(inbox.publish(ticket) { error("duplicate handover") })
        assertNull(inbox.take(Any()))
        assertEquals(link, inbox.take(session))
        assertNull(inbox.take(session))
    }

    @Test fun `a second tap cannot overwrite a pending or published address`() {
        val first = checkNotNull(inbox.request(link))
        assertNull(inbox.request("https://second.example/"))
        assertTrue(inbox.publish(first) { session })
        assertNull(inbox.request("https://third.example/"))
        assertEquals(link, inbox.take(session))
        assertNotNull(inbox.request(link))
    }

    @Test fun `failed launch cancellation and disabling invalidate the handover`() {
        val ticket = checkNotNull(inbox.request(link))
        assertFalse(inbox.publish(ticket) { null })
        assertNull(inbox.take(session))
        val second = checkNotNull(inbox.request(link))
        inbox.cancel(second)
        assertFalse(inbox.publish(second) { session })
        val third = checkNotNull(inbox.request(link))
        inbox.cancel(second)
        assertTrue(inbox.publish(third) { session })
        inbox.clear()
        assertNull(inbox.take(session))
    }

    @Test fun `expired boot and expired delivery cannot open links on later launches`() {
        val ticket = checkNotNull(inbox.request(link))
        now += WebLinkInbox.BOOT_MS
        assertFalse(inbox.publish(ticket) { session })
        val second = checkNotNull(inbox.request(link))
        assertTrue(inbox.publish(second) { session })
        assertFalse(inbox.expireDelivery())
        now += WebLinkInbox.DELIVERY_MS
        assertNull(inbox.take(session))
        assertTrue(inbox.expireDelivery())
        assertFalse(inbox.expireDelivery())
        assertNotNull(inbox.request(link))
    }
}
