package com.phoshdroid.app.launch

/**
 * What one session's display resolution is: the Omarchy scale the guest runs at, and whether the
 * desktop is drawn at half each axis (and Android scales it up to the screen).
 *
 * [halfResolution] is the one fact every consumer keys off, so the display's buffer size, the
 * predicted output, the guest's `OMARCHY_SCALE` and the live ui-scale file cannot disagree.
 */
data class SessionDisplay(
    /** The Omarchy integer scale the guest runs at (`OMARCHY_SCALE`, the ui-scale file). */
    val guestScale: Int,
    /** True when the guest draws at half each axis and Android scales it up to the screen. */
    val halfResolution: Boolean,
)

/**
 * The half-resolution rule (Settings > Display resolution).
 *
 * Drawing at half each axis (a quarter of the pixels, the same logical desktop at scale 1) eases
 * a GPU on a tight-RAM phone, or on request (Performance). Docked monitors and scale-1 displays
 * always stay native.
 *
 * Omnihome: a software (llvmpipe) session never halves. Hyprland on llvmpipe dies about 20 s
 * into a half-size session on direct display (540x1170 on the Galaxy S26 FE), before the shell
 * maps, while at full size it runs smoothly.
 */
object SoftwareResolution {
    /** The logical scale the half path runs at: the same desktop, drawn at half size. */
    const val HALF_GUEST_SCALE = 1

    /** Stored `display_resolution` value: half on tight RAM, native otherwise. */
    const val PREF_AUTO = "auto"

    /** Stored `display_resolution` value: always the full native size. */
    const val PREF_NATIVE = "native"

    /** Stored `display_resolution` value: half each axis whenever scale is 2 and undocked. */
    const val PREF_HALF = "half"

    fun normalisePreference(raw: String?): String =
        when (raw?.trim()?.lowercase()) {
            PREF_NATIVE -> PREF_NATIVE
            PREF_HALF -> PREF_HALF
            else -> PREF_AUTO
        }

    fun shouldScaleHalf(
        gpu: GpuMode,
        scale: Int,
        docked: Boolean,
        preference: String = PREF_AUTO,
        tightMemory: Boolean = false,
    ): Boolean {
        if (docked || scale != 2 || gpu == GpuMode.SOFTWARE) return false
        return when (normalisePreference(preference)) {
            PREF_HALF -> true
            PREF_NATIVE -> false
            else -> tightMemory
        }
    }

    /** The whole display decision for a session, honouring the user's choice and RAM tier. */
    fun forSession(
        gpu: GpuMode,
        scale: Int,
        docked: Boolean,
        preference: String = PREF_AUTO,
        tightMemory: Boolean = false,
    ): SessionDisplay {
        val half = shouldScaleHalf(gpu, scale, docked, preference, tightMemory)
        return SessionDisplay(guestScale = if (half) HALF_GUEST_SCALE else scale, halfResolution = half)
    }

    /** The output a half-sized session predicts: each axis halved (an odd side loses the half pixel). */
    fun halved(geometry: XGeometry): XGeometry = XGeometry(geometry.width / 2, geometry.height / 2, geometry.bottomGap)
}
