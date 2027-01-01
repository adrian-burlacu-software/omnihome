package com.phoshdroid.app

import java.security.MessageDigest

/** These targets come from the bundled Omarchy desktop entries and HEY/Zoom default handlers.
 * Guest catalogs only select an exact ID. They cannot change a site's URL or displayed title. */
internal object HomeWebApps {
    data class Target(val title: String, val url: String?)

    // Match public_id() in home-app.py for the four desktop filenames containing spaces.
    private fun id(name: String): String {
        val raw = "$name.desktop"
        if (' ' !in raw) return raw
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
        return "omdroid-index-" + digest.joinToString("") { "%02x".format(it) } + ".desktop"
    }

    private val targets = buildMap {
        fun site(name: String, url: String) {
            put(id(name), Target("$name (Web)", url))
        }
        site("Basecamp", "https://launchpad.37signals.com")
        site("Discord", "https://discord.com/channels/@me")
        site("Google Contacts", "https://contacts.google.com/")
        site("Google Maps", "https://maps.google.com")
        site("Google Messages", "https://messages.google.com/web/conversations")
        site("Google Photos", "https://photos.google.com/")
        site("HEY", "https://app.hey.com")
        site("WhatsApp", "https://web.whatsapp.com/")
        site("X", "https://x.com/")
        site("YouTube", "https://youtube.com/")
        site("Zoom", "https://app.zoom.us/wc/home")
        put("chromium.desktop", Target("Android browser", null))
    }

    fun supports(desktopId: String) = desktopId in targets
    fun title(desktopId: String) = targets[desktopId]?.title
    fun target(desktopId: String) = targets[desktopId]
}
