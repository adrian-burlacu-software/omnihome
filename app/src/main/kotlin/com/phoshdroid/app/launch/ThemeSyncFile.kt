package com.phoshdroid.app.launch

import java.io.File
import java.io.InputStream

/** A host-to-guest theme request read from `<rootfs>/home/omarchy/.config/omdroid/theme`. */
data class ThemeSyncRequest(
    val slug: String,
    val token: String,
)

/** Action to take when Omdroid Home resumes with desktop theme sync enabled. */
sealed interface ThemeSyncDecision {
    data object NoOp : ThemeSyncDecision
    data class PushToDesktop(val slug: String) : ThemeSyncDecision
    data class PullFromDesktop(val slug: String) : ThemeSyncDecision
}

/**
 * Pure bidirectional reconciliation between Omdroid Home and Omarchy Desktop themes.
 *
 * - First run after enabling sync (no [lastSyncedSlug] recorded yet): Home pushes its
 *   saved theme to Desktop so an existing Home preference is never overwritten by the
 *   guest's untouched default.
 * - After both sides are synced: if the guest changed its theme while no host request is
 *   pending, Home follows the guest's choice.
 * - Whenever the user picks a theme in Home Settings, Home writes a fresh request token
 *   and updates [lastSyncedSlug].
 */
object ThemeSyncPolicy {
    fun decideOnHomeResume(
        syncEnabled: Boolean,
        homeSlug: String,
        lastSyncedSlug: String?,
        guestCurrentSlug: String?,
        hasPendingHostRequest: Boolean,
    ): ThemeSyncDecision {
        if (!syncEnabled) return ThemeSyncDecision.NoOp
        val normalizedHome = ThemeSyncFile.normalizeSlug(homeSlug) ?: return ThemeSyncDecision.NoOp
        val normalizedLast = ThemeSyncFile.normalizeSlug(lastSyncedSlug)
        val normalizedGuest = ThemeSyncFile.normalizeSlug(guestCurrentSlug)
        if (normalizedLast == null) {
            return if (normalizedGuest == normalizedHome) {
                ThemeSyncDecision.NoOp
            } else {
                ThemeSyncDecision.PushToDesktop(normalizedHome)
            }
        }
        if (hasPendingHostRequest) return ThemeSyncDecision.NoOp
        if (normalizedGuest == null) {
            return if (normalizedHome != normalizedLast) {
                ThemeSyncDecision.PushToDesktop(normalizedHome)
            } else {
                ThemeSyncDecision.NoOp
            }
        }
        if (normalizedGuest == normalizedHome) return ThemeSyncDecision.NoOp
        if (normalizedGuest != normalizedLast) {
            return ThemeSyncDecision.PullFromDesktop(normalizedGuest)
        }
        if (normalizedHome != normalizedLast) {
            return ThemeSyncDecision.PushToDesktop(normalizedHome)
        }
        return ThemeSyncDecision.NoOp
    }
}

/**
 * Host side of Home <-> Omarchy Desktop theme synchronization.
 *
 * Mirrors [UiModeFile] and [UiScaleFile]: atomic temp-file writes into
 * `<rootfs>/home/omarchy/.config/omdroid/theme`, read by
 * `/etc/phoshdroid/complete/omdroid-theme-sync.sh` at session start (headless)
 * and by `omarchy-watch.py` live during a running desktop session.
 */
