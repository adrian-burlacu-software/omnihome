package com.phoshdroid.app.launch

import android.content.res.AssetManager
import java.io.File
import java.io.InputStream

/**
 * The prefix-state seed the Agent APK carries: the agent instructions' prefilled KV state, baked on
 * a workstation by `docs/omarchy/tools/bake-prefix-state.py` and written into the guest once per
 * seed version, so the FIRST engine start of an install restores it instead of prefilling 982
 * tokens (measured: 95.2 s cold against 6.2 s from saved state on the Galaxy Z Fold).
 *
 * The guest entry point (`ai/omdroid-prefix-state.sh`) links the seed into
 * `~/.cache/omdroid/engine-kv/prefix-<key>-<digest>.bin` when the key it computes matches the one in
 * the seed's manifest, so nothing here decides whether the seed is valid for a launch: this object
 * only puts the file where the guest can find it.
 *
 * Two properties matter:
 * - the copy is write-once per seed version. [GuestOverlay.sync] records size, mtime and digest in
 *   its own state file ([STATE_FILE]), so a later start stats the file and skips the 290 MB;
 * - the guest path is fixed per catalogue model, so a new release overwrites the previous seed for
 *   that model instead of accumulating one 290 MB file per bake.
 */
object GuestPrefixSeed {
    /** Asset directory the staged seed fills; guest paths start after it. */
    const val ASSET_ROOT = "guest-prefix-seed"

    /** The manifest listing the guest paths, sizes and digests (same format as the overlay one). */
    const val MANIFEST_ASSET = "guest-prefix-seed.manifest"

    /** Guest-relative directory the seed is installed into, one subdirectory per catalogue model. */
    const val GUEST_DIR = "home/omarchy/.cache/omdroid/engine-kv-seed"

    /**
     * Where one guest path lives inside the APK: its path below [GUEST_DIR].
     *
     * Android's asset merger skips any directory whose name starts with a dot, and [GUEST_DIR] runs
     * through `.cache`, so the asset tree keeps only `<model>/prefix.bin` and this maps the guest
     * path back to it. Staging the guest path verbatim ships a manifest whose files are not in the
     * APK - measured: the manifest arrived, the 290 MB seed did not.
     */
    fun assetPath(guestPath: String): String = guestPath.removePrefix("$GUEST_DIR/")

    /** Its own record, so a seed update never invalidates the guest-overlay record and back. */
    const val STATE_FILE = ".guest-prefix-seed-state"

    fun manifest(input: InputStream): List<GuestOverlay.Entry> = GuestOverlay.readManifest(input)

    /**
     * Installs the seed into the guest and returns the paths it changed. An empty [entries] list
     * (an APK that carries no seed) is a no-op: the first engine start prefills instead.
     */
    fun sync(entries: List<GuestOverlay.Entry>, guestRoot: File, openAsset: (String) -> InputStream): List<String> {
        if (entries.isEmpty()) return emptyList()
        return GuestOverlay.sync(entries, guestRoot, openAsset, STATE_FILE)
    }
}

/** The Android edge: reads the seed tree the Gradle `stageGuestPrefixSeed` task puts in the APK. */
class GuestPrefixSeedAssets(private val assets: AssetManager) {
    fun manifest(): List<GuestOverlay.Entry> = assets.open(GuestPrefixSeed.MANIFEST_ASSET).use(GuestPrefixSeed::manifest)

    fun open(path: String): InputStream = assets.open("${GuestPrefixSeed.ASSET_ROOT}/${GuestPrefixSeed.assetPath(path)}")
}
