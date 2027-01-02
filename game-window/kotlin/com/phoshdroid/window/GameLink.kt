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
    internal const val PLAYER_CLASS = "com.phoshdroid.games.PlayerActivity"
    internal const val HOST_CLASS = "com.phoshdroid.app.HomeWindowActivity"
    internal const val LIBRARY_CLASS = "com.phoshdroid.app.HomeActivity"
    val player by lazy { ComponentName(GAMES, PLAYER_CLASS) }
    fun host(packageName: String) = ComponentName(packageName, HOST_CLASS)
    fun library(packageName: String) = ComponentName(packageName, LIBRARY_CLASS)
    val hosts by lazy { HOME_PACKAGES.map(::host).toSet() }

    internal fun resolveLibraryPackage(isPartner: (String) -> Boolean): String? =
        HOME_PACKAGES.firstOrNull(isPartner)

    internal fun isPlayerComponent(packageName: String, className: String): Boolean =
        packageName == GAMES && className == PLAYER_CLASS

    fun resolveLibrary(context: Context): ComponentName? =
        resolveLibraryPackage { partner(context, library(it)) != null }?.let(::library)

    @Suppress("DEPRECATION")
    fun partner(context: Context, component: ComponentName): Int? {
        val pm = context.packageManager
        return try {
            if (pm.checkSignatures(context.packageName, component.packageName) !=
                PackageManager.SIGNATURE_MATCH) return null
            val activity = pm.getActivityInfo(component, 0)
            val app = activity.applicationInfo
            if (!activity.enabled || !app.enabled) return null
            if (isPlayerComponent(component.packageName, component.className) &&
                (!activity.exported || app.category != ApplicationInfo.CATEGORY_GAME)) return null
            app.uid
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }
}
