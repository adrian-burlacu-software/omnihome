package com.phoshdroid.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.phoshdroid.app.launch.GuestRuntimeAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.FileTime

private typealias ArtDir = SecureDirectoryStream<Path>

/** Only look up art for an existing library row. Browsing the Store also populates this cache. */
internal object SteamArtwork {
    private val workers = Dispatchers.IO.limitedParallelism(2)
    internal data class Stamp(val path: Path, val file: Any?, val modified: FileTime, val bytes: Long)
    private val covers by lazy {
        object : LruCache<Stamp, Bitmap>(4 * 1024 * 1024) {
            override fun sizeOf(key: Stamp, value: Bitmap) = value.allocationByteCount
        }
    }

    suspend fun load(context: Context, id: String): Bitmap? = withContext(workers) {
        if (!DirectGame.validAppId(id)) return@withContext null
        try {
            read(GuestRuntimeAccess.selectedRoot(context).toPath(), id) { stamp, bytes ->
                ensureActive()
                covers.get(stamp) ?: decode(bytes())?.also { covers.put(stamp, it) }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // Missing artwork or a guest changing underneath us leaves the placeholder intact.
            null
        }
    }

    private fun decode(bytes: ByteArray): Bitmap? {
        val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, info)
        if (info.outMimeType !in setOf("image/jpeg", "image/png", "image/webp")) return null
        info.inSampleSize = sample(info.outWidth, info.outHeight) ?: return null
        info.inJustDecodeBounds = false
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, info)
    }

    internal fun sample(width: Int, height: Int): Int? {
        if (width !in 1..2048 || height !in 1..2048) return null
        var divisor = 1
        while (maxOf(width, height) > 320 * divisor) divisor *= 2
        return divisor
    }

    private val cachePath = Paths.get("home/omarchy/.local/share/Steam/appcache/librarycache")
    private val hash = Regex("[0-9a-fA-F]{40}")
    private val names = listOf("library_600x900", "library_capsule", "library_header", "header")
        .flatMap { base -> listOf("$base.jpg", "${base}_2x.jpg", "$base.png", "$base.webp") }

    private fun ArtDir.attributes(name: Path) =
        getFileAttributeView(name, BasicFileAttributeView::class.java, NOFOLLOW_LINKS)?.readAttributes()

    // Open each component relative to its parent descriptor, including the selected guest root.
    private fun <T> ArtDir.inside(path: Path?, action: (ArtDir) -> T?): T? {
        return try {
            if (path == null) action(this)
            else inside(path.parent) { dir ->
                if (dir.attributes(path.fileName)?.isDirectory != true) null
                else dir.newDirectoryStream(path.fileName, NOFOLLOW_LINKS).use(action)
            }
        } catch (_: IOException) { null }
    }

    private fun candidates(cache: ArtDir, id: String): List<Path> {
        val app = Paths.get(id)
        val files = mutableListOf<Path>()
        cache.inside(app) { dir ->
            for (entry in dir.asSequence().take(64)) {
                val name = entry.fileName
                if (name.toString() in names) files.add(app.resolve(name))
                if (hash.matches(name.toString())) dir.inside(name) { folder ->
                    for (file in folder.asSequence().take(16)) {
                        if (file.fileName.toString() in names) files.add(app.resolve(name).resolve(file.fileName))
                    }
                }
            }
        }
        // Prefer portraits across layouts. Never enumerate the shared top-level cache.
        return names.flatMap { name ->
            files.filter { it.fileName.toString() == name } + listOf(Paths.get("${id}_$name"))
        }
    }

    internal fun <T : Any> read(root: Path, id: String, decode: (Stamp, () -> ByteArray) -> T?): T? {
        if (!DirectGame.validAppId(id) || root.parent == null) return null
        return Files.newDirectoryStream(root.parent).use { parent ->
            if (parent !is ArtDir) return null
            parent.inside(root.fileName.resolve(cachePath)) { cache ->
                var attempts = 0
                for (path in candidates(cache, id)) {
                    if (attempts >= 4) break
                    val value = cache.inside(path.parent) candidate@{ dir ->
                        val attr = dir.attributes(path.fileName) ?: return@candidate null
                        if (!attr.isRegularFile || attr.size() !in 1L..1_048_576L) return@candidate null
                        attempts++
                        val stamp = Stamp(root.resolve(cachePath).resolve(path), attr.fileKey(),
                            attr.lastModifiedTime(), attr.size())
                        decode(stamp) {
                            val buffer = ByteBuffer.allocate(stamp.bytes.toInt())
                            dir.newByteChannel(path.fileName, setOf(READ, NOFOLLOW_LINKS)).use { file ->
                                while (buffer.hasRemaining()) {
                                    if (file.read(buffer) <= 0) throw IOException("Short artwork read")
                                }
                                if (file.size() != stamp.bytes) throw IOException("Artwork changed")
                            }
                            buffer.array()
                        }
                    }
                    if (value != null) return@inside value
                }
                null
            }
        }
    }
}
