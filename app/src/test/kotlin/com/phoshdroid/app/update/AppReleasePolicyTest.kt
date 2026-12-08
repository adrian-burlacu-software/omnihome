package com.phoshdroid.app.update

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class AppReleasePolicyTest {
    private fun asset(name: String) = ReleaseAsset(name, "https://example.invalid/$name", 1000)

    private fun release(
        tag: String,
        vararg names: String,
        pre: Boolean = false,
        draft: Boolean = false,
    ) = AppRelease(tag, draft, pre, names.flatMap { listOf(asset(it), asset("$it.sha256")) })

    private val releases =
        listOf(
            release("v0.2.0", "omnihome-0.2.0-40.apk", "omnihome-agent-0.2.0-44.apk", pre = true),
            release("v0.1.1", "omnihome-0.1.1-39.apk"),
            release("v0.3.0", "omnihome-0.3.0-50.apk", draft = true),
        )

    @Test
    fun `the newest higher versionCode of the same flavor wins`() {
        val c = AppReleasePolicy.choose(releases, "omnihome", 38, includePrereleases = true)!!
        assertEquals(40, c.versionCode)
        assertEquals("0.2.0", c.versionName)
        assertEquals("omnihome-0.2.0-40.apk.sha256", c.checksum.name)
    }

    @Test
    fun `pre-releases only when allowed, drafts never`() {
        assertEquals(39, AppReleasePolicy.choose(releases, "omnihome", 38, includePrereleases = false)!!.versionCode)
    }

    @Test
    fun `no downgrade, no reinstall, no other flavor`() {
        assertNull(AppReleasePolicy.choose(releases, "omnihome", 40, includePrereleases = true))
        assertEquals(44, AppReleasePolicy.choose(releases, "omnihome-agent", 41, includePrereleases = true)!!.versionCode)
    }

    @Test
    fun `an APK without a checksum file is not offered`() {
        val bare = listOf(AppRelease("v1", false, false, listOf(asset("omnihome-1.0.0-90.apk"))))
        assertNull(AppReleasePolicy.choose(bare, "omnihome", 1, includePrereleases = true))
    }

    @Test
    fun `checksum files are read like sha256sum output`() {
        val hex = "a".repeat(64)
        assertEquals(hex, AppReleasePolicy.parseChecksum("$hex  omnihome-0.2.0-40.apk\n"))
        assertNull(AppReleasePolicy.parseChecksum("not a checksum"))
    }

    @Test
    fun `mailbox requests are parsed strictly and expire`() {
        assertEquals(AppUpdateMailbox.Action.INSTALL, AppUpdateMailbox.parse("install 1000", 1010))
        assertNull(AppUpdateMailbox.parse("install 1000", 2000))
        assertNull(AppUpdateMailbox.parse("install https://evil 1000", 1000))
        assertNull(AppUpdateMailbox.parse("rm 1000", 1000))
        assertEquals("error 5 a b\n", AppUpdateMailbox.statusLine("error", "a\nb", 5))
    }
}
