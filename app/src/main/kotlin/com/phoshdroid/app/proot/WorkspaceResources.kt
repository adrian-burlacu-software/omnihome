package com.phoshdroid.app.proot

import android.content.Context
import android.os.FileObserver
import android.util.Log
import com.phoshdroid.app.WebLinkBridge
import com.phoshdroid.app.launch.GuestRuntimeAccess
import com.phoshdroid.app.launch.RootBrokerPolicy
import com.phoshdroid.app.launch.SessionKind
import kotlinx.coroutines.sync.Mutex
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

/** One selected guest and one authenticated broker across all three service lifetimes.
 * The launch mutex serializes preparation through service reservation. No lock is held
 * for the duration of a session or while waiting for a process to exit. */
internal object WorkspaceResources {
    val preparation = Mutex()
    private val owners = mutableMapOf<Any, File>()
    private val links = mutableMapOf<Any, WebLinkBridge>()

    @Synchronized fun wakeBrowser() = links.values.firstNotNullOfOrNull { it.wake() }

    // Only the application context is stored and the last detach unregisters callbacks.
    @android.annotation.SuppressLint("StaticFieldLeak")
    private var environment: GuestEnvironmentSync? = null
    private var watcher: FileObserver? = null
    private var root: File? = null
    private var token: String? = null
    private var launchBroker: (() -> Process)? = null
    private var broker: Process? = null
    @Volatile private var retiring: Process? = null
    val draining get() = retiring?.isAlive == true
    val brokerRunning get() = synchronized(this) { broker?.isAlive == true }
    val attached get() = synchronized(this) { owners.isNotEmpty() }

    @Synchronized
    fun attach(context: Context, owner: Any, client: ProotCommandBuilder, share: Boolean, eager: Boolean,
               windowId: String? = null) {
        if (owner in owners) return
        val app = context.applicationContext
        val guest = GuestRuntimeAccess.selectedRoot(app)
        check(!draining && (root == null || guest == root)) { "Previous workspace is still stopping" }
        val tmp = File(app.filesDir, "usr/tmp")
        val directory = File(tmp, RootBrokerPolicy.DIR)
        val first = owners.isEmpty()
        owners[owner] = File(client.runtimeDir)
        if (first) {
            val builder = ProotCommandBuilder(app.applicationInfo.nativeLibraryDir,
                File(app.filesDir, "usr").path, guest.name, runtimeName = "omdroid-work")
            val runtime = File(builder.runtimeDir)
            token = RootBrokerAuth.writeFreshToken(runtime)
            root = guest
            check(!Files.isSymbolicLink(directory.toPath()))
            directory.mkdirs()
            Files.setPosixFilePermissions(directory.toPath(), PosixFilePermissions.fromString("rwx------"))
            launchBroker = {
                val command = RootBrokerAuth.buildBrokerCommand(builder.buildRootBrokerCommand(share), SessionKind.AI)
                val env = RootBrokerAuth.buildBrokerEnvironment(builder.buildHeadlessEnvironment(share), SessionKind.AI)
                ProcessBuilder(command).redirectErrorStream(true).apply {
                    RootBrokerAuth.SENSITIVE_TOKEN_ENV_KEYS.forEach { environment().remove(it) }
                    environment().putAll(env)
                    environment()["OMDROID_ROOTD_IDLE_TIMEOUT"] = RootBrokerPolicy.DESKTOP_IDLE_TIMEOUT_S.toString()
                }.start()
            }
            watcher = object : FileObserver(directory, CREATE or MOVED_TO or CLOSE_WRITE) {
                override fun onEvent(event: Int, path: String?) {
                    if (path == RootBrokerPolicy.WAKE_FILE) wake(directory)
                }
            }.also { it.startWatching() }
            File(directory, RootBrokerPolicy.WATCHER_FILE).writeText("1\n")
            environment = GuestEnvironmentSync(app, guest) { Log.i("ProotService", it) }.also { it.start() }
        }
        // Same secret in each private runtime. Recreating a client directory never
        // removes the broker's own token or changes a pending approval.
        RootBrokerAuth.installToken(File(client.runtimeDir), checkNotNull(token))
        if (com.phoshdroid.app.BuildConfig.HOME_ENABLED && File(client.runtimeDir).name != "omdroid-agent") {
            val bridge = WebLinkBridge(app, File(client.runtimeDir), windowId)
            runCatching { bridge.start() }.onSuccess { links[owner] = bridge }.onFailure {
                bridge.close()
                Log.w("Omdroid", "Web links unavailable for this session")
            }
        }
        if (eager) wake(directory)
    }

    @Synchronized
    private fun wake(directory: File) {
        if (owners.isEmpty()) return
        File(directory, RootBrokerPolicy.WAKE_FILE).delete()
        File(directory, RootBrokerPolicy.RECLAIM_FILE).delete()
        if (broker?.isAlive == true) return
        val process = try {
            launchBroker?.invoke() ?: return
        } catch (e: Exception) {
            Log.w("ProotService", "Broker start failed", e)
            return
        }
        broker = process
        Log.i("ProotService", "Workspace broker started")
        kotlin.concurrent.thread(name = "WorkspaceBroker") {
            runCatching {
                process.inputStream.use { stream ->
                    val bytes = ByteArray(4096)
                    while (stream.read(bytes) >= 0) { /* drain without retaining command output */ }
                }
            }
            val code = process.waitFor()
            synchronized(this) { if (broker === process) broker = null }
            Log.i("ProotService", "Workspace broker exited $code")
        }
    }

    @Synchronized
    fun detach(context: Context, owner: Any) {
        val runtime = owners.remove(owner) ?: return
        links.remove(owner)?.close()
        RootBrokerAuth.clearToken(runtime)
        if (owners.isNotEmpty()) return
        RootBrokerAuth.clearToken(File(context.filesDir, "usr/tmp/omdroid-work"))
        watcher?.stopWatching()
        watcher = null
        File(context.filesDir, "usr/tmp/omdroid-root/watcher").delete()
        environment?.stop()
        environment = null
        root = null
        token = null
        launchBroker = null
        val old = broker ?: return
        retiring = old
        broker = null
        ProcessStop.stopAsync("BrokerStop", JavaProcessStoppable(old), 3000, 3000) {
            Log.i("ProotService", "Workspace broker stopped ($it)")
        }
    }
}
