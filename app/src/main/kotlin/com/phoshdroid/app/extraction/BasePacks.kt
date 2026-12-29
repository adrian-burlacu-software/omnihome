package com.phoshdroid.app.extraction

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Omnihome: the app's one [BasePack], read from the APK's `base-pack.properties` (copied from
 * rootfs/base-pack.properties at build time) and kept in `files/base-pack/`.
 *
 * [open] is what replaces `assets.open(...)` for the four big files. A screen that wants to show
 * a download sets [listener]; downloads refuse a metered network, because the files total
 * over a gigabyte.
 */
object BasePacks {
    const val ROOTFS = "rootfs.bin"
    const val BOOTSTRAP = "bootstrap.bin"
    const val DESKTOP = "desktop.bin"
    const val GUEST_UPDATE = "guest-update.bin"

    /** Hears about every download's progress, on the downloading thread. */
    @Volatile var listener: ((BasePack.Progress) -> Unit)? = null

    @Volatile private var pack: BasePack? = null

    fun get(context: Context): BasePack {
        pack?.let { return it }
        synchronized(this) {
            pack?.let { return it }
            val app = context.applicationContext
            val assets = app.assets
            val inApk = assets.list("")?.toSet().orEmpty()
            val manifest =
                if (BasePack.MANIFEST_ASSET in inApk) assets.open(BasePack.MANIFEST_ASSET).use(BasePack.Manifest::parse)
                else BasePack.Manifest("none", emptyMap())
            return BasePack(
                dir = File(app.filesDir, "base-pack"),
                manifest = manifest,
                inApk = { it in inApk },
                openFromApk = { assets.open(it) },
                fetch = { url, offset -> fetch(app, url, offset) },
            ).also { pack = it }
        }
    }

    fun open(context: Context, name: String): InputStream = get(context).open(name) { p -> listener?.invoke(p) }

    private fun fetch(context: Context, url: String, offset: Long): BasePack.Response {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
        if (caps != null && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) {
            throw BasePack.DownloadException(
                "Omnihome needs to download the desktop's files (over 1 GB) and you are on a metered " +
                    "connection. Connect to Wi-Fi and open Omnihome again.",
            )
        }
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 30_000
        connection.readTimeout = 60_000
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", "Omnihome")
        if (offset > 0) connection.setRequestProperty("Range", "bytes=$offset-")
        val code = connection.responseCode
        val body = if (code in 200..299) connection.inputStream else (connection.errorStream ?: java.io.ByteArrayInputStream(ByteArray(0)))
        return BasePack.Response(code, body) {
            runCatching { body.close() }
            connection.disconnect()
        }
    }
}
