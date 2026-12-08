package com.phoshdroid.app.update

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import com.phoshdroid.app.BuildConfig
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Omnihome's self-update from its GitHub releases.
 *
 * Driven by the guest's `omarchy update` (through [AppUpdateMailbox]) or by the home screen's
 * "Check for updates". One [check] finds the newest release for this flavor ([AppReleasePolicy]),
 * downloads its APK, and accepts it only when both hold:
 *
 * 1. its SHA-256 matches the release's `.sha256` file, and
 * 2. it is signed with exactly the certificate set of the installed app (Android would refuse a
 *    different signer anyway; checking first gives a clear error and never stages it).
 *
 * [install] hands the staged APK to [PackageInstaller]. With `USER_ACTION_NOT_REQUIRED` (and update
 * ownership on Android 14+) Android installs silently once this app is the installer of record; the
 * first update after a manual sideload still shows Android's own confirmation.
 *
 * Installing replaces the running app, so the desktop session ends; [UpdatedReceiver] posts a
 * notification that reopens it.
 */
class AppUpdater(
    private val context: Context,
    private val status: (state: String, message: String) -> Unit,
) {
    private val staged get() = File(context.cacheDir, "update/omnihome-update.apk")
    private val stagedMeta get() = File(context.cacheDir, "update/omnihome-update.version")

    /** Returns true when a newer, verified APK is staged and ready to [install]. */
    fun check(): Boolean {
        status("checking", "Looking for a newer Omnihome release on GitHub")
        val releases =
            try {
                fetchReleases()
            } catch (e: Exception) {
                status("error", "Could not reach GitHub: ${e.message}")
                return false
            }
        val choice =
            AppReleasePolicy.choose(releases, BuildConfig.UPDATE_FLAVOR, BuildConfig.VERSION_CODE, BuildConfig.UPDATE_PRERELEASES)
        if (choice == null) {
            status("current", "Omnihome ${BuildConfig.VERSION_NAME} is up to date")
            return false
        }
        if (stagedMeta.isFile && stagedMeta.readText().trim() == choice.versionCode.toString() && staged.isFile) {
            status("ready", "Omnihome ${choice.versionName} is downloaded and verified")
            return true
        }
        return try {
            download(choice)
            status("ready", "Omnihome ${choice.versionName} is downloaded and verified")
            true
        } catch (e: Exception) {
            staged.delete()
            stagedMeta.delete()
            status("error", "Update ${choice.versionName} not installed: ${e.message}")
            false
        }
    }

    private fun fetchReleases(): List<AppRelease> {
        val connection = open("https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases?per_page=10", "application/vnd.github+json")
        val body = connection.inputStream.bufferedReader().use { it.readText() }
        val array = JSONArray(body)
        return (0 until array.length()).map { i ->
            val r = array.getJSONObject(i)
            val assets = r.optJSONArray("assets") ?: JSONArray()
            AppRelease(
                tag = r.optString("tag_name"),
                draft = r.optBoolean("draft"),
                prerelease = r.optBoolean("prerelease"),
                assets =
                    (0 until assets.length()).map { j ->
                        val a = assets.getJSONObject(j)
                        ReleaseAsset(a.optString("name"), a.optString("browser_download_url"), a.optLong("size"))
                    },
            )
        }
    }

    private fun download(choice: UpdateChoice) {
        val expected =
            AppReleasePolicy.parseChecksum(open(choice.checksum.url).inputStream.bufferedReader().use { it.readText() })
                ?: throw IllegalStateException("the release has no valid checksum")
        val free = context.cacheDir.usableSpace
        if (free < choice.apk.size + 200L * 1024 * 1024) {
            throw IllegalStateException("not enough free space (${choice.apk.size / 1_048_576} MB needed)")
        }
        staged.parentFile?.mkdirs()
        val partial = File(staged.path + ".partial")
        val digest = MessageDigest.getInstance("SHA-256")
        val connection = open(choice.apk.url)
        val total = connection.contentLengthLong.takeIf { it > 0 } ?: choice.apk.size
        var done = 0L
        var lastPercent = -1
        connection.inputStream.use { input ->
            partial.outputStream().use { output ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    output.write(buffer, 0, n)
                    digest.update(buffer, 0, n)
                    done += n
                    val percent = if (total > 0) (done * 100 / total).toInt() else 0
                    if (percent >= lastPercent + 5) {
                        lastPercent = percent
                        status("downloading", "Omnihome ${choice.versionName}: $percent% of ${total / 1_048_576} MB")
                    }
                }
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (actual != expected) {
            partial.delete()
            throw IllegalStateException("checksum mismatch")
        }
        verifySigner(partial)
        partial.renameTo(staged)
        stagedMeta.writeText(choice.versionCode.toString())
    }

    private fun verifySigner(apk: File) {
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val candidate: PackageInfo =
            (
                if (Build.VERSION.SDK_INT >= 33) {
                    pm.getPackageArchiveInfo(apk.path, PackageManager.PackageInfoFlags.of(flags.toLong()))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageArchiveInfo(apk.path, flags)
                }
            ) ?: throw IllegalStateException("the download is not a valid APK")
        if (candidate.packageName != context.packageName) throw IllegalStateException("the APK is for ${candidate.packageName}")
        val installed =
            if (Build.VERSION.SDK_INT >= 33) {
                pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(context.packageName, flags)
            }
        fun certs(info: PackageInfo): Set<String> =
            info.signingInfo
                ?.let { if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory }
                .orEmpty()
                .map { sig -> MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).joinToString("") { "%02x".format(it) } }
                .toSet()
        val mine = certs(installed)
        val theirs = certs(candidate)
        // The newest signer must be one this install trusts (key rotation keeps the old one in history).
        if (mine.isEmpty() || theirs.isEmpty() || theirs.intersect(mine).isEmpty()) {
            throw IllegalStateException("the APK is not signed with this app's key")
        }
    }

    /** Installs the staged APK; Android ends this process when the install completes. */
    fun install() {
        if (!staged.isFile) {
            status("error", "No verified update is downloaded; run the check first")
            return
        }
        val pm = context.packageManager
        if (!pm.canRequestPackageInstalls()) {
            status("needs-permission", "Allow \"Install unknown apps\" for Omnihome in Android Settings, then run omarchy update again")
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            return
        }
        status("installing", "Installing; the desktop will close and Android will offer to reopen it")
        val installer = pm.packageInstaller
        val params =
            PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(context.packageName)
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                if (Build.VERSION.SDK_INT >= 34) setRequestUpdateOwnership(true)
                setSize(staged.length())
            }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("omnihome.apk", 0, staged.length()).use { out ->
                staged.inputStream().use { it.copyTo(out, 1 shl 16) }
                session.fsync(out)
            }
            val intent = Intent(context, InstallResultReceiver::class.java)
            val pending =
                PendingIntent.getBroadcast(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            session.commit(pending.intentSender)
        }
    }

    /** Every header is set here, before [HttpURLConnection.getResponseCode] sends the request. */
    private fun open(
        url: String,
        accept: String? = null,
    ): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Omnihome-updater")
            if (accept != null) setRequestProperty("Accept", accept)
            if (responseCode !in 200..299) throw IllegalStateException("HTTP $responseCode for ${URL(url).host}")
        }

    companion object {
        const val CHANNEL = "omnihome_updates"

        fun notify(
            context: Context,
            id: Int,
            title: String,
            text: String,
            intent: Intent,
        ) {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_HIGH))
            val pending = PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            nm.notify(
                id,
                NotificationCompat.Builder(context, CHANNEL)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setContentIntent(pending)
                    .setAutoCancel(true)
                    .build(),
            )
        }
    }
}

/** PackageInstaller's answer: Android's confirmation when it asks for one, an error otherwise. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val prefix = File(context.filesDir, "usr")
        when (val code = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                AppUpdateMailbox.writeStatus(prefix, "needs-confirmation", "Android asks you to confirm this first update; later ones install by themselves")
                // Allowed while the desktop is on screen; the notification covers every other case.
                runCatching { context.startActivity(confirm) }
                AppUpdater.notify(context, 7101, "Confirm the Omnihome update", "Tap to install the downloaded update", confirm)
            }
            PackageInstaller.STATUS_SUCCESS -> Unit // the process is replaced; UpdatedReceiver takes over
            else -> {
                val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "status $code"
                AppUpdateMailbox.writeStatus(prefix, "error", "Android refused the update: $message")
            }
        }
    }
}

/** After an update replaced the app: one tap reopens the desktop. */
class UpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        File(context.cacheDir, "update").deleteRecursively()
        AppUpdater.notify(
            context,
            7102,
            "Omnihome updated to ${BuildConfig.VERSION_NAME}",
            "Tap to reopen",
            (context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
