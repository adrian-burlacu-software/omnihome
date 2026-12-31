package com.phoshdroid.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

internal enum class CustomPhotoAction { KEEP, COMMIT_DRAFT, REMOVE }

/** Zero-permission private wallpaper storage and decoding for user-selected photos and Omarchy assets. */
internal object HomeWallpapers {
    internal const val DIR_NAME = "home"
    internal const val COMMITTED_NAME = "custom-wallpaper.jpg"
    internal const val DRAFT_NAME = "custom-wallpaper-draft.jpg"
    internal const val MAX_STORED_SIDE = 3200
    private const val JPEG_QUALITY = 92

    fun storageDir(context: Context): File = File(context.filesDir, DIR_NAME)

    fun committedFile(dir: File): File = File(dir, COMMITTED_NAME)
    fun committedFile(context: Context): File = committedFile(storageDir(context))

    fun draftFile(dir: File): File = File(dir, DRAFT_NAME)
    fun draftFile(context: Context): File = draftFile(storageDir(context))

    fun hasCommitted(dir: File): Boolean = committedFile(dir).let { it.isFile && it.length() > 0L }
    fun hasCommitted(context: Context): Boolean = hasCommitted(storageDir(context))

    fun hasDraft(dir: File): Boolean = draftFile(dir).let { it.isFile && it.length() > 0L }
    fun hasDraft(context: Context): Boolean = hasDraft(storageDir(context))

    fun previewFile(dir: File, preferDraft: Boolean, ignoreCommitted: Boolean = false): File? = when {
        preferDraft && hasDraft(dir) -> draftFile(dir)
        !ignoreCommitted && hasCommitted(dir) -> committedFile(dir)
        else -> null
    }

    fun previewFile(context: Context, preferDraft: Boolean, ignoreCommitted: Boolean = false): File? =
        previewFile(storageDir(context), preferDraft, ignoreCommitted)

    fun clearDraft(dir: File) {
        runCatching { draftFile(dir).delete() }
        runCatching { File(dir, "$DRAFT_NAME.tmp").delete() }
    }

    fun clearDraft(context: Context) = clearDraft(storageDir(context))

    fun commitDraft(dir: File): Boolean {
        val draft = draftFile(dir)
        if (!draft.isFile || draft.length() <= 0L) return false
        val target = committedFile(dir)
        if (draft.renameTo(target)) return true
        // Cross-mount fallback (unlikely inside filesDir, but keeps commit reliable).
        val copied = runCatching {
            val tmp = File(dir, "$COMMITTED_NAME.tmp")
            draft.copyTo(tmp, overwrite = true)
            if (tmp.renameTo(target)) {
                draft.delete()
                true
            } else {
                tmp.delete()
                false
            }
        }.getOrDefault(false)
        return copied
    }

    fun commitDraft(context: Context): Boolean = commitDraft(storageDir(context))

    fun removeCommitted(dir: File) {
        clearDraft(dir)
        runCatching { committedFile(dir).delete() }
        runCatching { File(dir, "$COMMITTED_NAME.tmp").delete() }
    }

    fun removeCommitted(context: Context) = removeCommitted(storageDir(context))

    /** Compute bounded target dimensions preserving aspect ratio without upscaling small photos. */
    fun targetDimensions(srcWidth: Int, srcHeight: Int, maxSide: Int = MAX_STORED_SIDE): Pair<Int, Int> {
        val w = srcWidth.coerceAtLeast(1)
        val h = srcHeight.coerceAtLeast(1)
        val limit = maxSide.coerceAtLeast(1)
        val longest = maxOf(w, h)
        if (longest <= limit) return w to h
        val scale = limit.toDouble() / longest
        return (w * scale).roundToInt().coerceAtLeast(1) to (h * scale).roundToInt().coerceAtLeast(1)
    }

    /** Persist a decoded bitmap atomically as an opaque JPEG inside private storage. */
    fun saveBitmapToFile(bitmap: Bitmap, target: File): Boolean {
        val parent = target.parentFile ?: return false
        if (!parent.exists() && !parent.mkdirs()) return false
        val tmp = File(parent, "${target.name}.tmp")
        var opaque: Bitmap? = null
        return try {
            val toWrite = if (bitmap.hasAlpha()) {
                Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888).also { flat ->
                    opaque = flat
                    val canvas = Canvas(flat)
                    canvas.drawColor(Color.BLACK)
                    canvas.drawBitmap(bitmap, 0f, 0f, null)
                }
            } else {
                bitmap
            }
            val encoded = FileOutputStream(tmp).use { out ->
                toWrite.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            }
            if (!encoded || tmp.length() <= 0L) {
                tmp.delete()
                false
            } else if (tmp.renameTo(target)) {
                true
            } else {
                tmp.delete()
                false
            }
        } catch (_: Throwable) {
            tmp.delete()
            false
        } finally {
            opaque?.recycle()
        }
    }

    /** Decode a user-chosen document URI with EXIF orientation and save it into the staged draft slot. */
    fun importToDraft(context: Context, uri: Uri): Boolean = runCatching {
        val decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            require(info.size.width > 0 && info.size.height > 0)
            val (tw, th) = targetDimensions(info.size.width, info.size.height)
            decoder.setTargetSize(tw, th)
        }
        try {
            saveBitmapToFile(decoded, draftFile(context))
        } finally {
            decoded.recycle()
        }
    }.getOrDefault(false)

    /** Decode a thumbnail preview for HomeSettingsDialog off the main thread. */
    fun decodePreview(file: File, targetWidth: Int = 640): Bitmap? = runCatching {
        if (!file.isFile || file.length() <= 0L) return null
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSampleSize((info.size.width / targetWidth.coerceAtLeast(1)).coerceAtLeast(1))
        }
    }.getOrNull()

    /** Resolve an ImageDecoder.Source for the active wallpaper (custom photo or bundled Omarchy asset).
     * Falls back to the theme's bundled wallpaper if a selected custom photo is missing on disk. */
    fun decodeSource(context: Context, appearance: HomeAppearance): ImageDecoder.Source? {
        if (appearance.systemWallpaper || appearance.wallpaper.isEmpty()) return null
        if (appearance.wallpaper == HomeAppearance.CUSTOM_PHOTO) {
            val file = committedFile(context)
            if (file.isFile && file.length() > 0L) {
                return ImageDecoder.createSource(file)
            }
            return ImageDecoder.createSource(context.assets, appearance.theme.wallpaper)
        }
        return ImageDecoder.createSource(context.assets, appearance.wallpaper)
    }
}
