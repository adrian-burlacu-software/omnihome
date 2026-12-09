package com.phoshdroid.app.androidapps

/** One launchable Android activity, as Omarchy's app launcher sees it. */
data class AndroidApp(
    val packageName: String,
    val activityName: String,
    val label: String,
    /** The profile's serial number: 0 for the phone's own user, others for a work profile. */
    val userSerial: Long,
    val mainUser: Boolean,
)

/**
 * Android apps inside Omarchy.
 *
 * The host writes one desktop entry per launchable Android activity into the guest's
 * `~/.local/share/applications/` (all named `omnihome-android-*.desktop`, so the host can find and
 * remove its own), with the app's icon as a PNG beside it. Omarchy's launcher lists them next to
 * the Linux apps. Choosing one runs [OPENER] in the guest, which drops `open <id> <unix-seconds>`
 * into the [MAILBOX]; the host opens the app full screen.
 *
 * The guest only ever names an id. The host maps it back through the index it exported itself, so
 * a request can open an app the launcher lists and nothing else: no component, intent or extra
 * crosses from the guest.
 */
object AndroidAppIndex {
    /** Under the Termux prefix; the guest sees it as `/tmp/omdroid-host/android-open`. */
    const val MAILBOX = "tmp/omdroid-host/android-open"
    const val SUFFIX = ".req"
    const val MAX_AGE_SECONDS = 120L

    /** A request file is read up to this many characters: enough for a sign-in link. */
    const val MAX_REQUEST_CHARS = 4096

    /** The longest link the guest may ask Android to open. */
    const val MAX_URL_CHARS = 3000

    /** Under the guest root. */
    const val APPLICATIONS = "home/omarchy/.local/share/applications"
    const val ICONS = "home/omarchy/.local/share/omnihome/android-icons"
    const val GUEST_ICONS = "/home/omarchy/.local/share/omnihome/android-icons"
    const val ENTRY_PREFIX = "omnihome-android-"
    const val ENTRY_SUFFIX = ".desktop"
    const val OPENER = "/etc/phoshdroid/complete/omnihome-android-open.sh"

    private val ID = Regex("^[a-z0-9][a-z0-9._-]{0,180}$")

    /** Stable per package, activity and profile; only characters that are safe unquoted in Exec. */
    fun id(app: AndroidApp): String {
        val base =
            app.packageName
                .lowercase()
                .replace(Regex("[^a-z0-9._-]"), "-")
                .trimStart('.', '_', '-')
                .take(120)
                .ifEmpty { "app" }
        val hash = Integer.toHexString("${app.activityName}#${app.userSerial}".hashCode()).padStart(8, '0')
        return "$base-$hash"
    }

    fun isValidId(id: String): Boolean = ID.matches(id)

    fun entryFileName(id: String): String = "$ENTRY_PREFIX$id$ENTRY_SUFFIX"

    /** The id an entry file of ours was written for, or null for any other file. */
    fun idOfEntryFile(name: String): String? =
        name
            .takeIf { it.startsWith(ENTRY_PREFIX) && it.endsWith(ENTRY_SUFFIX) }
            ?.removePrefix(ENTRY_PREFIX)
            ?.removeSuffix(ENTRY_SUFFIX)
            ?.takeIf(::isValidId)

    fun desktopEntry(
        app: AndroidApp,
        id: String,
        hasIcon: Boolean,
    ): String {
        require(isValidId(id)) { "invalid id $id" }
        val label = text(app.label).ifEmpty { text(app.packageName) }
        val name = label + marker(label, app.mainUser)
        return buildString {
            append("[Desktop Entry]\n")
            append("Type=Application\n")
            append("Name=").append(name).append('\n')
            append("GenericName=Android app\n")
            append("Comment=Android app (").append(text(app.packageName)).append(")\n")
            append("Exec=").append(OPENER).append(' ').append(id).append('\n')
            if (hasIcon) append("Icon=").append(GUEST_ICONS).append('/').append(id).append(".png\n")
            append("Terminal=false\n")
            append("Categories=Android;\n")
            append("Keywords=android;").append(text(app.packageName).replace(";", "")).append(";\n")
            append("X-Omnihome-Android=true\n")
        }
    }

