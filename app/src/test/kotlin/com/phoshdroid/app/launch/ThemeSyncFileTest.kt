package com.phoshdroid.app.launch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.File

class ThemeSyncFileTest {
    @Test
    fun `slug normalization accepts display names and rejects traversal or shell characters`() {
        assertEquals("tokyo-night", ThemeSyncFile.normalizeSlug("Tokyo Night"))
        assertEquals("matte-black", ThemeSyncFile.normalizeSlug("  matte-black \n"))
        assertEquals("catppuccin-latte", ThemeSyncFile.normalizeSlug("Catppuccin   Latte"))
        assertEquals("retro-82", ThemeSyncFile.normalizeSlug("Retro 82"))

        for (bad in listOf("", " ", "../etc", "a/b", ".hidden", "tokyo;rm", "name$(id)", "a\\b")) {
            assertNull(ThemeSyncFile.normalizeSlug(bad), "Should reject '$bad'")
        }
    }

    @Test
    fun `write, pending tracking, applied acknowledgement and clear work atomically`(@TempDir rootfs: File) {
        val sync = ThemeSyncFile(rootfs)
        assertNull(sync.readRequested())
        assertFalse(sync.hasPendingHostRequest())

        assertTrue(sync.writeDesired("matte-black", nonce = "1001"))
        val req = requireNotNull(sync.readRequested())
        assertEquals("matte-black", req.slug)
        assertEquals("matte-black 1001", req.token)
        assertTrue(sync.hasPendingHostRequest())

        val applied = File(rootfs, ThemeSyncFile.APPLIED_PATH)
        applied.parentFile!!.mkdirs()
        applied.writeText("matte-black 1001\n")
        assertFalse(sync.hasPendingHostRequest())

        assertTrue(sync.clear())
        assertNull(sync.readRequested())
        assertFalse(sync.hasPendingHostRequest())
    }

    @Test
    fun `wallpaper staging populates empty theme dir without clobbering user backgrounds`(@TempDir rootfs: File) {
        val sync = ThemeSyncFile(rootfs)
        val staged = sync.stageWallpaperIfAbsent("starship", "2-flight14-dawn.webp") {
            ByteArrayInputStream("img-bytes".toByteArray())
        }
        assertTrue(staged)
        val target = File(rootfs, "${ThemeSyncFile.USER_BACKGROUNDS_DIR}/starship/2-flight14-dawn.webp")
        assertEquals("img-bytes", target.readText())

        // Existing user media prevents overwriting or adding duplicates.
        val second = sync.stageWallpaperIfAbsent("starship", "other.webp") {
            ByteArrayInputStream("new-bytes".toByteArray())
        }
        assertFalse(second)
        assertEquals("img-bytes", target.readText())
        assertFalse(File(target.parentFile, "other.webp").exists())
    }

    @Test
    fun `bidirectional sync pushes Home theme on first upgrade then pulls guest switches without looping`() {
        // First sync after upgrade (Fold has matte-black in Home, guest still on tokyo-night): Home wins.
        assertEquals(
            ThemeSyncDecision.PushToDesktop("matte-black"),
            ThemeSyncPolicy.decideOnHomeResume(
                syncEnabled = true,
                homeSlug = "matte-black",
                lastSyncedSlug = null,
                guestCurrentSlug = "tokyo-night",
                hasPendingHostRequest = false,
            ),
        )

        // Already matching on first sync: no extra push.
        assertEquals(
            ThemeSyncDecision.NoOp,
            ThemeSyncPolicy.decideOnHomeResume(
                syncEnabled = true,
                homeSlug = "tokyo-night",
                lastSyncedSlug = null,
                guestCurrentSlug = "tokyo-night",
                hasPendingHostRequest = false,
            ),
        )

        // After sync, user switches theme inside Omarchy Desktop to starship -> Home pulls starship.
        assertEquals(
            ThemeSyncDecision.PullFromDesktop("starship"),
            ThemeSyncPolicy.decideOnHomeResume(
                syncEnabled = true,
                homeSlug = "matte-black",
                lastSyncedSlug = "matte-black",
                guestCurrentSlug = "starship",
                hasPendingHostRequest = false,
            ),
        )

        // While a host request is still pending (Desktop not started yet), never pull the old guest theme back!
        assertEquals(
            ThemeSyncDecision.NoOp,
            ThemeSyncPolicy.decideOnHomeResume(
                syncEnabled = true,
                homeSlug = "kanagawa",
                lastSyncedSlug = "kanagawa",
                guestCurrentSlug = "starship",
                hasPendingHostRequest = true,
            ),
        )

        // Home changed while guest stayed at lastSynced (e.g., interrupted push): push Home's choice.
        assertEquals(
            ThemeSyncDecision.PushToDesktop("lumon"),
            ThemeSyncPolicy.decideOnHomeResume(
                syncEnabled = true,
                homeSlug = "lumon",
                lastSyncedSlug = "matte-black",
                guestCurrentSlug = "matte-black",
                hasPendingHostRequest = false,
            ),
        )

        // Disabled sync always stays NoOp.
        assertEquals(
            ThemeSyncDecision.NoOp,
            ThemeSyncPolicy.decideOnHomeResume(
                syncEnabled = false,
                homeSlug = "matte-black",
                lastSyncedSlug = "matte-black",
                guestCurrentSlug = "starship",
                hasPendingHostRequest = false,
            ),
        )
    }
}
