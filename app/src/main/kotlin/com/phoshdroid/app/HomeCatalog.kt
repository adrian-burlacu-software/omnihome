package com.phoshdroid.app

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.graphics.BitmapFactory
import android.graphics.drawable.Drawable
import android.os.Process
import android.os.UserManager
import android.util.Base64
import android.util.LruCache
import androidx.core.graphics.drawable.toDrawable
import org.json.JSONArray
import org.json.JSONObject

private val steamManifest = Regex("""omdroid-steam-([1-9][0-9]{0,9})\.desktop""")

// A shortcut may have an opaque desktop ID. Only the guest's installed-game
// field makes it eligible for direct play. Older catalogues retain Desktop.
internal fun homeCatalogItem(obj: JSONObject): HomeItem? {
    val id = obj.optString("id")
    val name = obj.optString("name").trim()
    if (id == "vector-run.desktop" || !id.endsWith(".desktop") || !HomeLibrary.validId(id) || name.length !in 1..100 ||
        name.any { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }) return null
    val webTitle = HomeWebApps.title(id)
    val game = webTitle == null && obj.opt("game") == true
    val steam = game && obj.opt("steam") == true
    val window = webTitle == null && !game && obj.optBoolean("window")
    val steamId = (obj.opt("steamId") as? String)?.takeIf {
        val manifestId = steamManifest.matchEntire(id)?.groupValues?.get(1)
        steam && DirectGame.validAppId(it) && (manifestId == null || manifestId == it)
    }
    return HomeItem("app/$id", webTitle ?: name, when {
        webTitle != null -> "Browser"
        steam -> "Steam"
        game -> "Linux game"
        else -> "Linux"
    }, game, window, steam, steamId, steamId?.let { obj.positiveLong("steamBytes") })
}

/** Tracks pending Android package rescans so a cached onResume reload can never
 * cancel and discard an in-flight install, uninstall or profile-availability scan. */
internal class CatalogRefreshGate {
    data class Ticket(val generation: Long, val refreshAndroid: Boolean)

    private var requested = 1L
    private var completed = 0L

    @Synchronized
    fun request(refreshAndroid: Boolean): Ticket {
        if (refreshAndroid) requested++
        return Ticket(requested, requested > completed)
    }

    @Synchronized
    fun complete(ticket: Ticket) {
        if (ticket.refreshAndroid && ticket.generation > completed) {
            completed = ticket.generation
        }
    }
}

/** Names and icons are display-only. Launches always use Android components or guest registry IDs. */
internal class HomeCatalog(private val app: Context) {
    private val launcher = app.getSystemService(LauncherApps::class.java)
    private val cache = LruCache<String, HomeTileIcon>(64)
    @Volatile private var cacheEpoch = 0
    @Volatile private var native = mapOf<String, LauncherActivityInfo>()
    private var phone = listOf<HomeItem>()
    private var entries = listOf<HomeItem>()
    @Volatile private var png = mapOf<String, String>()
    private var previous: String? = null

    private fun clearCache() {
        cacheEpoch++
        cache.evictAll()
    }

    fun read(refreshAndroid: Boolean): List<HomeItem> {
        if (refreshAndroid || native.isEmpty()) {
            val profiles = runCatching { launcher.profiles }.getOrNull().orEmpty()
            val users = app.getSystemService(android.os.UserManager::class.java)
            native = profiles.flatMap { user ->
                runCatching {
                    val serial = users.getSerialNumberForUser(user)
                    launcher.getActivityList(null, user)
                        .filterNot { it.componentName.packageName == app.packageName }
                        .map { "android/$serial/${it.componentName.flattenToString()}" to it }
                }.getOrNull().orEmpty()
            }.toMap()
            clearCache()
            phone = native.mapNotNull { (key, activity) ->
                runCatching {
                    val name = activity.label.toString().replace(Regex("\\s+"), " ").take(90)
                    val info = activity.applicationInfo
                    HomeItem(key, name, if (activity.user == Process.myUserHandle()) "Android" else "Profile",
                        HomeGames.androidGame(info.packageName, info.category == ApplicationInfo.CATEGORY_GAME))
                }.getOrNull()
            }.sortedBy { it.name.lowercase() }
        }
        val live = HomeLibrary.catalog(app.filesDir)
        if (live != previous || entries.isEmpty()) {
            val parsed = live?.let { runCatching { parse(it) }.getOrNull() }
                ?: runCatching { parse(app.assets.open("home-apps.json").bufferedReader().use { it.readText() }) }
                    .getOrDefault(emptyList())
            entries = parsed
            previous = live
            clearCache()
        }
        return HomeLibrary.dock + HomeLibrary.vectorRun + HomeGames.powder + HomeGames.library + HomeGames.store + HomeGames.client + phone + entries
    }

