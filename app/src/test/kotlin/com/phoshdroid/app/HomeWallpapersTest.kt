package com.phoshdroid.app

import java.io.File
import java.nio.file.Files
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HomeWallpapersTest {
    @Test fun `targetDimensions caps oversized photos while preserving aspect ratio and never upscaling`() {
        assertEquals(1920 to 1080, HomeWallpapers.targetDimensions(1920, 1080, 3200))
        assertEquals(3200 to 1800, HomeWallpapers.targetDimensions(6400, 3600, 3200))
        assertEquals(1600 to 3200, HomeWallpapers.targetDimensions(3000, 6000, 3200))
        assertEquals(3200 to 1, HomeWallpapers.targetDimensions(100000, 1, 3200))
        assertEquals(1 to 1, HomeWallpapers.targetDimensions(0, -5, 3200))
    }

    @Test fun `draft staging, commit, cancel, and remove remain transactional`() {
        val dir = Files.createTempDirectory("home-wallpapers-test").toFile()
        try {
            assertFalse(HomeWallpapers.hasCommitted(dir))
            assertFalse(HomeWallpapers.hasDraft(dir))
            assertNull(HomeWallpapers.previewFile(dir, preferDraft = true))
            assertFalse(HomeWallpapers.commitDraft(dir))

            // Empty 0-byte draft must be rejected.
            HomeWallpapers.draftFile(dir).writeBytes(ByteArray(0))
            assertFalse(HomeWallpapers.hasDraft(dir))
            assertFalse(HomeWallpapers.commitDraft(dir))

            // Stage first draft and commit.
            HomeWallpapers.draftFile(dir).writeBytes(byteArrayOf(1, 2, 3, 4))
            assertTrue(HomeWallpapers.hasDraft(dir))
            assertEquals(HomeWallpapers.draftFile(dir), HomeWallpapers.previewFile(dir, preferDraft = true))
            assertNull(HomeWallpapers.previewFile(dir, preferDraft = false))

            assertTrue(HomeWallpapers.commitDraft(dir))
            assertTrue(HomeWallpapers.hasCommitted(dir))
            assertFalse(HomeWallpapers.hasDraft(dir))
            assertEquals(listOf<Byte>(1, 2, 3, 4), HomeWallpapers.committedFile(dir).readBytes().toList())

            // Stage replacement draft, preview sees draft, cancelling preserves committed photo.
            HomeWallpapers.draftFile(dir).writeBytes(byteArrayOf(9, 8, 7))
            assertEquals(HomeWallpapers.draftFile(dir), HomeWallpapers.previewFile(dir, preferDraft = true))
            assertEquals(HomeWallpapers.committedFile(dir), HomeWallpapers.previewFile(dir, preferDraft = false))
            HomeWallpapers.clearDraft(dir)
            assertFalse(HomeWallpapers.hasDraft(dir))
            assertTrue(HomeWallpapers.hasCommitted(dir))
            assertEquals(listOf<Byte>(1, 2, 3, 4), HomeWallpapers.committedFile(dir).readBytes().toList())

            // Ignore committed preview when user clicked Remove before Apply.
            assertNull(HomeWallpapers.previewFile(dir, preferDraft = false, ignoreCommitted = true))

            // Stage replacement and commit replaces committed bytes atomically.
            HomeWallpapers.draftFile(dir).writeBytes(byteArrayOf(5, 6))
            assertTrue(HomeWallpapers.commitDraft(dir))
            assertEquals(listOf<Byte>(5, 6), HomeWallpapers.committedFile(dir).readBytes().toList())

            // Remove deletes committed and draft files cleanly.
            HomeWallpapers.draftFile(dir).writeBytes(byteArrayOf(7))
            HomeWallpapers.removeCommitted(dir)
            assertFalse(HomeWallpapers.hasCommitted(dir))
            assertFalse(HomeWallpapers.hasDraft(dir))
            assertNull(HomeWallpapers.previewFile(dir, preferDraft = true))
        } finally {
            dir.deleteRecursively()
        }
    }
}
