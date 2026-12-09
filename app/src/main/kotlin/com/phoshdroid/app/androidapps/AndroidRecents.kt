package com.phoshdroid.app.androidapps

/** An Android app came to the foreground at [atMillis] (a usage-stats ACTIVITY_RESUMED). */
data class UsageSighting(
    val packageName: String,
    val atMillis: Long,
)

/** An exported app the switcher can show and open: [id] is its AndroidAppIndex id. */
data class RecentAndroidApp(
    val id: String,
    val name: String,
    val lastUsedMillis: Long,
)

/**
 * Android apps in the desktop's recent apps (omamobile.switcher).
 *
 * The host reads which Android apps were used lately from Android's usage stats (the user grants
 * Omnihome "Usage access" once) and writes them into the guest as [GUEST_FILE], newest first. The
 * switcher merges them with the desktop's own windows by time, shows each with the icon the app
 * drawer uses, and opens one through the same `open <id>` request as the drawer.
 *
 * Android lets no app close another's task, so flicking an Android card away is `forget <id>`:
 * the app leaves the list until it is used again.
 */
object AndroidRecents {
    /** Under the guest root. */
    const val FILE = "home/omarchy/.local/share/omnihome/android-recents.json"
    const val GUEST_FILE = "/home/omarchy/.local/share/omnihome/android-recents.json"

    const val LOOKBACK_MILLIS = 3L * 24 * 60 * 60 * 1000
    const val MAX_APPS = 12

    /**
     * The apps to show, newest first: each exported app's last sighting, minus apps forgotten since
     * then and Omnihome itself, at most [MAX_APPS].
     *
     * @param byPackage the exported main-profile app for each package (its id and name)
     * @param forgotten when each id was flicked away (millis)
     */
    fun pick(
        sightings: List<UsageSighting>,
        byPackage: Map<String, Pair<String, String>>,
        forgotten: Map<String, Long>,
        ownPackage: String,
    ): List<RecentAndroidApp> {
        val last = HashMap<String, Long>()
        for (s in sightings) {
            if (s.packageName == ownPackage) continue
            if (s.atMillis > (last[s.packageName] ?: Long.MIN_VALUE)) last[s.packageName] = s.atMillis
        }
        return last.entries
            .mapNotNull { (pkg, at) ->
                val (id, name) = byPackage[pkg] ?: return@mapNotNull null
                if ((forgotten[id] ?: Long.MIN_VALUE) >= at) null else RecentAndroidApp(id, name, at)
            }.sortedByDescending { it.lastUsedMillis }
            .take(MAX_APPS)
    }

    /** Forget marks older than the lookback can go: no sighting they could hide is still read. */
    fun pruneForgotten(
        forgotten: Map<String, Long>,
        nowMillis: Long,
    ): Map<String, Long> = forgotten.filterValues { it >= nowMillis - LOOKBACK_MILLIS }

    /**
     * The guest file. `granted` false means Omnihome has no usage access yet: the switcher offers
     * the way to grant it instead of cards.
     */
    fun json(
        granted: Boolean,
        apps: List<RecentAndroidApp>,
        nowMillis: Long,
    ): String =
        buildString {
            append("{\"version\":1,\"updated\":").append(nowMillis)
            append(",\"granted\":").append(granted)
            append(",\"apps\":[")
            apps.forEachIndexed { i, app ->
                if (i > 0) append(',')
                append("{\"id\":").append(quote(app.id))
                append(",\"name\":").append(quote(app.name))
                append(",\"icon\":").append(quote("${AndroidAppIndex.GUEST_ICONS}/${app.id}.png"))
                append(",\"lastUsed\":").append(app.lastUsedMillis)
                append('}')
            }
            append("]}\n")
        }

    private fun quote(value: String): String =
        buildString {
            append('"')
            for (c in value) {
                when {
                    c == '"' -> append("\\\"")
                    c == '\\' -> append("\\\\")
                    c < ' ' || c == ' ' || c == ' ' -> append(String.format("\\u%04x", c.code))
                    else -> append(c)
                }
            }
            append('"')
        }
}
