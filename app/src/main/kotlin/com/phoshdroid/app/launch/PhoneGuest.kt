package com.phoshdroid.app.launch

import android.content.Context
import android.util.Log
import com.phoshdroid.app.BuildConfig
import com.phoshdroid.app.ai.AgentChatPage
import com.phoshdroid.app.extraction.GuestImage
import com.phoshdroid.app.extraction.GuestImageInstaller
import com.phoshdroid.app.proot.ProotLinkStorage
import com.phoshdroid.app.proot.ProotService
import com.phoshdroid.app.proot.WorkspaceResources
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Called off main with WorkspaceResources.preparation held, through service reservation.
 * Only the first client may touch the overlay. Preserve its verified page in memory
 * so a later Agent attach never needs to trust HTML read from a live guest. */
internal object PhoneGuest {
    @Volatile private var pinnedPage: Lazy<AgentChatPage>? = null
    val page: AgentChatPage? get() = pinnedPage?.value

    fun remember(source: GuestOverlaySource) {
        pinnedPage = pinPage(source)
    }

    // Only immutable APK assets can be opened later. Snapshot a downloaded
    // page now, while the overlay lock still protects the verified source.
    internal fun pinPage(source: GuestOverlaySource): Lazy<AgentChatPage> =
        if (source is GuestOverlayAssets) lazy { AgentChatPage(source) } else lazyOf(AgentChatPage(source))

    private val attemptedWarmup = AtomicBoolean()

    /** One speculative read per Home process. Never queue behind a real launch. */
    suspend fun prewarm(context: Context) {
        if (!attemptedWarmup.compareAndSet(false, true)) return
        withContext(Dispatchers.IO) {
            val preparation = WorkspaceResources.preparation
            if (!preparation.tryLock()) return@withContext
            try {
                if (ProotService.hasLiveProcesses() || ProotService.isRunning()) return@withContext
                val started = System.nanoTime()
                val app = context.applicationContext
                val bytes = GuestRuntimeAccess.warmInstalledFiles(app) {
                    ensureActive()
                    !ProotService.isRunning() && System.nanoTime() - started < 80_000_000L
                } ?: return@withContext
                Log.d("OmdroidHome", "Read ahead $bytes bytes for Linux windows")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Read-ahead is optional. A real launch rechecks everything.
                return@withContext
            } finally {
                preparation.unlock()
            }
            // Parsing immutable APK data doesn't need the workspace mutex.
            try {
                GuestOverlayAssets(context.applicationContext.assets).manifest()
            } catch (_: Exception) {
                // Failed reads are never cached.
            }
        }
    }

    fun prepare(context: Context): File {
        if (ProotService.hasLiveProcesses()) return join(context)
        val prefix = File(context.filesDir, "usr")
        if (!File(prefix, ".extraction_complete").isFile) {
            check(GuestImageInstaller.installFresh(prefix,
                GuestImage("bootstrap.bin", BuildConfig.VERSION_CODE.toLong()),
                { context.assets.open("bootstrap.bin") })) { "Could not extract the host prefix" }
        }
        val guest = GuestRuntimeAccess.selectedRoot(context)
        if (!File(guest, ".extraction_complete").isFile) GuestRuntimeAccess.prepareFreshRoot(context, guest)
        check(GuestRuntimeAccess.matchesTarget(context) && !GuestRuntimeAccess.pending(context)) {
            "Open Desktop to finish the Linux update"
        }
        GuestRuntimeAccess.prepareImageOverlays(context, guest)
        DesktopUpdate(guest).recover()
        ProotLinkStorage.prepare(guest)
        OverlayOta.syncGuest(context, guest, ::remember)
        OverlayOta.maybeAutoCheck(context)
        return join(context)
    }

    fun join(context: Context): File {
        val guest = checkNotNull(GuestRuntimeAccess.availableRoot(context)) { "Open Desktop to finish the Linux update" }
        check(!DesktopUpdate(guest).pending && pinnedPage != null) { "Waiting for Desktop to finish starting" }
        return guest
    }
}
