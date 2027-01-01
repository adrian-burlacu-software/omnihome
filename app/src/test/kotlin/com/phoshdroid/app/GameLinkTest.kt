package com.phoshdroid.app

import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import com.phoshdroid.window.GameLink
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GameLinkTest {
    private fun component(pkg: String, cls: String): ComponentName = mockk {
        every { packageName } returns pkg
        every { className } returns cls
    }

    private fun activity(
        pkg: String,
        uid: Int,
        enabled: Boolean = true,
        appEnabled: Boolean = true,
        exported: Boolean = true,
        category: Int = ApplicationInfo.CATEGORY_UNDEFINED,
    ): ActivityInfo {
        val app = mockk<ApplicationInfo>()
        app.packageName = pkg
        app.uid = uid
        app.enabled = appEnabled
        app.category = category
        val info = mockk<ActivityInfo>()
        info.packageName = pkg
        info.enabled = enabled
        info.exported = exported
        info.applicationInfo = app
        return info
    }

    @Test fun `accepts both default Omdroid and preview Home package identifiers`() {
        assertEquals(listOf("com.phoshdroid.app", "com.phoshdroid.home"), GameLink.HOME_PACKAGES)
        assertTrue(GameLink.isPlayerComponent(GameLink.GAMES, GameLink.PLAYER_CLASS))
        assertFalse(GameLink.isPlayerComponent(GameLink.APP, GameLink.HOST_CLASS))
        assertFalse(GameLink.isPlayerComponent(GameLink.HOME, GameLink.LIBRARY_CLASS))
    }

    @Test fun `partner verifies matching signatures, enabled state, and game category for player`() {
        val pm = mockk<PackageManager>()
        val context = mockk<Context>()
        val player = component(GameLink.GAMES, GameLink.PLAYER_CLASS)
        val homeLib = component(GameLink.HOME, GameLink.LIBRARY_CLASS)
        every { context.packageName } returns GameLink.APP
        every { context.packageManager } returns pm

        every { pm.checkSignatures(GameLink.APP, GameLink.GAMES) } returns PackageManager.SIGNATURE_MATCH
        every { pm.getActivityInfo(player, 0) } returns
            activity(GameLink.GAMES, uid = 10420, exported = true, category = ApplicationInfo.CATEGORY_GAME)
        assertEquals(10420, GameLink.partner(context, player))

        // Player must be exported and categorized as a game.
        every { pm.getActivityInfo(player, 0) } returns
            activity(GameLink.GAMES, uid = 10420, exported = false, category = ApplicationInfo.CATEGORY_GAME)
        assertNull(GameLink.partner(context, player))
        every { pm.getActivityInfo(player, 0) } returns
            activity(GameLink.GAMES, uid = 10420, exported = true, category = ApplicationInfo.CATEGORY_UNDEFINED)
        assertNull(GameLink.partner(context, player))

        // Signature mismatch or disabled component is rejected.
        every { pm.checkSignatures(GameLink.APP, GameLink.GAMES) } returns PackageManager.SIGNATURE_NO_MATCH
        every { pm.getActivityInfo(player, 0) } returns
            activity(GameLink.GAMES, uid = 10420, exported = true, category = ApplicationInfo.CATEGORY_GAME)
        assertNull(GameLink.partner(context, player))

        every { pm.checkSignatures(GameLink.APP, GameLink.HOME) } returns PackageManager.SIGNATURE_MATCH
        every { pm.getActivityInfo(homeLib, 0) } returns
            activity(GameLink.HOME, uid = 10558, enabled = false)
        assertNull(GameLink.partner(context, homeLib))

        // Missing package or SecurityException fails closed.
        every { pm.getActivityInfo(homeLib, 0) } throws PackageManager.NameNotFoundException()
        assertNull(GameLink.partner(context, homeLib))
        every { pm.getActivityInfo(homeLib, 0) } throws SecurityException("denied")
        assertNull(GameLink.partner(context, homeLib))
    }

    @Test fun `resolveLibraryPackage prefers com phoshdroid app and falls back to com phoshdroid home`() {
        assertEquals(GameLink.APP, GameLink.resolveLibraryPackage { it in setOf(GameLink.APP, GameLink.HOME) })
        assertEquals(GameLink.HOME, GameLink.resolveLibraryPackage { it == GameLink.HOME })
        assertNull(GameLink.resolveLibraryPackage { false })
    }
}
