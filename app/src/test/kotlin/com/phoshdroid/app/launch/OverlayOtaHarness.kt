package com.phoshdroid.app.launch

import com.phoshdroid.app.launch.OverlayOtaException.Reason
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream

/**
 * The whole OTA path on the JVM: a signed release in, a verified bundle out, then the cold-start sync
 * into a guest directory. Nothing touches the network: the release assets come from [FakeFetcher].
 *
 * A test uses the `main` device through the forwarding members, or builds another one with [device] when
 * it needs several installs side by side (the two flavour lines, an app update).
 */
abstract class OverlayOtaHarness {
    @TempDir
    lateinit var work: File

    /** The key the first ring trusts ("A"); [signerB] is the one a rotation moves to. */
    protected val signer = OverlayOtaFixtures.keyPair()
    protected val signerB = OverlayOtaFixtures.keyPair()
    protected val verifier = OverlayReleaseVerifier(listOf(signer.public))
    protected val ringB = OverlayReleaseVerifier(listOf(signerB.public))
    protected val ringAB = OverlayReleaseVerifier(listOf(signer.public, signerB.public))

    protected fun fingerprint(pair: java.security.KeyPair) = OverlayTrust.fingerprint(pair.public)

    protected val apkFiles = mapOf(
        "etc/phoshdroid/start.sh" to "#!/bin/sh\necho apk start\n",
        "etc/phoshdroid/only-in-apk.sh" to "#!/bin/sh\necho apk only\n",
    )
    protected val apk = MapSource(apkFiles)

    protected val newFiles = mapOf(
        "etc/phoshdroid/start.sh" to "#!/bin/sh\necho ota start\n",
        "etc/phoshdroid/new.sh" to "#!/bin/sh\necho brand new\n",
    )

    class MapSource(private val files: Map<String, String>, override val origin: String = "apk") : GuestOverlaySource {
        override fun manifest(): List<GuestOverlay.Entry> = files.toSortedMap().map { (path, text) ->
            GuestOverlay.Entry(path, text.toByteArray().size.toLong(), OverlayOtaFixtures.sha256(text.toByteArray()))
        }

        override fun open(path: String): InputStream = ByteArrayInputStream(files.getValue(path).toByteArray())
    }

    class FakeFetcher : OverlayFetcher {
        val assets = HashMap<String, ByteArray>()
        val requested = ArrayList<String>()
        var failure: ((String) -> Exception?)? = null

        override fun open(name: String, maxBytes: Long): InputStream {
            requested += name
            failure?.invoke(name)?.let { throw it }
            val bytes = assets[name] ?: throw OverlayOtaException(Reason.NOT_PUBLISHED, "$name: HTTP 404")
            return ByteArrayInputStream(bytes)
        }
    }

    class Release(val bundle: ByteArray, val manifest: ByteArray, val signature: ByteArray, val versionCode: Int, val generation: Int) {
        val bundleName get() = "overlay-0.1.$versionCode-$versionCode.tar.zst"
    }

    /** What `ota 0.1.<versionCode> (generation <g>)` a cold start reports for [release]'s bundle. */
    protected fun origin(generation: Int, versionCode: Int = generation + 100) = "ota 0.1.$versionCode (generation $generation)"

    /**
     * A signed release. [versionCode] is only the label in the bundle's name and manifest: it defaults to
     * something unrelated to [generation] on purpose, since no decision may depend on it.
     */
    protected fun release(
        files: Map<String, String> = newFiles,
        generation: Int = 8,
        versionCode: Int = generation + 100,
        minApp: Int = 0,
        members: List<OverlayOtaFixtures.Member>? = null,
        key: java.security.PrivateKey = signer.private,
    ): Release {
        val bundle = OverlayOtaFixtures.tarZst(members ?: OverlayOtaFixtures.overlayMembers(files))
        val manifest = OverlayOtaFixtures.releaseJson(bundle, "0.1.$versionCode", versionCode, minApp, generation)
        return Release(bundle, manifest, OverlayOtaFixtures.sign(manifest, key), versionCode, generation)
    }

    /** One installed app plus its app-private overlay store and its guest directory. */
    inner class Device(name: String, var install: OverlayInstall) {
        val fetcher = FakeFetcher()
        private val dir = File(work, name).apply { mkdirs() }
        val guest = File(dir, "guest").apply { mkdirs() }
        val otaDir = File(dir, "ota")

        /** A new store object over the same directory is what a restart or an app update sees. */
        val store: OverlayOtaStore get() = OverlayOtaStore(otaDir)

        fun publish(release: Release, served: ByteArray = release.bundle) {
            fetcher.assets["overlay.json"] = release.manifest
            fetcher.assets["overlay.json.sig"] = release.signature
            fetcher.assets[release.bundleName] = served
        }

        fun updater(trust: OverlayReleaseVerifier = verifier) = OverlayOtaUpdater(store, trust, fetcher, install, clock = { 1_000L })

        fun coldStart(trust: OverlayReleaseVerifier = verifier): GuestOverlaySync.Result =
            GuestOverlaySync.run(guest, apk, store, trust, install)

        fun guestText(path: String) = File(guest, path).readText()

        fun appliedGeneration(trust: OverlayReleaseVerifier = verifier): Int? = store.resolve(trust, install)?.release?.generation

        fun highWater(trust: OverlayReleaseVerifier = verifier): Int = store.highWaterGeneration(trust)

        val highWaterFile get() = File(otaDir, OverlayOtaStore.HIGH_WATER)
    }

    protected val main by lazy { Device("main", OverlayInstall(versionCode = 107, baselineGeneration = 0)) }

    protected fun device(name: String, versionCode: Int, baselineGeneration: Int = 0) =
        Device(name, OverlayInstall(versionCode, baselineGeneration))

    protected fun failed(outcome: OverlayOtaUpdater.Outcome): OverlayOtaUpdater.Outcome.Failed =
        outcome as? OverlayOtaUpdater.Outcome.Failed ?: error("expected a failure, got $outcome")
}