    private fun parse(raw: String): List<HomeItem> {
        val records = JSONArray(raw)
        require(records.length() <= 512)
        val icons = mutableMapOf<String, String>()
        val items = mutableListOf<HomeItem>()
        for (i in 0 until records.length()) {
            val obj = records.optJSONObject(i) ?: continue
            val item = homeCatalogItem(obj) ?: continue
            val icon = obj.optString("icon")
            if (icon.length in 1..24576) icons[item.key] = icon
            items.add(item)
        }
        png = icons
        return items.distinctBy { it.key }
    }

    fun cachedTileIcon(key: String): HomeTileIcon? =
        cache.get(key)?.copy(app.resources)

    fun tileIcon(key: String): HomeTileIcon? {
        cache.get(key)?.let { return it.copy(app.resources) }
        val epoch = cacheEpoch
        val result = runCatching {
            native[key]?.let(::loadAndroidIcon) ?: png[key]?.let {
                val data = Base64.decode(it, Base64.DEFAULT)
                val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(data, 0, data.size, size)
                if (size.outWidth !in 1..64 || size.outHeight !in 1..64 || size.outMimeType != "image/png") return null
                BitmapFactory.decodeByteArray(data, 0, data.size)?.let { bitmap ->
                    HomeTileIcon(bitmap.toDrawable(app.resources), fullBleed = false)
                }
            }
        }.getOrNull()
        if (result != null && epoch == cacheEpoch) cache.put(key, result)
        return result?.copy(app.resources)
    }

    fun icon(key: String): Drawable? = tileIcon(key)?.drawable

    private fun loadAndroidIcon(activity: LauncherActivityInfo): HomeTileIcon? {
        val launcherIcon = runCatching { activity.getIcon(0) }.getOrNull()
        val squared = HomeIconShape.squareAndroidIcon(
            packageManager = app.packageManager,
            applicationInfo = activity.applicationInfo,
            iconRes = activity.activityInfo.iconResource,
            primaryDrawable = launcherIcon,
            resources = app.resources,
        ) ?: return null
        val badged = runCatching {
            app.packageManager.getUserBadgedIcon(squared.drawable, activity.user)
        }.getOrDefault(squared.drawable)
        return squared.copy(drawable = badged)
    }

    fun shortcuts(key: String): List<Pair<String, () -> Unit>> = runCatching {
        val app = native[key] ?: return emptyList()
        if (!launcher.hasShortcutHostPermission()) return emptyList()
        val query = LauncherApps.ShortcutQuery().setPackage(app.componentName.packageName)
            .setActivity(app.componentName).setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or
                LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC)
        launcher.getShortcuts(query, app.user).orEmpty().filter { it.isEnabled }.sortedBy { it.rank }.take(5).map {
            it.shortLabel.toString() to { launcher.startShortcut(it, null, null) }
        }
    }.getOrDefault(emptyList())

    // Only Android's live launcher record can identify the package. A guest entry,
    // renamed icon or restored pin cannot supply an uninstall URI.
    fun uninstallPackage(key: String): String? {
        val entry = native[key] ?: return null
        val name = entry.componentName.packageName
        if (entry.user != Process.myUserHandle() || name == app.packageName) return null
        val system = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
        if (entry.applicationInfo.flags and system != 0) return null
        if (app.getSystemService(UserManager::class.java).hasUserRestriction(UserManager.DISALLOW_UNINSTALL_APPS)) return null
        return name
    }

    fun open(key: String, details: Boolean) {
        val activity = checkNotNull(native[key])
        if (details) launcher.startAppDetailsActivity(activity.componentName, activity.user, null, null)
        else launcher.startMainActivity(activity.componentName, activity.user, null, null)
    }
}
