package com.phoshdroid.app

import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.channels.Channels
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.atomic.AtomicReference

/** Only the picker grants a document. No provider name, path or URI reaches the guest. */
internal enum class HomeMediaInput(
    val prompt: String,
    val explanation: String,
    val usesAudio: Boolean,
    vararg val types: String,
) {
    IMAGE("Choose image", "Image Viewer opens your image in Omaview.", false, "image/*"),
    ANNOTATE("Choose image", "Screenshot opens an existing image to annotate.", false, "image/*"),
    VIDEO("Choose video", "Play a video in mpv.", true, "video/*"),
    EDIT("Choose video", "Open a video in Omacut.", true, "video/*"),
    MEDIA("Choose image or video", "Open an image in Omaview or play a video in mpv.", true, "image/*", "video/*");

    fun accepts(type: String?) = type != null && types.any { type.startsWith(it.dropLast(1), ignoreCase = true) }

    /** Run on IO, outside the workspace mutex. A cloud provider may block opening or reading. */
    suspend fun copy(resolver: ContentResolver, uri: Uri, runtime: File) {
        try {
            val copied = withTimeoutOrNull(120_000L) {
                suspendCancellableCoroutine<Boolean> { continuation ->
                    val signal = CancellationSignal()
                    val stream = AtomicReference<InputStream?>()
                    continuation.invokeOnCancellation {
                        runCatching { signal.cancel() }
                        runCatching { stream.getAndSet(null)?.close() }
                    }
                    continuation.resumeWith(runCatching {
                        if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority.isNullOrBlank() ||
                            !accepts(resolver.getType(uri))) throw InvalidSelection("Choose a supported file.")
                        resolver.openAssetFileDescriptor(uri, "r", signal)?.use { descriptor ->
                            val size = descriptor.length
                            descriptor.createInputStream().use { input ->
                                stream.set(input)
                                stage(input, size, runtime, checkCancelled = signal::throwIfCanceled)
                            }
                        } ?: throw InvalidSelection("The selected file is unavailable.")
                        true
                    })
                }
            }
            if (copied != true) throw InvalidSelection("Reading the file timed out. Try a local file.")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (invalid: InvalidSelection) {
            throw invalid
        } catch (_: Exception) {
            // Provider errors can contain the private URI. Do not display or log them.
            throw InvalidSelection("Could not read or copy this file. Check free space or try a local file.")
        }
    }

    class InvalidSelection(reason: String) : IOException("$reason\n\n$NOTICE")

    companion object {
        const val NOTICE = "Linux receives a read-only copy of the selected file (up to 256 MiB). " +
            "The copy is removed when the window closes. Your original stays unchanged."
        const val MAX_BYTES = 256L * 1024 * 1024

        fun forApp(id: String): HomeMediaInput? = when (id) {
            "imv.desktop" -> IMAGE
            "omasnap.desktop" -> ANNOTATE
            "mpv.desktop" -> VIDEO
            "omacut.desktop" -> EDIT
            "omaview.desktop" -> MEDIA
            else -> null
        }

        /** The launch service owns this unique directory until the process exits. Use an
         * exclusive descriptor opened for writing with mode 0400, never chmod a guest path. */
        internal fun stage(
            source: InputStream,
            reportedSize: Long,
            runtime: File,
            maximum: Long = MAX_BYTES,
            checkCancelled: () -> Unit = {},
        ) {
            checkCancelled()
            if (reportedSize > maximum) throw InvalidSelection("The selected file is too large.")
            val directory = runtime.toPath().toAbsolutePath()
            check(Files.isDirectory(directory, NOFOLLOW_LINKS) && Files.isDirectory(directory.parent, NOFOLLOW_LINKS))
            val target = directory.resolve("input")
            val access = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("r--------"))
            val channel = Files.newByteChannel(target, setOf(CREATE_NEW, WRITE, NOFOLLOW_LINKS), access)
            try {
                Channels.newOutputStream(channel).use { output ->
                    val bytes = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        checkCancelled()
                        val n = source.read(bytes, 0, minOf(bytes.size.toLong(), maximum - total + 1).toInt())
                        if (n < 0) break
                        if (n == 0) throw InvalidSelection("Could not read this file.")
                        total += n
                        if (total > maximum) throw InvalidSelection("The selected file is too large.")
                        output.write(bytes, 0, n)
                    }
                    if (total == 0L || (reportedSize >= 0 && total != reportedSize)) {
                        throw InvalidSelection("The file is empty or incomplete.")
                    }
                    checkCancelled()
                }
            } catch (failure: Throwable) {
                runCatching { Files.deleteIfExists(target) }
                throw failure
            }
        }
    }
}
