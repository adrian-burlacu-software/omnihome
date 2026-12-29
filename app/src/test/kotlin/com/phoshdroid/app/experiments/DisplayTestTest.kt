package com.phoshdroid.app.experiments

import com.phoshdroid.app.BuildConfig
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DisplayTestTest {
    // A Unix socket path holds at most 107 characters. 0.3.6 shipped a 110-character one and the
    // test could not listen at all; allow a two-digit Android user id.
    @Test fun `the app's socket path fits a Unix socket`() {
        val path = "/data/user/99/${BuildConfig.APPLICATION_ID}/files/usr/tmp/omarchy-runtime/${DisplayTest.SOCKET_NAME}"
        assertTrue(path.length <= 107, "${path.length} characters: $path")
    }
}
