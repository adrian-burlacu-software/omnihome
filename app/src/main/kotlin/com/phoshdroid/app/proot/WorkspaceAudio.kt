package com.phoshdroid.app.proot

import android.content.Context
import android.util.Log
import com.phoshdroid.app.launch.HostRuntimeUpdate
import java.io.File

/** Desktop and games use the same local PulseAudio endpoint. Only the last
 * owner retires it. A new generation waits off the UI thread for port release. */
internal class AudioOwners {
    private val owners = mutableSetOf<Any>()
    private var active: NativeAudio? = null
    private var previous: NativeAudio? = null

    @Synchronized fun acquire(owner: Any, create: () -> NativeAudio, start: (NativeAudio, NativeAudio?) -> Unit) {
        if (!owners.add(owner) || active != null) return
        val server = create()
        active = server
        start(server, previous)
    }

    @Synchronized fun release(owner: Any): NamedStoppable? {
        if (!owners.remove(owner) || owners.isNotEmpty()) return null
        val server = active ?: return null
        active = null
        previous = server
        return server.retire()
    }
}

internal object WorkspaceAudio {
    private val owners = AudioOwners()
    fun acquire(context: Context, owner: Any) {
        val app = context.applicationContext
        owners.acquire(owner, { NativeAudio(File(app.filesDir, "audio")) { Log.i("OmdroidAudio", it) } }) { server, old ->
            Thread({
                try {
                    if (old?.isAlive == true && !old.waitFor(8_000)) {
                        Log.w("OmdroidAudio", "Previous audio output is still stopping")
                        return@Thread
                    }
                    val manifest = app.assets.open(HostRuntimeUpdate.MANIFEST_ASSET).use(HostRuntimeUpdate.Manifest::read)
                    server.start(HostRuntimeUpdate(File(app.filesDir, "host-runtime")).installed(manifest))
                } catch (e: Exception) {
                    Log.w("OmdroidAudio", "Native audio startup failed", e)
                }
            }, "NativeAudioStart").start()
        }
    }

    fun release(owner: Any) = owners.release(owner)
}
