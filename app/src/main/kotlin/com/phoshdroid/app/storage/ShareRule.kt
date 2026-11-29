package com.phoshdroid.app.storage

/**
 * When the guest gets Android storage mounted at `~/Phone` (contract section 10).
 *
 * Three stored modes:
 *  - [ON]:   always share. The default.
 *  - [AUTO]: share while the app holds all-files access, stay off otherwise.
 *  - [OFF]:  never share.
 *
 * ON is the default so a fresh install shares Android storage out of the box once the installer
 * grants `MANAGE_EXTERNAL_STORAGE` (or the user grants it in Settings). Without the grant, the
 * manifest's `READ_EXTERNAL_STORAGE` is ignored from Android 13 at targetSdk 35 and no
 * `READ_MEDIA_*` is declared, so `/sdcard` is still bound but the guest gets only the app's own
 * directories plus the `Android/data` and `Android/obb` entries, which do not open, and Settings
 * reports that all-files access is missing. An earlier install that explicitly stored [AUTO] or
 * [OFF] keeps its choice; only an absent or unknown value becomes [ON].
 */
object ShareRule {
    const val AUTO = "auto"
    const val ON = "on"
    const val OFF = "off"

    /** The tri-state preference key. */
    const val KEY = "bind_sdcard_mode"

    /** The boolean switch older builds wrote; read once and folded into [KEY]. */
    const val LEGACY_KEY = "bind_sdcard"

    fun normalise(stored: String?): String =
        when (stored) {
            AUTO, OFF -> stored
            else -> ON
        }

    /** The effective answer for one session: does the guest get `/sdcard` at `~/Phone`? */
    fun resolve(
        mode: String?,
        allFilesGranted: Boolean,
    ): Boolean =
        when (normalise(mode)) {
            ON -> true
            OFF -> false
            else -> allFilesGranted
        }

    /** An install that used the old boolean switch keeps its choice as an explicit mode. */
    fun fromLegacy(legacy: Boolean?): String? =
        when (legacy) {
            true -> ON
            false -> OFF
            null -> null
        }

    /** The stored mode, with an old boolean switch folded in when the tri-state is absent. */
    fun modeFor(
        storedMode: String?,
        legacy: Boolean?,
    ): String = normalise(storedMode ?: fromLegacy(legacy))
}
