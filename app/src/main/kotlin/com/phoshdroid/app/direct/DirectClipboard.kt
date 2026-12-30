package com.phoshdroid.app.direct

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File

/**
 * Omnihome: Android's clipboard and the desktop's, on direct display. There is no X server in the
 * app to hold a selection, so the text crosses through two files in the guest's runtime dir, where
 * the guest's helper (complete/omnihome-clipboard.py) meets it:
 *
 * - `omnihome-clip-in`, Android to desktop: written when Android's clipboard changes while the
 *   desktop has focus (Android lets only the focused app read it), by temp name and rename.
 * - `omnihome-clip-out`, desktop to Android: the helper writes each new desktop selection's text;
 *   it goes onto Android's clipboard.
 *
 * A text equal to the last one carried either way is dropped, so nothing echoes back.
 */
object DirectClipboard {
    private const val IN_NAME = "omnihome-clip-in"
    private const val OUT_NAME = "omnihome-clip-out"
    private const val MAX_BYTES = 1 shl 20

    private val main = Handler(Looper.getMainLooper())
    private var runtimeDir: File? = null
    private var observer: FileObserver? = null
    private var appContext: Context? = null
    private var listener: ClipboardManager.OnPrimaryClipChangedListener? = null

    @Volatile private var last: String? = null

    /** The session's runtime dir is up: carry text both ways until [stop]. */
    @Synchronized
    fun start(
        context: Context,
        runtime: File,
    ) {
        stop()
        val app = context.applicationContext
        appContext = app
        runtimeDir = runtime
        last = null
        observer =
            object : FileObserver(runtime, MOVED_TO or CLOSE_WRITE) {
                override fun onEvent(
                    event: Int,
                    path: String?,
                ) {
                    if (path == OUT_NAME) fromDesktop(File(runtime, OUT_NAME))
                }
            }.also { it.startWatching() }
        val clipboard = app.getSystemService(ClipboardManager::class.java)
        listener = ClipboardManager.OnPrimaryClipChangedListener { fromAndroid() }.also { clipboard.addPrimaryClipChangedListener(it) }
    }

    @Synchronized
    fun stop() {
        observer?.stopWatching()
        observer = null
        listener?.let { appContext?.getSystemService(ClipboardManager::class.java)?.removePrimaryClipChangedListener(it) }
        listener = null
        runtimeDir = null
    }

    /**
     * Android's clipboard to the desktop, when it holds new text. Readable only while one of the
     * app's windows has focus: the desktop calls this when it gains focus, as well as on change.
     */
    fun fromAndroid() {
        val dir = runtimeDir ?: return
        val app = appContext ?: return
        val text =
            runCatching {
                app.getSystemService(ClipboardManager::class.java).primaryClip
                    ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(app)?.toString()
            }.getOrNull() ?: return
        if (text.isEmpty() || text == last || text.toByteArray().size > MAX_BYTES) return
        last = text
        runCatching {
            val tmp = File(dir, ".$IN_NAME.tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(File(dir, IN_NAME))) tmp.delete()
        }.onFailure { Log.w("Phoshdroid", "clipboard: could not hand text to the desktop", it) }
    }

    private fun fromDesktop(file: File) {
        val text = runCatching { file.readText() }.getOrNull() ?: return
        if (text.isEmpty() || text == last) return
        last = text
        main.post {
            runCatching {
                appContext?.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Omnihome", text))
            }.onFailure { Log.w("Phoshdroid", "clipboard: Android refused the desktop's text", it) }
        }
    }
}
