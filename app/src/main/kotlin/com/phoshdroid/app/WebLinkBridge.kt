package com.phoshdroid.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.widget.Toast
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.util.UUID
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** A session-private endpoint across the PRoot boundary. Neither direction accepts
 * arbitrary commands or exposes a listener on the network. */
internal class WebLinkBridge(
    private val app: Context,
    private val runtime: File,
    private val windowId: String?,
) {
    private val main = Handler(Looper.getMainLooper())
    private val session = Any()
    private val desktop = runtime.name == "omarchy-runtime"
    private val outbound = WebLinkSettings.sending(app)
    @Volatile private var running = false
    private var server: LocalServerSocket? = null

    fun start() {
        if (outbound) listen()
    }

    private fun listen() {
        val name = "omdroid.web.${UUID.randomUUID()}"
        val listener = LocalServerSocket(name)
        server = listener
        check(Files.isDirectory(runtime.toPath(), NOFOLLOW_LINKS))
        Files.write(runtime.toPath().resolve("omdroid-web"), name.toByteArray(), CREATE_NEW, NOFOLLOW_LINKS)
        if (outbound) Files.createFile(runtime.toPath().resolve("omdroid-web-out"))
        running = true
        thread(name = "WebLinks", isDaemon = true) {
            while (running) {
                val socket = try { listener.accept() } catch (_: Exception) { break }
                // A malformed message or a client closing its window must not stop the listener.
                runCatching { socket.use { serve(it) } }
            }
        }
    }

    fun close() {
        running = false
        server?.let {
            runCatching { Os.shutdown(it.fileDescriptor, OsConstants.SHUT_RDWR) }
            runCatching { it.close() }
        }
        server = null
    }

    private fun serve(socket: LocalSocket) {
        if (!running || socket.peerCredentials.uid != Process.myUid()) return
        socket.soTimeout = 2000
        val input = DataInputStream(socket.inputStream)
        val output = DataOutputStream(socket.outputStream)
        val size = input.readInt()
        if (size == 0) {
            // The desktop watcher sends a pull only after a successful Android handover.
            if (!desktop || !running || !WebLinkSettings.receiving(app)) return
            val bytes = WebLinkActivity.inbox.take(session)?.toByteArray() ?: return
            output.writeInt(bytes.size)
            output.write(bytes)
            return
        }
        if (!outbound || size !in 1..WebLink.MAX_BYTES) return
        val bytes = ByteArray(size)
        input.readFully(bytes)
        val url = WebLink.parse(bytes.decodeToString(throwOnInvalidSequence = true)) ?: return
        val deadline = SystemClock.elapsedRealtime() + 2000
        val task = FutureTask {
            val activity = WorkspaceRouting.linkSource(runtime.name, windowId)
            running && activity != null && SystemClock.elapsedRealtime() < deadline &&
                WebLinkSettings.sending(app) && openAndroid(activity, Uri.parse(url.toString()))
        }
        main.post(task)
        try {
            output.writeByte(if (task.get(2200, TimeUnit.MILLISECONDS)) 1 else 0)
        } finally {
            task.cancel(false)
        }
    }

    fun wake(): Any? = runCatching {
        if (!desktop) return null
        val tmp = runtime.parentFile ?: return null
        if (listOf(tmp.parentFile, tmp, runtime).any { !Files.isDirectory(it.toPath(), NOFOLLOW_LINKS) }) return null
        // Receiving may have been enabled while this desktop was already running.
        if (!running) {
            runCatching { listen() }.onFailure { close() }.getOrThrow()
        }
        session.takeIf { File(runtime, "open-web-link").createNewFile() }
    }.getOrNull()

    companion object {
        fun deliver(activity: Activity, ticket: String, wake: () -> Any?) {
            val inbox = WebLinkActivity.inbox
            if (!WebLinkSettings.receiving(activity) || !inbox.publish(ticket, wake)) {
                inbox.cancel(ticket)
                Toast.makeText(activity, "Could not send this link. Share it again from Android.", Toast.LENGTH_LONG).show()
                return
            }
            val app = activity.applicationContext
            Handler(Looper.getMainLooper()).postDelayed({
                if (inbox.expireDelivery()) {
                    Toast.makeText(app, "Omarchy did not collect the link. Please try again.", Toast.LENGTH_LONG).show()
                }
            }, WebLinkInbox.DELIVERY_MS)
        }

        /** Preserve an external Android default. When Omdroid is the default,
         * offer only other apps, never route the link back into this APK. */
        @Suppress("DEPRECATION")
        private fun openAndroid(activity: Activity, uri: Uri): Boolean = runCatching {
            val view = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
            val pm = activity.packageManager
            val flags = PackageManager.MATCH_DEFAULT_ONLY
            // Android may omit every other browser from the normal query if
            // this APK owns the browser role. MATCH_ALL recovers those choices.
            val preferred = pm.resolveActivity(view, flags)?.activityInfo
            val targets = pm.queryIntentActivities(view, flags or PackageManager.MATCH_ALL or PackageManager.GET_RESOLVED_FILTER)
                .filter { it.activityInfo.exported && it.activityInfo.packageName != activity.packageName }
            val external = targets.firstOrNull {
                it.activityInfo.packageName == preferred?.packageName && it.activityInfo.name == preferred.name
            }
            val choices = if (external != null) listOf(external) else targets
                .filter { it.filter?.countDataAuthorities() == 0 }.distinctBy { it.activityInfo.packageName }
            fun open(index: Int) {
                val target = choices[index].activityInfo
                activity.startActivity(view.setClassName(target.packageName, target.name)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            when (choices.size) {
                0 -> return false
                1 -> open(0)
                else -> {
                    val labels = choices.map { "${it.loadLabel(pm)}\n${it.activityInfo.packageName}" }
                    AlertDialog.Builder(activity).setTitle("Open in Android")
                        .setItems(labels.toTypedArray()) { _, index ->
                            runCatching { open(index) }.onFailure {
                                Toast.makeText(activity, "Browser unavailable.", Toast.LENGTH_SHORT).show()
                            }
                        }
                        .setNegativeButton("Cancel", null).show()
                }
            }
            true
        }.getOrDefault(false)
    }
}
