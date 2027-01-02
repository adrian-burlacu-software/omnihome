package com.phoshdroid.app.proot

import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import com.phoshdroid.app.BuildConfig
import com.phoshdroid.app.GameRenderer
import com.phoshdroid.app.GameGraphics
import com.phoshdroid.app.SteamWindow
import com.phoshdroid.app.extraction.GuestImage
import com.phoshdroid.app.extraction.GuestImageInstaller
import com.phoshdroid.app.launch.GameRuntime
import com.phoshdroid.app.launch.GpuModeRule
import com.phoshdroid.app.launch.HostRuntimeUpdate
import com.phoshdroid.app.HomeActivity
import com.phoshdroid.app.HomeMediaInput
import com.phoshdroid.app.PhoshdroidApp
import com.phoshdroid.app.launch.PhoneGuest
import com.phoshdroid.app.launch.SessionPrep
import com.phoshdroid.app.settings.PhoshdroidPreferences
import com.phoshdroid.app.storage.ShareRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File

/** A Recents task owns one client. The last task to exit releases the foreground service. */
class HomeWindowService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var latestStart = 0
    private var clients = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStart = startId
        val client = pending.remove(intent?.getIntExtra(TICKET, 0))
        val notification = NotificationCompat.Builder(this, PhoshdroidApp.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setContentTitle("Omdroid · Linux apps")
            .setContentText("Use Recents to switch or close Linux windows")
            .setOnlyAlertOnce(true)
            .setOngoing(true)
        val home = Intent.makeMainActivity(ComponentName(this, HomeActivity::class.java))
        notification.setContentIntent(PendingIntent.getActivity(this, NOTIFICATION, home, PendingIntent.FLAG_IMMUTABLE))
        try {
            startForeground(NOTIFICATION, notification.build())
        } catch (e: Exception) {
            client?.ready?.completeExceptionally(e)
            if (clients == 0) stopSelfResult(startId)
            return START_NOT_STICKY
        }
        if (client == null) {
            if (clients == 0) stopSelfResult(startId)
            return START_NOT_STICKY
        }

        clients++
        active++
        client.job = scope.launch {
            val error = try {
                val code = withContext(Dispatchers.IO) { runWindow(client) }
                windowExitReason(client.id, code, client.presented())
            } catch (e: Throwable) {
                if (e !is Exception && e !is LinkageError) throw e
                if (client.ready.completeExceptionally(e)) return@launch
                "Linux app stopped"
            } finally {
                active--
                if (--clients == 0) stopSelfResult(latestStart)
            }
            client.onExit?.invoke(error)
        }
        return START_NOT_STICKY
    }

    private suspend fun runWindow(client: Client): Int {
        val prefix = File(filesDir, "usr")
        val appId = SteamWindow.appId(client.id)
        val name = SessionPrep.newWindowRuntime()
        val runtime = SessionPrep(File(prefix, "tmp"), name)
        var prepared = false
        try {
            val requestedAt = SystemClock.elapsedRealtime()
            val acquiredAt: Long
            val (builder, share, gameRuntime) = WorkspaceResources.preparation.withLock {
                acquiredAt = SystemClock.elapsedRealtime()
                check(!WorkspaceResources.draining) { "Previous workspace is stopping" }
                val root = PhoneGuest.prepare(applicationContext)
                currentCoroutineContext().ensureActive()
                runtime.prepare(keepXServer = true, sharedLive = ProotService.hasLiveProcesses())
                prepared = true
                if (appId != null) {
                    check(File(prefix, "tmp/$name/tmp").mkdir()) { "Cannot create game workspace" }
                }
                if (windowNeedsAudio(client.id)) {
                    // A game or media window can be the first audio session after an APK upgrade.
                    val manifest = assets.open(HostRuntimeUpdate.MANIFEST_ASSET).use(HostRuntimeUpdate.Manifest::read)
                    HostRuntimeUpdate(File(filesDir, "host-runtime")).prepare(manifest, { assets.open("bootstrap.bin") }) { stream, target ->
                        GuestImageInstaller.installFresh(target, GuestImage("bootstrap.bin", BuildConfig.VERSION_CODE.toLong()), { stream })
                    }
                    WorkspaceAudio.acquire(this, client)
                }
                val resolvedRuntime = if (appId != null) GameRuntime.effective(this, root.name) else GameRuntime.PROOT
                val builder = ProotCommandBuilder(
                    applicationInfo.nativeLibraryDir,
                    prefix.path,
                    root.name,
                    runtimeName = name,
                    gameRuntime = resolvedRuntime,
                )
                val share = ShareRule.resolve(PhoshdroidPreferences(this).bindSdcardMode, Environment.isExternalStorageManager())
                WorkspaceResources.attach(this, client, builder, share, eager = false, windowId = client.id)
                Triple(builder, share, resolvedRuntime)
            }
            // attach() reserves the workspace and this runtime while the picker provider
            // streams its file. Other tasks can still launch and reuse the same guest.
            val preparedAt = SystemClock.elapsedRealtime()
            client.input?.let { uri ->
                val media = checkNotNull(HomeMediaInput.forApp(client.id))
                media.copy(contentResolver, uri, File(builder.runtimeDir))
                client.input = null
            }
            currentCoroutineContext().ensureActive()
            client.bind(File(builder.runtimeDir, ProotCommandBuilder.WINDOW_SOCKET))
            currentCoroutineContext().ensureActive()
            val (command, env) = if (appId == null) {
                builder.buildWindowCommand(client.id, share) to builder.buildWindowEnvironment(share)
            } else {
                val preference = PhoshdroidPreferences(this).gpuMode
                val gpu = GpuModeRule.resolveGame(preference)
                val argv = if (client.id == SteamWindow.POWDER) {
                    val mode = getSharedPreferences("home", MODE_PRIVATE).getString(GameRenderer.PREFERENCE, null)
                    builder.buildPowderCommand(GameRenderer.saved(mode), share)
                } else builder.buildGameCommand(appId, client.launch.graphics, share, client.launch.compatibility)
                argv to builder.buildGameEnvironment(share, gpu, GpuModeRule.source(preference), client.launch.graphics)
            }
            val process = ProcessBuilder(command).apply {
                directory(prefix)
                environment().clear()
                environment().putAll(env)
                redirectErrorStream(true)
                redirectOutput(File("/dev/null"))
            }.start()
            Log.d("OmdroidHome", "Window process started, runtime=${gameRuntime.wire} wait=${acquiredAt - requestedAt}ms " +
                "prepare=${preparedAt - acquiredAt}ms spawn=${SystemClock.elapsedRealtime() - preparedAt}ms")
            client.ready.complete(Unit)
            return process.awaitWindowExit()
        } finally {
            if (prepared) {
                WorkspaceAudio.release(client)?.let {
                    ProcessStop.stopAsync(it.name, it.process, 2_000, 2_000) { result ->
                        Log.i("OmdroidAudio", "Workspace audio stopped ($result)")
                    }
                }
                runCatching { runtime.removeWindowRuntime() }
                    .onFailure { Log.w("OmdroidHome", "Window runtime cleanup failed", it) }
                WorkspaceResources.detach(this, client)
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private class Client(
        val id: String,
        val bind: (File) -> Unit,
        var onExit: ((String?) -> Unit)?,
        var input: Uri?,
        val presented: () -> Boolean,
        val launch: GameGraphics.Launch,
    ) : Closeable {
        val ready = CompletableDeferred<Unit>()
        var job: Job? = null
        override fun close() {
            onExit = null
            job?.cancel()
        }
    }

    companion object {
        private const val TICKET = "window"
        private const val NOTIFICATION = 6
        private var nextTicket = 0
        private val pending = mutableMapOf<Int, Client>()

        @Volatile private var active = 0
        internal val running get() = active != 0

        /** Main thread. Only an in-process request can provide a compositor or start a process.
         * The bind callback runs on IO and must have the socket listening before returning. */
        internal suspend fun open(
            context: Context,
            id: String,
            bind: (File) -> Unit,
            onExit: (String?) -> Unit,
            input: Uri?,
            presented: () -> Boolean,
            launch: GameGraphics.Launch,
        ): Closeable {
            check(Looper.myLooper() == Looper.getMainLooper())
            require(ProotCommandBuilder.WINDOW_ID.matches(id) || SteamWindow.appId(id) != null) { "Invalid Linux app ID" }
            require((input != null) == (HomeMediaInput.forApp(id) != null)) { "Invalid media selection" }
            val ticket = ++nextTicket
            val client = Client(id, bind, onExit, input, presented, launch)
            pending[ticket] = client
            try {
                val intent = Intent(context, HomeWindowService::class.java).putExtra(TICKET, ticket)
                checkNotNull(context.startForegroundService(intent)) { "Linux window service unavailable" }
                client.ready.await()
                return client
            } catch (e: Exception) {
                client.close()
                throw e
            } finally {
                pending.remove(ticket)
            }
        }
    }
}

/** Games and audio-capable media windows share the host PulseAudio server; silent tools stay cheap. */
internal fun windowNeedsAudio(id: String): Boolean =
    SteamWindow.appId(id) != null || HomeMediaInput.forApp(id)?.usesAudio == true

/** Only trust fixed launcher statuses before the first frame. Never show guest stderr. */
internal fun windowExitReason(id: String, code: Int, presented: Boolean): String? = when {
    id == SteamWindow.POWDER && code != 0 -> "The Powder Toy could not open. Check the download or choose another renderer."
    SteamWindow.appId(id) != null -> SteamWindow.failure(code)
    code == 0 -> null
    presented -> "Linux app exited with status $code"
    code == 72 && id == "Docker.desktop" -> "This guest has no Docker service or Docker client."
    code == 73 && id == "qvidcap.desktop" -> "Video capture requires a Linux video device that Android has not exposed."
    code == 74 -> "This app could not start on the standalone display."
    code == 75 && HomeMediaInput.forApp(id) != null -> "The selected file is unavailable.\n\n${HomeMediaInput.NOTICE}"
    code == 76 -> "Linux app no longer installed or visible."
    else -> "Linux app exited with status $code"
}

/** Keep the workspace reserved even if the app outlives both stop timeouts. IO only. */
internal suspend fun Process.awaitWindowExit(): Int = try {
    runInterruptible { waitFor() }
} finally {
    if (isAlive) {
        ProcessStop.stop(JavaProcessStoppable(this), termWaitMs = 2_000, killWaitMs = 2_000)
        if (isAlive) waitFor()
    }
}
