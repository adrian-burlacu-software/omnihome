package com.phoshdroid.app.settings

import android.content.Context
import android.content.SharedPreferences

class PhoshdroidPreferences(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("phoshdroid_prefs", Context.MODE_PRIVATE)

    var scaleFactor: Float
        get() = prefs.getFloat("scale_factor", 1.0f)
        set(value) = prefs.edit().putFloat("scale_factor", value).apply()

    var orientation: Orientation
        get() = Orientation.entries.find { it.value == prefs.getString("orientation", "auto") }
            ?: Orientation.AUTO
        set(value) = prefs.edit().putString("orientation", value.value).apply()

    var dpiOverride: Int?
        get() = prefs.getInt("dpi_override", -1).takeIf { it > 0 }
        set(value) = prefs.edit().putInt("dpi_override", value ?: -1).apply()

    var desktopEnvironment: DesktopEnvironment
        get() = DesktopEnvironment.entries.find {
            it.value == prefs.getString("de", "omarchy")
        } ?: DesktopEnvironment.OMARCHY
        set(value) = prefs.edit().putString("de", value.value).apply()

    /**
     * Omarchy's UI scale: `auto` (resolved from the density by
     * [com.phoshdroid.app.launch.UiScale.resolve]), `1` or `2`. Hyprland needs
     * an integer scale, so a stored choice keeps meaning itself.
     */
    var uiScale: String
        get() = prefs.getString("ui_scale", com.phoshdroid.app.launch.UiScale.AUTO)
            ?: com.phoshdroid.app.launch.UiScale.AUTO
        set(value) = prefs.edit().putString("ui_scale", value).apply()

    /**
     * Which GPU path the guest uses: `auto` (the driver [com.phoshdroid.app.launch.GpuProfiles]
     * picks for this phone's GPU, software only when none fits), `kgsl`, `mali`, `xclipse` or
     * `software`. Resolved at session start by [com.phoshdroid.app.launch.GpuDetector.forSession].
     */
    var gpuMode: String
        get() = com.phoshdroid.app.launch.GpuModeRule.normalise(prefs.getString("gpu_mode", null))
        set(value) = prefs.edit().putString("gpu_mode", value).apply()

    /**
     * Whether the app may write Android's `settings_enable_monitor_phantom_procs=false` at session
     * start (only possible with the `WRITE_SECURE_SETTINGS` grant). On by default; the switch is the
     * way back for a user who wants Android's own limit left alone.
     */
    var phantomLimitFix: Boolean
        get() = prefs.getBoolean("phantom_limit_fix", true)
        set(value) = prefs.edit().putBoolean("phantom_limit_fix", value).apply()

    /**
     * Android's status bar and navigation bar stay on screen around the desktop (Termux:X11's
     * `fullscreen` off). On by default: the phone's clock, notifications and gestures stay Android's.
     */
    var androidSystemBars: Boolean
        get() = prefs.getBoolean(KEY_ANDROID_SYSTEM_BARS, true)
        set(value) = prefs.edit().putBoolean(KEY_ANDROID_SYSTEM_BARS, value).apply()

    /**
     * The screen stays on while the desktop is in front (Termux:X11's `keepScreenOn`, the window's
     * FLAG_KEEP_SCREEN_ON). Off by default: the phone follows Android's screen timeout and locks as
     * usual. Omnihome Settings > Display and the desktop's Stay awake tile both switch it.
     */
    /**
     * Omnihome: direct display (experimental). Hyprland draws straight into Android's display
     * buffers, without cage and X11 (direct/DirectDisplayMode.kt). Off by default; the desktop falls
     * back to X11 by itself when it does not start.
     */
    var directDisplay: Boolean
        get() = prefs.getBoolean(KEY_DIRECT_DISPLAY, false)
        set(value) = prefs.edit().putBoolean(KEY_DIRECT_DISPLAY, value).apply()

    /** Omnihome: a small badge on the desktop says which display path runs (direct/DisplayPathBadge.kt). */
    var displayPathBadge: Boolean
        get() = prefs.getBoolean(KEY_DISPLAY_PATH_BADGE, false)
        set(value) = prefs.edit().putBoolean(KEY_DISPLAY_PATH_BADGE, value).apply()

    var keepScreenOn: Boolean
        get() = prefs.getBoolean(KEY_KEEP_SCREEN_ON, false)
        set(value) = prefs.edit().putBoolean(KEY_KEEP_SCREEN_ON, value).apply()

    /**
     * With Android's bars on screen, the desktop runs under them and its wallpaper shows through,
     * instead of black bars above and below it (DesktopUnderBars); the guest
     * keeps windows and panels clear of them. On by default.
     */
    var wallpaperBehindBars: Boolean
        get() = prefs.getBoolean(KEY_WALLPAPER_BEHIND_BARS, true)
        set(value) = prefs.edit().putBoolean(KEY_WALLPAPER_BEHIND_BARS, value).apply()

    /**
     * Termux:X11's special-keys bar (ESC, CTRL, ALT, SUPER, arrows). Off by default: the keyboard
     * button then opens the Android keyboard directly.
     */
    var specialKeysBar: Boolean
        get() = prefs.getBoolean(KEY_SPECIAL_KEYS_BAR, false)
        set(value) = prefs.edit().putBoolean(KEY_SPECIAL_KEYS_BAR, value).apply()

    /**
     * Panel refresh preference: `auto` (matches the target display and caps to 60 Hz on
     * software GPU or 4–6 GB devices) or an explicit millihertz value (`30000`, `60000`,
     * `90000`, `120000`). Resolved by [com.phoshdroid.app.launch.RefreshRate.resolve].
     */
    var refreshMode: String
        get() = com.phoshdroid.app.launch.RefreshRate.normalise(prefs.getString("refresh_mhz", null))
        set(value) = prefs.edit().putString("refresh_mhz", com.phoshdroid.app.launch.RefreshRate.normalise(value)).apply()

    /** Panel refresh reported to the guest, in millihertz (legacy explicit-rate view). */
    var refreshMhz: Int
        get() =
            com.phoshdroid.app.launch.RefreshRate.resolve(
                stored = refreshMode,
                displayRefreshHz = 0f,
                gpu = com.phoshdroid.app.launch.GpuMode.KGSL,
                lowMemory = false,
            )
        set(value) = prefs.edit().putString("refresh_mhz", value.toString()).apply()

    /**
     * Display resolution preference: `auto` (half resolution on software GPU or <= 4 GB
     * tight-RAM devices, native otherwise), `native`, or `half` (Performance half-resolution
     * for undocked scale-2 devices, including budget Adreno phones).
     */
    var displayResolution: String
        get() =
            com.phoshdroid.app.launch.SoftwareResolution.normalisePreference(
                prefs.getString("display_resolution", null),
            )
        set(value) =
            prefs
                .edit()
                .putString(
                    "display_resolution",
                    com.phoshdroid.app.launch.SoftwareResolution.normalisePreference(value),
                )
                .apply()

    /**
     * Whether the Android keyboard follows the desktop's text focus: shown when a guest client
     * focuses a text field and hidden when it loses focus. The rule that also weighs a hardware
     * keyboard in use and the dock state is [com.phoshdroid.app.ime.ImeFocusRule].
     *
     * On by default: the guest's sensor now really sees a client's text focus — the browser with
     * `--enable-wayland-ime` and the shell's own search field both opt in — so the mechanism has
     * something to follow. It only fires in clients that use `zwp_text_input_v3`, so a terminal
     * (which has no text-input protocol at all) simply never asks for the keyboard; the
     * extra-keys bar's button is still there for those.
     */
    var keyboardFollowsFocus: Boolean
        get() = prefs.getBoolean("keyboard_follows_focus", true)
        set(value) = prefs.edit().putBoolean("keyboard_follows_focus", value).apply()

    /**
     * How Android storage reaches the guest (`~/Phone`, contract section 10): `on` (default),
     * `auto` (share only while the app holds all-files access) or `off`. The decision itself is
     * [com.phoshdroid.app.storage.ShareRule.resolve], called from the session start.
     */
    var bindSdcardMode: String
        get() =
            com.phoshdroid.app.storage.ShareRule.modeFor(
                prefs.getString(com.phoshdroid.app.storage.ShareRule.KEY, null),
                if (prefs.contains(com.phoshdroid.app.storage.ShareRule.LEGACY_KEY)) {
                    prefs.getBoolean(com.phoshdroid.app.storage.ShareRule.LEGACY_KEY, false)
                } else {
                    null
                },
            )
        set(value) =
            prefs
                .edit()
                .putString(com.phoshdroid.app.storage.ShareRule.KEY, com.phoshdroid.app.storage.ShareRule.normalise(value))
                .remove(com.phoshdroid.app.storage.ShareRule.LEGACY_KEY)
                .apply()

    var customStartupScript: String?
        get() = prefs.getString("custom_startup", null)
        set(value) = prefs.edit().putString("custom_startup", value).apply()

    var showTerminal: Boolean
        get() = prefs.getBoolean("show_terminal", false)
        set(value) = prefs.edit().putBoolean("show_terminal", value).apply()

    /**
     * UI mode threshold in inches from the settings screen (default
     * [com.phoshdroid.app.launch.UiModePolicy.DEFAULT_THRESHOLD_INCHES]). The
     * policy expects a sane value; [com.phoshdroid.app.launch.UiModePolicy.normaliseThreshold]
     * rejects garbage.
     */
    var uiModeThreshold: Double
        get() = com.phoshdroid.app.launch.UiModePolicy.normaliseThreshold(
            prefs.getString("ui_mode_threshold", null),
        )
        set(value) =
            prefs
                .edit()
                .putString(
                    "ui_mode_threshold",
                    com.phoshdroid.app.launch.UiModePolicy.normaliseThreshold(value).toString(),
                )
                .apply()

    fun toProotConfig(): ProotConfig {
        return ProotConfig(
            scaleFactor = scaleFactor,
            orientation = orientation,
            dpiOverride = dpiOverride,
            desktopEnvironment = desktopEnvironment,
            customStartupScript = customStartupScript,
        )
    }

    companion object {
        const val KEY_ANDROID_SYSTEM_BARS = "android_system_bars"
        const val KEY_DIRECT_DISPLAY = "direct_display"
        const val KEY_DISPLAY_PATH_BADGE = "display_path_badge"
        const val KEY_SPECIAL_KEYS_BAR = "special_keys_bar"
        const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        const val KEY_WALLPAPER_BEHIND_BARS = "wallpaper_behind_bars"
    }
}
