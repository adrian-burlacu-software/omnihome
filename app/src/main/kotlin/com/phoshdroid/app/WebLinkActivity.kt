package com.phoshdroid.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

internal data class WebLinkSettings(val toAndroid: Boolean, val toOmarchy: Boolean) {
    fun save(context: Context) {
        if (toOmarchy != receiving(context)) {
            context.packageManager.setComponentEnabledSetting(
                ComponentName(context, WebLinkActivity::class.java),
                if (toOmarchy) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                PackageManager.DONT_KILL_APP,
            )
            if (!toOmarchy) WebLinkActivity.inbox.clear()
        }
        context.getSharedPreferences("home", Context.MODE_PRIVATE).edit()
            .putBoolean("links.toAndroid", toAndroid).apply()
    }

    companion object {
        fun receiving(context: Context) = context.packageManager.getComponentEnabledSetting(
            ComponentName(context, WebLinkActivity::class.java)
        ) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED

        fun sending(context: Context) = context.getSharedPreferences("home", Context.MODE_PRIVATE)
            .getBoolean("links.toAndroid", false)
    }
}

/** A plain web link, never an Intent supplied by the caller. Confirm even when
 * Android remembers this app as a browser. Cancel never starts Desktop. */
class WebLinkActivity : AppCompatActivity() {
    private var prompt: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = runCatching {
            if (!WebLinkSettings.receiving(this)) return@runCatching null
            when (intent.action) {
                Intent.ACTION_VIEW -> WebLink.parse(intent.dataString)
                Intent.ACTION_SEND -> if (intent.type == "text/plain" && !intent.hasExtra(Intent.EXTRA_STREAM)) {
                    WebLink.parse(intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim())
                } else null
                else -> null
            }
        }.getOrNull()
        if (url == null) {
            Toast.makeText(this, "Share a single HTTP or HTTPS link.", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        prompt = AlertDialog.Builder(this)
            .setTitle("Open in Omarchy?")
            .setMessage("${url.scheme}://${url.rawAuthority}\n\nThis opens the desktop browser. " +
                "Chromium runs without its browser sandbox in Omarchy. Only open sites you trust.")
            .setNegativeButton("Cancel") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .setPositiveButton("Open") { _, _ ->
                val ticket = if (WebLinkSettings.receiving(this)) inbox.request(url.toString()) else null
                if (ticket == null) {
                    Toast.makeText(this, "Another link is pending or receiving is off.", Toast.LENGTH_LONG).show()
                } else {
                    Handler(Looper.getMainLooper()).postDelayed({ inbox.cancel(ticket) }, WebLinkInbox.BOOT_MS)
                    runCatching {
                        startActivity(Intent(this, LauncherActivity::class.java).setAction(Intent.ACTION_MAIN)
                            .putExtra(TICKET, ticket).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }.onFailure {
                        inbox.cancel(ticket)
                        Toast.makeText(this, "Could not start Omarchy.", Toast.LENGTH_LONG).show()
                    }
                }
                finish()
            }.show()
    }

    override fun onDestroy() {
        prompt?.dismiss()
        super.onDestroy()
    }

    companion object {
        const val TICKET = "com.phoshdroid.app.WEB_TICKET"
        internal val inbox = WebLinkInbox(SystemClock::elapsedRealtime)
    }
}
