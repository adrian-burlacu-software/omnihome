package com.phoshdroid.app

import android.app.Application
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.phoshdroid.app.proot.HomeWindowService
import dev.omalauncher.wayland.OutputInfo
import dev.omalauncher.wayland.WaylandServer
import dev.omalauncher.wayland.WindowManagerHooks
import dev.omalauncher.wayland.XdgToplevel
import java.io.Closeable
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** Each document task owns a single Linux app. Android can replace the Activity
 * independently of this listener, the PRoot process, and all of its dialogs. */
internal class HomeWaylandSession : ViewModel(), WindowManagerHooks {
    data class State(
        val active: XdgToplevel? = null,
        val count: Int = 0,
        val preparing: Boolean = false,
        val waiting: Boolean = false,
        val error: String? = null,
        val ended: Boolean = false,
        val phase: SteamWindow.Phase? = null,
        val gePrompt: SteamWindow.GePrompt? = null,
        val geReplyFailed: Boolean = false,
        val closing: Boolean = false,
        val steamPad: SteamPad? = null,
    )

    val state = MutableStateFlow(State())
    private val main = Handler(Looper.getMainLooper())
    private val windows = mutableListOf<XdgToplevel>()
    var started = false
        private set
    var graphics = DirectGame.Graphics()
        private set
    private var owner: HomeWindowTasks.Owner? = null
    private var process: Closeable? = null
    private var presented = false
    private var footClose = false
    @Volatile private var gameDirectory: File? = null
    @Volatile private var stopped = false
    @Volatile private var listener: WaylandServer? = null

    /** A finished attempt has already released its process, socket and task owner.
     * A second tap must not start a second client or reuse an old runtime. */
    fun retry(app: Application, id: String, taskId: Int, output: OutputInfo, displayHz: Float = 0f) {
        if (!stopped || state.value.error == null || SteamWindow.appId(id) == null) return
        gameDirectory = null
        presented = false
        stopped = false
        started = false
        start(app, id, taskId, output, displayHz = displayHz)
    }

    fun start(app: Application, id: String, taskId: Int, output: OutputInfo, input: Uri? = null, displayHz: Float = 0f) {
        if (started) return
        started = true
        val game = SteamWindow.appId(id) != null
        // Snapshot once per attempt. Changing settings from another task must
        // never resize a live compositor or split the host and guest modes.
        val launch = GameGraphics.forLaunch(app, id, displayHz)
        graphics = launch.graphics
        val initial = if (game) graphics.outputInfo() else output
        val pad = SteamPad.forLaunch(id, DesktopController.steamInput)
        state.value = State(preparing = true, phase = if (game) SteamWindow.Phase.STARTING else null, steamPad = pad)
        val attempt = HomeWindowTasks.live.start(id, taskId)
        owner = attempt
        viewModelScope.launch {
            try {
                val handle = HomeWindowService.open(
                    app, id, { socket ->
                        if (game) gameDirectory = socket.parentFile
                        pad?.prepare(checkNotNull(socket.parentFile), viewModelScope)
                        bind(socket, app.cacheDir, initial, game)
                    }, { if (owner === attempt) exited(it) }, input, { presented }, launch,
                )
                if (stopped || owner !== attempt) {
                    handle.close()
                    return@launch
                }
                process = handle
                state.value = state.value.copy(preparing = false)
                if (game) {
                    watchGame(checkNotNull(gameDirectory), id)
                    return@launch
                }
                delay(25_000)
                if (!presented && !stopped) state.value = state.value.copy(waiting = true)
            } catch (cancelled: CancellationException) {
                stop()
                throw cancelled
            } catch (error: HomeMediaInput.InvalidSelection) {
                // The service has already discarded the runtime. No Wayland server or
                // process has started, so another selection can reuse this document.
                if (!stopped) {
                    owner?.release()
                    owner = null
                    started = false
                    state.value = State(error = error.message)
                }
            } catch (error: LinkageError) {
                fail("Wayland support could not load on this device.", error)
            } catch (error: Exception) {
                fail(error.message ?: "Linux could not start the app.", error)
            }
        }
    }

    // The outer compositor can draw black long before Steam creates a game.
    // A prompt must be operable even if a game has never been visible.
    private suspend fun watchGame(directory: File, id: String) {
        val pad = state.value.steamPad
        while (!stopped && gameDirectory === directory) {
            val next = withContext(Dispatchers.IO) {
                pad?.refresh(directory)
                SteamWindow.read(directory, id)
            }
            if (stopped || gameDirectory !== directory) return
            if (next != null && next != state.value.phase) {
                state.value = state.value.copy(
                    phase = next,
                    gePrompt = SteamWindow.GePrompt.forPhase(directory, id, next),
                    geReplyFailed = false,
                )
                if (presented && next.reveal) owner?.presented()
            }
            delay(if (next == SteamWindow.Phase.RUNNING) 900 else 300)
        }
    }

