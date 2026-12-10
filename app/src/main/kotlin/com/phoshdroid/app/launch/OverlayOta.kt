package com.phoshdroid.app.launch

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.phoshdroid.app.BuildConfig
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * The Android edge of the overlay OTA: where the store lives, which key is trusted, which release URL is
 * asked, and the two entry points the app uses, the cold-start sync ([syncGuest]) and the check
 * ([checkNow], [maybeAutoCheck]). The decisions are in [OverlayOtaStore], [OverlayOtaUpdater] and
 * [GuestOverlaySync], which run on the JVM in the unit tests.
 */
object OverlayOta {
    /**
     * A dedicated rolling release, not `/releases/latest`: GitHub's "latest" skips pre-releases and every
     * Omdroid release is one. `rootfs/pack-overlay.sh` prints the upload command for this tag.
     * Omnihome: this app's own repository (BuildConfig.UPDATE_REPO), never upstream's, whose bundles carry
     * Omdroid's guest scripts.
     */
    val RELEASE_BASE_URL = "https://github.com/${BuildConfig.UPDATE_REPO}/releases/download/overlay-ota/"

    const val PREFS = "phoshdroid_prefs"
    const val PREF_CHECK = "overlay_ota_check"
    const val PREF_AUTO = "overlay_ota_auto"

    private const val TAG = "Phoshdroid"
    private val running = AtomicBoolean(false)

    @Volatile private var cachedVerifier: OverlayReleaseVerifier? = null

    /**
     * What overlay decisions know about this APK: its `versionCode` (only the `minAppVersionCode` floor
     * reads it) and the generation of the overlay it carries (the only number that orders overlays).
     */
    val install: OverlayInstall
        get() = OverlayInstall(BuildConfig.VERSION_CODE, BuildConfig.OVERLAY_BASELINE_GENERATION)

    fun store(context: Context): OverlayOtaStore = OverlayOtaStore(File(context.filesDir, "overlay-ota"))

    /** No key (a missing or unusable asset) means no verifier trusts anything: the feature is simply off. */
    fun verifier(context: Context): OverlayReleaseVerifier = cachedVerifier ?: synchronized(this) {
        cachedVerifier ?: OverlayReleaseVerifier(
            try {
                context.assets.open(OverlayTrust.PUBLIC_KEY_ASSET).use(OverlayTrust::parseKeys)
            } catch (e: Exception) {
                android.util.Log.w(TAG, "overlay-ota: no usable signing key (${e.message}); updates are off")
                emptyList()
            },
        ).also { cachedVerifier = it }
    }

    /** The cold-start sync: the verified downloaded overlay when its generation is above this APK's, else the APK's. */
    fun syncGuest(context: Context, guestRoot: File): GuestOverlaySync.Result {
        val store = store(context)
        val result = GuestOverlaySync.run(
            guestRoot = guestRoot,
            apk = GuestOverlayAssets(context.assets),
            ota = store,
            verifier = verifier(context),
            install = install,
            log = { android.util.Log.i(TAG, it) },
        )
        result.fellBackBecause?.let { store.recordStatus(System.currentTimeMillis(), "Downloaded guest scripts were dropped: $it. Using the app's own.") }
        return result
    }

    /** One check, on the caller's thread (not the main one). Null when a check is already running. */
    fun checkNow(context: Context): OverlayOtaUpdater.Outcome? {
        if (!running.compareAndSet(false, true)) return null
        try {
            return OverlayOtaUpdater(
                store = store(context),
                verifier = verifier(context),
                fetcher = HttpOverlayFetcher(RELEASE_BASE_URL),
                install = install,
                log = { android.util.Log.i(TAG, it) },
            ).check()
        } finally {
            running.set(false)
        }
    }

    /**
     * The optional check at start: off unless the user turned it on, never more often than every six
     * hours, only on an unmetered network (the bundle is ~22 MB), on its own thread, and without
     * touching the launch. A downloaded bundle is used from the next cold start.
     */
    fun maybeAutoCheck(context: Context) {
        val app = context.applicationContext
        if (!app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(PREF_AUTO, false)) return
        if (!verifier(app).hasTrustRoot) return
        if (!OverlayOtaStatus.autoCheckDue(store(app).lastStatus(), System.currentTimeMillis())) return
        if (!onUnmeteredNetwork(app)) return
        thread(name = "overlay-ota-check", isDaemon = true) {
            try {
                checkNow(app)
            } catch (e: Exception) {
                android.util.Log.w(TAG, "overlay-ota: automatic check failed: ${e.message}")
            }
        }
    }

    /** The settings entry's summary: what is active, and what the last check said. */
    fun summary(context: Context): String {
        val store = store(context)
        val applied = store.resolve(verifier(context), install)
        return OverlayOtaStatus.summary(applied?.release, BuildConfig.VERSION_NAME, store.lastStatus(), System.currentTimeMillis())
    }

    private fun onUnmeteredNetwork(context: Context): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }
}
