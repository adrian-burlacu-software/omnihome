package com.phoshdroid.app.experiments

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DisplayTestTest {
    // A Unix socket path holds at most 107 characters. 0.3.6 shipped a 110-character one and the
    // test could not listen at all. The app's own path can exceed it (the TensorFold package id,
    // a secondary Android user), so the native side then binds through
    // /proc/self/fd/<dir fd>/<name>: that path, at its longest, and the desktop's must fit.
    @Test fun `the socket name fits both ways of reaching it`() {
        val viaDirFd = "/proc/self/fd/${Int.MAX_VALUE}/${DisplayTest.SOCKET_NAME}"
        val desktop = "/run/user/1000/${DisplayTest.SOCKET_NAME}"
        assertTrue(viaDirFd.length <= 107, "${viaDirFd.length} characters: $viaDirFd")
        assertTrue(desktop.length <= 107, "${desktop.length} characters: $desktop")
    }
}
