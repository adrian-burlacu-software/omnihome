package com.phoshdroid.app.update

/** One downloadable file of a GitHub release. */
data class ReleaseAsset(
    val name: String,
    val url: String,
    val size: Long,
)

/** The parts of a GitHub release the updater reads. */
data class AppRelease(
    val tag: String,
    val draft: Boolean,
    val prerelease: Boolean,
    val assets: List<ReleaseAsset>,
)

/** The APK to install and its checksum file. */
data class UpdateChoice(
    val release: AppRelease,
    val apk: ReleaseAsset,
    val versionCode: Int,
    val versionName: String,
    val checksum: ReleaseAsset,
)

/**
 * Which release asset updates this install, all pure.
 *
 * Release APKs are named `<flavor>-<versionName>-<versionCode>.apk`, for example
 * `omnihome-0.1.0-38.apk` or `omnihome-agent-0.1.0-42.apk`, each with a
 * `<same name>.sha256` next to it. The versionCode is in the name, so the updater never downloads
 * a 1 GB APK only to find it is not newer. Only a strictly higher versionCode for the same flavor
 * is an update: no downgrades, no cross-flavor installs, and drafts are ignored.
 */
object AppReleasePolicy {
    private val APK = Regex("""^([a-z][a-z0-9]*(?:-[a-z][a-z0-9]*)*)-(\d+\.\d+\.\d+[A-Za-z0-9.+-]*)-(\d+)\.apk$""")

    fun choose(
        releases: List<AppRelease>,
        flavor: String,
        currentVersionCode: Int,
        includePrereleases: Boolean,
    ): UpdateChoice? =
        releases
            .asSequence()
            .filter { !it.draft && (includePrereleases || !it.prerelease) }
            .flatMap { release -> release.assets.mapNotNull { asset -> candidate(release, asset, flavor) } }
            .filter { it.versionCode > currentVersionCode }
            .maxByOrNull { it.versionCode }

    private fun candidate(
        release: AppRelease,
        asset: ReleaseAsset,
        flavor: String,
    ): UpdateChoice? {
        val match = APK.matchEntire(asset.name) ?: return null
        if (match.groupValues[1] != flavor) return null
        val code = match.groupValues[3].toIntOrNull() ?: return null
        val checksum = release.assets.firstOrNull { it.name == asset.name + ".sha256" } ?: return null
        return UpdateChoice(release, asset, code, match.groupValues[2], checksum)
    }

    /** The hex digest from a `sha256sum`-style file: the first 64-hex-digit word. */
    fun parseChecksum(text: String): String? =
        Regex("""\b([0-9a-fA-F]{64})\b""").find(text)?.groupValues?.get(1)?.lowercase()
}