    fun answerGe(prompt: SteamWindow.GePrompt, accept: Boolean) {
        val current = state.value
        val directory = gameDirectory ?: return
        if (stopped || current.closing || current.gePrompt !== prompt) return
        // Clear both actions before the first suspension, including across rotation.
        state.value = current.copy(gePrompt = null, geReplyFailed = false)
        viewModelScope.launch {
            val sent = withContext(Dispatchers.IO) { prompt.answer(accept) }
            if (!sent && !stopped && gameDirectory === directory && state.value.phase == current.phase) {
                state.value = state.value.copy(gePrompt = prompt, geReplyFailed = true)
            }
        }
    }

    fun closeGame() {
        if (stopped || state.value.closing) return
        val directory = gameDirectory ?: return
        state.value = state.value.copy(closing = true)
        viewModelScope.launch {
            // Ask the guest to close its game window. Leave any save prompts usable.
            val sent = withContext(Dispatchers.IO) { SteamWindow.requestClose(directory) }
            if (sent) delay(8_000)
            if (!stopped && gameDirectory === directory) state.value = state.value.copy(closing = false)
        }
    }

    private fun bind(socket: File, cache: File, output: OutputInfo, game: Boolean) {
        val server = WaylandServer(socket.absolutePath, this, gameWindow = game)
        try {
            server.updateOutput(output)
            server.input.setKeymap(cache)
            server.start()
            synchronized(this) {
                if (stopped) throw CancellationException("Window closed")
                listener = server
            }
        } catch (error: Throwable) {
            server.close()
            throw error
        }
    }

    private fun fail(reason: String, error: Throwable) {
        Log.w("OmdroidWindow", "Standalone launch failed", error)
        exited(reason)
    }

    private fun exited(reason: String?) {
        if (stopped) return
        stop()
        state.value = when {
            // Foot propagates a shell SIGHUP as 1 when the user closes its sole window.
            footClose && presented -> State(ended = true)
            reason != null -> State(preparing = false, error = reason.take(280))
            gameDirectory != null -> State(ended = true)
            !presented -> State(preparing = false, error = "The app exited before drawing a window.")
            else -> State(ended = true)
        }
    }

    fun firstFrame() {
        if (stopped) return
        if (!presented && state.value.phase?.reveal != false) owner?.presented()
        presented = true
        if (state.value.waiting) state.value = state.value.copy(waiting = false)
    }

    override fun toplevelCreated(toplevel: XdgToplevel) {
        main.post {
            if (stopped || toplevel.client.server !== listener || toplevel.surface.destroyed || toplevel in windows) return@post
            footClose = false
            windows.add(toplevel)
            activate(toplevel)
        }
    }

    override fun toplevelDestroyed(toplevel: XdgToplevel) {
        main.post {
            if (stopped || !windows.remove(toplevel)) return@post
            if (state.value.active === toplevel) activate(windows.lastOrNull())
            else state.value = state.value.copy(count = windows.size)
            if (windows.isEmpty() && presented && gameDirectory == null) {
                // A null wl_surface attachment can briefly unmap and remap a dialog.
                viewModelScope.launch {
                    delay(1_200)
                    if (!stopped && windows.isEmpty()) exited(null)
                }
            }
        }
    }

    private fun activate(window: XdgToplevel?) {
        val previous = state.value.active
        if (previous != null && previous !== window) {
            val server = previous.client.server
            synchronized(server) {
                if (!previous.surface.destroyed && previous in windows) {
                    val out = server.output
                    previous.configure(out.widthPx / out.scale, out.heightPx / out.scale, false)
                }
                server.input.setKeyboardFocus(null)
            }
        }
        state.value = state.value.copy(active = window, count = windows.size)
    }

    fun cycle() {
        if (windows.size > 1) activate(windows[(windows.indexOf(state.value.active) + 1) % windows.size])
    }

    fun closeWindow() {
        val window = state.value.active ?: return
        footClose = windows.size == 1 && window.appId == "foot"
        synchronized(window.client.server) { window.close() }
    }

    private fun stop() {
        state.value.steamPad?.close()
        owner?.release()
        owner = null
        val server = synchronized(this) {
            stopped = true
            listener.also { listener = null }
        }
        server?.close()
        process?.close()
        process = null
        windows.clear()
    }

    override fun onCleared() {
        stop()
    }
}