class ThemeSyncFile(
    private val rootfsDir: File,
) {
    fun readRequested(): ThemeSyncRequest? {
        val raw =
            try {
                val file = File(rootfsDir, REQUEST_PATH)
                if (file.isFile) file.readText().trim() else null
            } catch (_: Exception) {
                null
            } ?: return null
        if (raw.isEmpty()) return null
        val slug = normalizeSlug(raw.substringBefore(' ')) ?: return null
        return ThemeSyncRequest(slug = slug, token = raw)
    }

    fun readAppliedToken(): String? =
        try {
            val file = File(rootfsDir, APPLIED_PATH)
            if (file.isFile) file.readText().trim().takeIf { it.isNotEmpty() } else null
        } catch (_: Exception) {
            null
        }

    fun hasPendingHostRequest(): Boolean {
        val req = readRequested() ?: return false
        return req.token != readAppliedToken()
    }

    fun readGuestCurrentSlug(): String? =
        try {
            val file = File(rootfsDir, GUEST_CURRENT_PATH)
            if (file.isFile) normalizeSlug(file.readText()) else null
        } catch (_: Exception) {
            null
        }

    /**
     * Requests the guest desktop to switch to [slug]. Writes atomically with a unique
     * [nonce] so selecting a theme in Home applies even if the guest switched away
     * earlier, while never re-applying once the guest records [APPLIED_PATH].
     */
    fun writeDesired(
        slug: String,
        nonce: String = System.currentTimeMillis().toString(),
    ): Boolean {
        val clean = normalizeSlug(slug) ?: return false
        val safeNonce = nonce.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
        val payload = if (safeNonce.isNotEmpty()) "$clean $safeNonce\n" else "$clean\n"
        val file = File(rootfsDir, REQUEST_PATH)
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(payload)
        if (!tmp.renameTo(file)) {
            file.writeText(payload)
            tmp.delete()
        }
        return true
    }

    /** Removes the host theme request when the user turns desktop theme sync off. */
    fun clear(): Boolean {
        val file = File(rootfsDir, REQUEST_PATH)
        return !file.exists() || file.delete()
    }

    /**
     * Copies a bundled Home theme wallpaper into `<rootfs>/home/omarchy/.config/omarchy/backgrounds/<slug>/`
     * only when that directory does not already hold any background media, so user wallpapers are preserved
     * and `omarchy-theme-set` picks up the exact matching Omarchy wallpaper for every theme.
     */
    fun stageWallpaperIfAbsent(
        slug: String,
        fileName: String,
        openSource: () -> InputStream,
    ): Boolean {
        val cleanSlug = normalizeSlug(slug) ?: return false
        val cleanName = fileName.substringAfterLast('/')
        if (cleanName.isEmpty() || cleanName == "." || cleanName == ".." || '/' in cleanName || '\\' in cleanName) {
            return false
        }
        val dir = File(rootfsDir, "$USER_BACKGROUNDS_DIR/$cleanSlug")
        val existing = dir.listFiles()?.any { it.isFile && hasMediaExtension(it.name) } == true
        if (existing) return false
        dir.mkdirs()
        val target = File(dir, cleanName)
        val tmp = File(dir, ".$cleanName.tmp")
        return try {
            openSource().use { input ->
                tmp.outputStream().use { output -> input.copyTo(output) }
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            true
        } catch (_: Exception) {
            tmp.delete()
            false
        }
    }

    companion object {
        const val REQUEST_PATH = "home/omarchy/.config/omdroid/theme"
        const val APPLIED_PATH = "home/omarchy/.local/state/omdroid/theme-synced"
        const val GUEST_CURRENT_PATH = "home/omarchy/.local/state/omarchy/current/theme.name"
        const val USER_BACKGROUNDS_DIR = "home/omarchy/.config/omarchy/backgrounds"

        private val SLUG_RE = Regex("^[a-z0-9]+(?:-[a-z0-9]+)*$")
        private val MEDIA_EXTENSIONS = setOf("webp", "jpg", "jpeg", "png", "gif", "bmp", "mp4", "m4v", "mov", "webm", "mkv", "avi")

        fun normalizeSlug(raw: String?): String? {
            if (raw == null) return null
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || '/' in trimmed || '\\' in trimmed || trimmed.startsWith('.')) return null
            val slug = trimmed.lowercase().replace(Regex("\\s+"), "-")
            return slug.takeIf { SLUG_RE.matches(it) }
        }

        private fun hasMediaExtension(name: String): Boolean =
            name.substringAfterLast('.', "").lowercase() in MEDIA_EXTENSIONS
    }
}
