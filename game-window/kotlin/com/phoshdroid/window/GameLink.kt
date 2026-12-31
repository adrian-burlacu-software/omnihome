package com.phoshdroid.window

import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager

/** Both apps share a signing certificate. Only a matching foreground player
 * can receive a session binder. The ordinary launcher entry has no binder. */
internal object GameLink {
    const val HOME = "com.phoshdroid.home"
    const val GAMES = "com.phoshdroid.games"
    const val SESSION = "com.phoshdroid.games.session.1"
    const val ACTION = "com.phoshdroid.app.GAMES"
    val player = ComponentName(GAMES, "com.phoshdroid.games.PlayerActivity")
    val host = ComponentName(HOME, "com.phoshdroid.app.HomeWindowActivity")
    val library = ComponentName(HOME, "com.phoshdroid.app.HomeActivity")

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
