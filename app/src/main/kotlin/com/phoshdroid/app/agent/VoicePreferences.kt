package com.phoshdroid.app.agent

import android.content.Context
import android.content.SharedPreferences

/**
 * Pure codec for serialising [VoiceChoice] into the existing `tensorfold_prefs` store.
 *
 * Unknown or incomplete manual entries always degrade safely back to [VoiceChoice.Auto].
 */
object VoicePreferencesCodec {
    const val PREFS_NAME = "tensorfold_prefs"
    const val KEY_VOICE_MODE = "voice_mode"
    const val KEY_VOICE_ENGINE = "voice_engine"
    const val KEY_VOICE_NAME = "voice_name"
    const val KEY_ALLOW_NETWORK_VOICES = "voice_allow_network"

    const val MODE_AUTO = "auto"
    const val MODE_MANUAL = "manual"

    fun decode(
        mode: String?,
        enginePackage: String?,
        voiceName: String?,
    ): VoiceChoice {
        if (mode != MODE_MANUAL) return VoiceChoice.Auto
        val pkg = enginePackage?.trim().orEmpty()
        val voice = voiceName?.trim().orEmpty()
        return if (pkg.isNotEmpty() && voice.isNotEmpty()) {
            VoiceChoice.Manual(pkg, voice)
        } else {
            VoiceChoice.Auto
        }
    }

    fun modeValue(choice: VoiceChoice): String =
        when (choice) {
            VoiceChoice.Auto -> MODE_AUTO
            is VoiceChoice.Manual -> MODE_MANUAL
        }
}

/**
 * Persists the user's voice selection (`AUTO` by default) and network-voice opt-in in
 * `tensorfold_prefs`, the control panel's existing preference store.
 */
class VoicePreferences(
    private val prefs: SharedPreferences,
) {
    constructor(context: Context) : this(
        context.getSharedPreferences(VoicePreferencesCodec.PREFS_NAME, Context.MODE_PRIVATE),
    )

    var choice: VoiceChoice
        get() =
            VoicePreferencesCodec.decode(
                mode = prefs.getString(VoicePreferencesCodec.KEY_VOICE_MODE, VoicePreferencesCodec.MODE_AUTO),
                enginePackage = prefs.getString(VoicePreferencesCodec.KEY_VOICE_ENGINE, null),
                voiceName = prefs.getString(VoicePreferencesCodec.KEY_VOICE_NAME, null),
            )
        set(value) {
            val editor = prefs.edit()
            when (value) {
                VoiceChoice.Auto -> {
                    editor
                        .putString(VoicePreferencesCodec.KEY_VOICE_MODE, VoicePreferencesCodec.MODE_AUTO)
                        .remove(VoicePreferencesCodec.KEY_VOICE_ENGINE)
                        .remove(VoicePreferencesCodec.KEY_VOICE_NAME)
                }
                is VoiceChoice.Manual -> {
                    val pkg = value.enginePackage.trim()
                    val voice = value.voiceName.trim()
                    if (pkg.isEmpty() || voice.isEmpty()) {
                        editor
                            .putString(VoicePreferencesCodec.KEY_VOICE_MODE, VoicePreferencesCodec.MODE_AUTO)
                            .remove(VoicePreferencesCodec.KEY_VOICE_ENGINE)
                            .remove(VoicePreferencesCodec.KEY_VOICE_NAME)
                    } else {
                        editor
                            .putString(VoicePreferencesCodec.KEY_VOICE_MODE, VoicePreferencesCodec.MODE_MANUAL)
                            .putString(VoicePreferencesCodec.KEY_VOICE_ENGINE, pkg)
                            .putString(VoicePreferencesCodec.KEY_VOICE_NAME, voice)
                    }
                }
            }
            editor.apply()
        }

    /**
     * Whether AUTO voice ranking may prefer cloud/network voices when the device is online.
     * Defaults to `false` so local on-device voices stay preferred unless the user opts in.
     */
    var allowNetworkVoices: Boolean
        get() = prefs.getBoolean(VoicePreferencesCodec.KEY_ALLOW_NETWORK_VOICES, false)
        set(value) {
            prefs.edit().putBoolean(VoicePreferencesCodec.KEY_ALLOW_NETWORK_VOICES, value).apply()
        }
}
