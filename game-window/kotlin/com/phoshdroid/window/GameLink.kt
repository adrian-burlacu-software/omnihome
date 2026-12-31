package com.phoshdroid.window

import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager

/** Both apps share a signing certificate. Only a matching foreground player
 * can receive a session binder. The ordinary launcher entry has no binder. */
internal object GameLink {
    const val APP = "com.phoshdroid.app"
    const val HOME = "com.phoshdroid.home"
    val HOME_PACKAGES = listOf(APP, HOME)
    const val GAMES = "com.phoshdroid.games"
    const val SESSION = "com.phoshdroid.games.session.1"
    const val ACTION = "com.phoshdroid.app.GAMES"
    val player = ComponentName(GAMES, "com.phoshdroid.games.PlayerActivity")
    fun host(packageName: String) = ComponentName(packageName, "com.phoshdroid.app.HomeWindowActivity")
    fun library(packageName: String) = ComponentName(packageName, "com.phoshdroid.app.HomeActivity")
    val hosts = HOME_PACKAGES.map(::host).toSet()

    fun resolveLibrary(context: Context): ComponentName? =
        HOME_PACKAGES.map(::library).firstOrNull { partner(context, it) != null }

    @Suppress("DEPRECATION")
    fun partner(context: Context, component: ComponentName): Int? {
        val pm = context.packageManager
        return try {
            if (pm.checkSignatures(context.packageName, component.packageName) !=
                PackageManager.SIGNATURE_MATCH) return null
            val activity = pm.getActivityInfo(component, 0)
            val app = activity.applicationInfo
            if (!activity.enabled || !app.enabled) return null
            if (component == player && (!activity.exported || app.category != ApplicationInfo.CATEGORY_GAME)) return null
            app.uid
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }
}
