package com.phoshdroid.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.coroutineContext

/** Anonymous Store reads only. No account API, WebView, cookies from the browser, or API keys. */
internal object SteamClient {
    private val metadata = Dispatchers.IO.limitedParallelism(3)
    private val artwork = Dispatchers.IO.limitedParallelism(4)
    private val covers = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private data class Feed(val body: String, val time: Long)
    private val featured = LruCache<String, Feed>(2)

    suspend fun browse(code: String, query: String, feed: SteamFeed, refresh: Boolean) = withContext(metadata) {
        val url = SteamStore.catalogUrl(code, query)
        val search = query.isNotBlank()
        val cached = if (search || refresh) null else featured.get(url)?.takeIf {
            System.nanoTime() - it.time in 0L..300_000_000_000L
        }
        val body = cached?.body ?: read(url).decodeToString(throwOnInvalidSequence = true)
        val list = SteamStore.listing(body, feed, search)
        if (!search && cached == null) featured.put(url, Feed(body, System.nanoTime()))
        list
    }

    suspend fun details(code: String, id: Long) = withContext(metadata) {
        val body = read(SteamStore.detailsUrl(code, id)).decodeToString(throwOnInvalidSequence = true)
        SteamStore.details(body, id)
    }

    suspend fun cover(item: SteamTitle): Bitmap? {
        val url = SteamStore.image(item.art, item.id) ?: return null
        covers.get(url)?.let { return it }
        return withContext(artwork) {
            covers.get(url)?.let { return@withContext it }
            val bytes = read(url)
            val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, info)
            if (info.outWidth !in 1..1280 || info.outHeight !in 1..800) return@withContext null
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.also { covers.put(url, it) }
        }
    }

    private suspend fun read(url: String): ByteArray {
        val connection = URL(url).openConnection() as HttpsURLConnection
        try {
            connection.apply {
                instanceFollowRedirects = false
                useCaches = false
                connectTimeout = 6000
                readTimeout = 8500
                setRequestProperty("User-Agent", "Omdroid Home/8 (Android)")
            }
            if (connection.responseCode != 200) throw IOException("Steam unavailable")
            return connection.inputStream.use { input ->
                val context = coroutineContext
                steamResponse(input, 1024 * 1024) { context.ensureActive() }
            }
        } finally {
            connection.disconnect()
        }
    }
}

internal fun steamResponse(input: InputStream, limit: Int, check: () -> Unit): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        check()
        val size = input.read(buffer)
        if (size < 0) return out.toByteArray()
        if (out.size() + size > limit) throw IOException("Steam response too large")
        out.write(buffer, 0, size)
    }
}
