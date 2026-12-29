package com.phoshdroid.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.lifecycle.lifecycleScope
import com.phoshdroid.app.launch.GuestRuntimeAccess
import com.phoshdroid.app.launch.OverlayOta
import com.phoshdroid.app.launch.UiMode
import com.phoshdroid.app.launch.UiModeFile
import com.phoshdroid.app.proot.ProotService
import com.phoshdroid.app.settings.KeepScreenOn
import com.phoshdroid.app.settings.PhoshdroidPreferences
import com.phoshdroid.app.storage.ShareRule
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException

class SettingsFragment : PreferenceFragmentCompat() {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceManager.sharedPreferencesName = "phoshdroid_prefs"
        setPreferencesFromResource(R.xml.omdroid_preferences, rootKey)

        // Applies at once to a running desktop (KeepScreenOn), not only at the next start.
        findPreference<androidx.preference.SwitchPreferenceCompat>(PhoshdroidPreferences.KEY_KEEP_SCREEN_ON)
            ?.setOnPreferenceChangeListener { _, value ->
                KeepScreenOn.set(requireContext(), value == true)
                true
            }
        findPreference<Preference>("reset_factory")?.setOnPreferenceClickListener {
            showResetConfirmation()
            true
        }

        findPreference<Preference>("display_test")?.setOnPreferenceClickListener {
            runDisplayTest()
            true
        }

        bindUiModePin()
        bindGpuSummary()
        bindOverlayUpdate()

