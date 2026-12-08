package com.phoshdroid.app

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity

/**
 * Omnihome's settings (GPU, display, desktop options) as a screen of its own, so it opens the same
 * way from everywhere: the gear in Android's App info (APPLICATION_PREFERENCES), the session
 * notification, and the "Omnihome Settings" entry in Omarchy's launcher. LauncherActivity is
 * singleTask and forwards to the running desktop, so a settings request sent to it while a
 * session runs would never show the settings.
 */
class OmnihomeSettingsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .replace(android.R.id.content, SettingsFragment())
                .commit()
        }
    }
}