    /**
     * What tells an Android app from a Linux one in Omarchy's launcher: " (Android)", or
     * " (Android, Work)" for a work-profile app. A label that already says Android needs no marker.
     */
    fun marker(
        label: String,
        mainUser: Boolean,
    ): String {
        val saysAndroid = label.contains("Android", ignoreCase = true)
        return when {
            mainUser && saysAndroid -> ""
            mainUser -> " (Android)"
            saysAndroid -> " (Work)"
            else -> " (Android, Work)"
        }
    }

    /** `open <id> <unix-seconds>` -> the id, or null for anything else, stale or malformed. */
    fun parseRequest(
        text: String?,
        nowSeconds: Long,
    ): String? = (parseCommand(text, nowSeconds) as? Request.Open)?.id

    /** What the guest may ask for. Only ids the host exported ever name an app. */
    sealed interface Request {
        /** Open the app (the drawer, or a card in recent apps). */
        data class Open(val id: String) : Request

        /** Take the app out of recent apps until it is used again (a flicked-away card). */
        data class Forget(val id: String) : Request

        /** Write the recent Android apps file now (recent apps is opening). */
        data object Recents : Request

        /** Show Android's Usage access page for Omnihome, which recent apps needs. */
        data object UsageAccess : Request

        /** Show Android's All files access page for Omnihome, which ~/Phone's media needs. */
        data object FilesAccess : Request

        /** Open a web link in Android's browser (the desktop's links, and sign-in pages). */
        data class OpenUrl(val url: String) : Request
    }

    private val URL = Regex("^https?://[^\\s\\p{Cntrl}]+$", RegexOption.IGNORE_CASE)

    /** An http or https link with a host, one line, no control characters, not too long. */
    fun isOpenableUrl(url: String): Boolean {
        if (url.length > MAX_URL_CHARS || !URL.matches(url)) return false
        val host = runCatching { java.net.URI(url).host }.getOrNull()
        return !host.isNullOrEmpty()
    }

    /**
     * `open <id> <unix-seconds>`, `forget <id> <unix-seconds>`, `recents <unix-seconds>`,
     * `usage-access <unix-seconds>`, `files-access <unix-seconds>` or
     * `url <http(s)-link> <unix-seconds>` -> the request, or null
     * for anything else, stale or malformed.
     */
    fun parseCommand(
        text: String?,
        nowSeconds: Long,
    ): Request? {
        val parts = text?.trim()?.split(Regex("\\s+")) ?: return null
        val stamp = parts.lastOrNull()?.toLongOrNull() ?: return null
        val age = nowSeconds - stamp
        if (age > MAX_AGE_SECONDS || age < -MAX_AGE_SECONDS) return null
        return when {
            parts.size == 3 && parts[0] == "open" && isValidId(parts[1]) -> Request.Open(parts[1])
            parts.size == 3 && parts[0] == "forget" && isValidId(parts[1]) -> Request.Forget(parts[1])
            parts.size == 2 && parts[0] == "recents" -> Request.Recents
            parts.size == 2 && parts[0] == "usage-access" -> Request.UsageAccess
            parts.size == 2 && parts[0] == "files-access" -> Request.FilesAccess
            parts.size == 3 && parts[0] == "url" && isOpenableUrl(parts[1]) -> Request.OpenUrl(parts[1])
            else -> null
        }
    }

    /** A desktop-entry value: one line, no control characters, backslashes escaped. */
    private fun text(value: String): String =
        value
            .replace(Regex("\\p{Cntrl}"), " ")
            .trim()
            .take(100)
            .replace("\\", "\\\\")
}
