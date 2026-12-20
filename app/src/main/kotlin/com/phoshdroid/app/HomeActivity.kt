package com.phoshdroid.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.phoshdroid.app.input.GuestTyping
import com.termux.x11.input.TypeAsKeys

/**
 * Omnihome as Android's Home app: pressing Home goes straight into the Omarchy desktop. Android
 * apps are listed inside Omarchy's own launcher instead (androidapps/AndroidAppsBridge).
 *
 * This activity shows nothing. It hands over to LauncherActivity, which already makes the right
 * call: forward to the running desktop, wait for a start in progress, or start the desktop.
 *
 * The way out never depends on the desktop: Android's Settings (Apps > Default apps > Home app)
 * stays reachable from the notification shade, and Omarchy's launcher always lists "Android
 * Settings".
 */
class HomeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        openDesktop()
        finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openDesktop()
        finish()
    }

    private fun openDesktop() {
        // Home means the desktop's home too, not the app that was open in it: as on Android,
        // where Home leaves the app for the home screen. Nothing happens if the desktop is not
        // running (no typing helper to take it); the start then opens on the home screen anyway.
        (TypeAsKeys.sink as? GuestTyping)?.home()
        startActivity(
            Intent(this, LauncherActivity::class.java)
                .setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
        )
    }
}
