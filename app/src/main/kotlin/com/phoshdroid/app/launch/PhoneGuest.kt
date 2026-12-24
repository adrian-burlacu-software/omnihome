package com.phoshdroid.app.launch

import android.content.Context
import com.phoshdroid.app.BuildConfig
import com.phoshdroid.app.ai.AgentChatPage
import com.phoshdroid.app.extraction.GuestImage
import com.phoshdroid.app.extraction.GuestImageInstaller
import com.phoshdroid.app.proot.ProotLinkStorage
import com.phoshdroid.app.proot.ProotService
import java.io.File

/** Called off main with WorkspaceResources.preparation held, through service reservation.
 * Only the first client may touch the overlay. Preserve its verified page in memory
 * so a later Agent attach never needs to trust HTML read from a live guest. */
internal object PhoneGuest {
    @Volatile var page: AgentChatPage? = null
        private set

    fun remember(source: GuestOverlaySource) {
        page = AgentChatPage(source)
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
        check(!DesktopUpdate(guest).pending && page != null) { "Waiting for Desktop to finish starting" }
        return guest
    }
}