        // Storage sharing is a tri-state (contract section 10): on by default, auto follows the
        // all-files grant, and off disables ~/Phone. MANAGE_EXTERNAL_STORAGE is only needed for
        // full access, so the system page is opened from here and never from the launch path: a
        // Settings activity started during bootstrap pauses the launcher and the Android 14 BAL
        // guard then skips the hand-over.
        findPreference<ListPreference>(ShareRule.KEY)?.let { pref ->
            pref.onPreferenceChangeListener =
                Preference.OnPreferenceChangeListener { changed, newValue ->
                    (changed as ListPreference).summary = storageSummary(newValue as String)
                    if (newValue != ShareRule.OFF) requestAllFilesAccessIfNeeded()
                    true
                }
            pref.summary = storageSummary(pref.value)
        }
    }

    /**
     * The `ui-pin` control writes the guest's own file (the guest applies the pin
     * itself), so it is non-persistent in SharedPreferences: that file is the one
     * answer both sides read, and a pin hand-edited inside Omarchy shows up here.
     * Before the first extraction there is nowhere to write, so the change is
     * refused with an explanation rather than stored where nothing reads it.
     */
    private fun bindUiModePin() {
        val pref = findPreference<ListPreference>("ui_pin") ?: return
        pref.isPersistent = false
        refreshUiModePin()
        pref.onPreferenceChangeListener =
            Preference.OnPreferenceChangeListener { _, newValue ->
                val rootfs = guestRootfs()
                when {
                    rootfs == null -> {
                        Toast.makeText(
                            requireContext(),
                            "Start the desktop and finish any pending update before changing its layout",
                            Toast.LENGTH_LONG,
                        ).show()
                        false
                    }
                    else ->
                        try {
                            GuestRuntimeAccess.withWritableRoot(requireContext()) {
                                UiModeFile(it).writePin(newValue as String)
                            }
                            refreshUiModePin()
                            true
                        } catch (e: Exception) {
                            Toast.makeText(
                                requireContext(),
                                "Could not write ui-pin: ${e.message}",
                                Toast.LENGTH_LONG,
                            ).show()
                            false
                        }
                }
            }
    }

    /**
     * "Check for guest-script update": one explicit check on a worker thread (docs/omarchy/overlay-ota.md).
     * The summary is the status line: which scripts are active and what the last check said. A verified
     * update is applied by the next cold start, so nothing here touches a running guest.
     */
    private fun bindOverlayUpdate() {
        // Omnihome: with no trusted key (app/src/main/assets/overlay-pubkey.pem) there is nothing an
        // update could be verified against, so the section is not offered at all.
        if (!OverlayOta.verifier(requireContext().applicationContext).hasTrustRoot) {
            findPreference<Preference>("overlay_ota")?.isVisible = false
            return
        }
        val pref = findPreference<Preference>(OverlayOta.PREF_CHECK) ?: return
        pref.setOnPreferenceClickListener {
            val app = requireContext().applicationContext
            pref.isEnabled = false
            pref.summary = "Checking\u2026"
            lifecycleScope.launch {
                val outcome = withContext(Dispatchers.IO) { OverlayOta.checkNow(app) }
                pref.isEnabled = true
                if (outcome == null) pref.summary = "A check is already running" else refreshOverlayStatus()
            }
            true
        }
    }

    private fun refreshOverlayStatus() {
        val pref = findPreference<Preference>(OverlayOta.PREF_CHECK) ?: return
        val app = requireContext().applicationContext
        lifecycleScope.launch { pref.summary = withContext(Dispatchers.IO) { OverlayOta.summary(app) } }
    }

    /** The pin the guest will read, or `auto` when the file is missing. */
    private fun refreshUiModePin() {
        val pref = findPreference<ListPreference>("ui_pin") ?: return
        val pin = guestRootfs()?.let { runCatching { UiModeFile(it).pin() }.getOrNull() }
        pref.value = UiMode.normalisePin(pin)
        pref.summary = pref.entry ?: ""
    }

    /** The confirmed selected guest, or null until extraction/update finishes. */
    private fun guestRootfs(): File? {
        val dir = GuestRuntimeAccess.availableRoot(requireContext()) ?: return null
        return if (dir.isDirectory) dir else null
    }

    override fun onResume() {
        super.onResume()
        findPreference<ListPreference>(ShareRule.KEY)?.let { pref ->
            pref.summary = storageSummary(pref.value)
        }
        refreshUiModePin()
        refreshOverlayStatus()
    }

    /** What the mode means right now, including the grant that decides `auto`. */
    private fun storageSummary(mode: String?): String {
        val granted = Environment.isExternalStorageManager()
        val effective = ShareRule.resolve(mode, granted)
        return when {
            effective && granted -> getString(R.string.share_summary_on_granted)
            effective -> getString(R.string.share_summary_on_no_grant)
            ShareRule.normalise(mode) == ShareRule.OFF -> getString(R.string.share_summary_off)
            else -> getString(R.string.share_summary_auto_no_grant)
        }
    }

    private fun requestAllFilesAccessIfNeeded() {
        if (Environment.isExternalStorageManager()) return
        val packageName = requireContext().packageName
        try {
            startActivity(
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                    .setData(Uri.parse("package:$packageName")),
            )
        } catch (_: Exception) {
            // Fallback: generic Settings entry for MANAGE_EXTERNAL_STORAGE
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            } catch (_: Exception) {
            }
        }
    }

    private fun showResetConfirmation() {
        AlertDialog.Builder(requireContext())
            .setTitle("Reset to Factory")
            .setMessage("This will stop the desktop and re-extract the rootfs. Your changes inside Omarchy will be lost. Continue?")
            .setPositiveButton("Reset") { _, _ ->
                val app = requireContext().applicationContext
                lifecycleScope.launch {
                    try {
                        runInterruptible(Dispatchers.IO) { GuestRuntimeAccess.reset(app) }
                        startActivity(Intent(app, LauncherActivity::class.java))
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        AlertDialog.Builder(requireContext()).setTitle("Desktop reset did not finish")
                            .setMessage(error.message).setPositiveButton(android.R.string.ok, null).show()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /**
     * The Graphics row says what `auto` found on this phone: the GPU, the driver it maps to, and
     * whether that driver is still experimental there, so a user knows what they would override.
     */
    /**
     * What the current session really runs on. session-child.sh leaves `omdroid-gpu-fallback` in
     * the guest's runtime dir (wiped before every launch) when the GPU start failed and it went on
     * in software, so "Detected" never passes for "in use".
     */
    private fun runningNow(context: android.content.Context): String {
        val marker = java.io.File(context.filesDir, "usr/tmp/omarchy-runtime/omdroid-gpu-fallback")
        return if (marker.exists()) "\nRunning now: software. The GPU start failed this session, so the desktop fell back." else ""
    }

    private fun bindGpuSummary() {
        val pref = findPreference<ListPreference>("gpu_mode") ?: return
        val context = requireContext().applicationContext
        val detected =
            runCatching {
                com.phoshdroid.app.launch.GpuDetector.lastSelection()
                    ?: com.phoshdroid.app.launch.GpuProfiles.select(
                        com.phoshdroid.app.launch.GpuDetector.probe(
                            context,
                            com.phoshdroid.app.launch.GuestRuntimeAccess.selectedRoot(context),
                        ),
                    )
            }.getOrNull()
        fun summary(value: String?): String {
            val chosen = pref.entries.getOrNull(pref.findIndexOfValue(value))?.toString() ?: "Auto"
            val found = detected ?: return chosen
            val tag = if (found.experimental) " (experimental, falls back to software if it fails)" else ""
            return "$chosen\nDetected: ${found.reason}$tag" + runningNow(context)
        }
        pref.summaryProvider = null
        pref.summary = summary(pref.value)
        pref.onPreferenceChangeListener =
            Preference.OnPreferenceChangeListener { _, newValue ->
                pref.summary = summary(newValue as String)
                true
            }
    }


    private var displayTestRunning = false

    /**
     * Omnihome: Settings > Experiments > GPU display test (experiments/DisplayTest.kt). Waits for
     * the desktop's test program, then shows its report and the buffer it drew into.
     */
    private fun runDisplayTest() {
        val ctx = requireContext()
        val dir = com.phoshdroid.app.experiments.DisplayTest.runtimeDir(ctx.filesDir)
        if (dir == null) {
            Toast.makeText(ctx, "Start the desktop once first", Toast.LENGTH_LONG).show()
            return
        }
        if (displayTestRunning) {
            Toast.makeText(ctx, "The test is already waiting for the desktop", Toast.LENGTH_SHORT).show()
            return
        }
        displayTestRunning = true
        val waiting =
            AlertDialog.Builder(ctx)
                .setTitle("GPU display test")
                .setMessage(
                    "Waiting for the desktop (up to two minutes).\n\nOpen the desktop, start a terminal and run:\n\n" +
                        "omnihome-display-test\n\nThen come back here.",
                )
                .setNegativeButton("Hide", null)
                .show()
        lifecycleScope.launch {
            val result =
                withContext(Dispatchers.IO) { com.phoshdroid.app.experiments.DisplayTest.run(dir) }
            displayTestRunning = false
            waiting.dismiss()
            if (!isAdded) return@launch
            val view =
                android.widget.LinearLayout(ctx).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    val pad = (16 * resources.displayMetrics.density).toInt()
                    setPadding(pad, pad, pad, pad)
                    addView(
                        android.widget.TextView(ctx).apply {
                            text = result.report
                            setTextIsSelectable(true)
                            typeface = android.graphics.Typeface.MONOSPACE
                            textSize = 12f
                        },
                    )
                    result.buffer?.let { hb ->
                        android.graphics.Bitmap.wrapHardwareBuffer(hb, android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
                            ?.let { bmp ->
                                addView(
                                    android.widget.ImageView(ctx).apply {
                                        setImageBitmap(bmp)
                                        adjustViewBounds = true
                                    },
                                )
                            }
                    }
                }
            AlertDialog.Builder(ctx)
                .setTitle(if (result.buffer != null) "GPU display test: drawn" else "GPU display test: no picture")
                .setView(android.widget.ScrollView(ctx).apply { addView(view) })
                .setPositiveButton("Close") { _, _ -> result.buffer?.close() }
                .setOnCancelListener { result.buffer?.close() }
                .show()
        }
    }
}
