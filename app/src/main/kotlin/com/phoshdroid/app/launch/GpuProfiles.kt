package com.phoshdroid.app.launch

/** The GPU families the session knows a driver strategy for. */
enum class GpuVendor { ADRENO, MALI, XCLIPSE, POWERVR, UNKNOWN }

/**
 * What the device says about its GPU.
 *
 * [renderer] is Android's own `GL_RENDERER` (for example `Adreno (TM) 740`, `Mali-G68 MC4`,
 * `Samsung Xclipse 530`, `PowerVR B-Series BXM-8-256`), [socManufacturer] and [socModel] are
 * `Build.SOC_MANUFACTURER` and `Build.SOC_MODEL` (API 31+), used when the renderer is unknown.
 */
data class GpuProbe(
    val renderer: String?,
    val socManufacturer: String?,
    val socModel: String?,
    /** Device nodes this process may read and write. */
    val usableNodes: Set<String>,
    /** Hardware modes whose Mesa root is present in the guest. */
    val installed: Set<GpuMode>,
)

/** The GPU as identified: vendor, a readable model name, and the architecture where it matters. */
data class GpuIdentity(
    val vendor: GpuVendor,
    val model: String,
    /** Mali: the PanVK architecture major (6..14; 4/5 for Midgard). Adreno: the series (5, 6, 7, 8). */
    val arch: Int? = null,
)

/** The automatic choice, and why: one log line and one Settings summary per session. */
data class GpuSelection(
    val identity: GpuIdentity,
    val mode: GpuMode,
    val reason: String,
    /** The driver is untested on this exact GPU; the guest falls back to software if it fails. */
    val experimental: Boolean,
)

/**
 * The driver table: which open Mesa driver fits which phone GPU, all pure.
 *
 * Coverage follows the drivers the guest ships:
 * - Turnip/freedreno KGSL (lfdevs/mesa-for-android-container): Adreno 6xx, 7xx and 8xx; 5xx has
 *   GL through freedreno. Older parts are attempted and fall back.
 * - PanVK kbase (zenithblue-oss/panvk-kbase-android, the universal v6..v14 ICD): Bifrost (G71..G76,
 *   G52, G31), Valhall (G57, G68, G77, G78, G310..G715) and 5th gen (G720, G620, G725, G925, G1).
 *   Validated on the G615 (arch v11); every other arch is experimental. Midgard (T-series) has no
 *   PanVK path and stays on software.
 * - RADV sgpu (Miu-exe/mesa-for-android-container, branch xclipse): validated on the Xclipse 920
 *   (Exynos 2200); the 530, 540, 940 and 950 share the RDNA family and are tried experimentally.
 * - PowerVR (IMG) has no open driver that reaches the Android kernel interface: software.
 */
object GpuProfiles {
    /** Exynos SoC ids (`Build.SOC_MODEL`) that carry an Xclipse GPU, with its name. */
    val XCLIPSE_SOCS: Map<String, String> =
        mapOf(
            "s5e9925" to "Xclipse 920", // Exynos 2200
            "s5e9945" to "Xclipse 940", // Exynos 2400 / 2400e
            "s5e9955" to "Xclipse 950", // Exynos 2500
            "s5e8845" to "Xclipse 530", // Exynos 1480 (Galaxy A55, A35)
            "s5e8855" to "Xclipse 540", // Exynos 1580 (Galaxy A56)
        )

    /** Xclipse models a RADV sgpu build has been validated on. */
    val XCLIPSE_VALIDATED = setOf("Xclipse 920")

    /** Mali architectures the PanVK kbase ICD has been validated on. */
    val MALI_VALIDATED_ARCH = setOf(11)

    /** Google Tensor SoC ids: G1..G4 carry Mali; G5 (laguna) carries PowerVR. */
    private val TENSOR_MALI = setOf("gs101", "gs201", "zuma", "zumapro")

    fun identify(
        renderer: String?,
        socManufacturer: String?,
        socModel: String?,
    ): GpuIdentity {
        val r = renderer?.trim().orEmpty()
        identifyRenderer(r)?.let { return it }
        val soc = socModel?.trim()?.lowercase().orEmpty()
        val maker = socManufacturer?.trim()?.lowercase().orEmpty()
        XCLIPSE_SOCS[soc]?.let { return GpuIdentity(GpuVendor.XCLIPSE, it) }
        return when {
            maker == "qti" || maker.contains("qualcomm") -> GpuIdentity(GpuVendor.ADRENO, "Adreno")
            soc in TENSOR_MALI -> GpuIdentity(GpuVendor.MALI, "Mali ($soc)")
            maker == "google" && soc == "laguna" -> GpuIdentity(GpuVendor.POWERVR, "PowerVR ($soc)")
            // Other Exynos parts (s5e8825 = Exynos 1280, ...) are Mali.
            maker == "samsung" && soc.startsWith("s5e") -> GpuIdentity(GpuVendor.MALI, "Mali ($soc)")
            else -> GpuIdentity(GpuVendor.UNKNOWN, r.ifEmpty { "unknown ($maker $soc)".trim() })
        }
    }

    private val ADRENO = Regex("""Adreno.*?(\d)(\d{2})""", RegexOption.IGNORE_CASE)
    private val MALI = Regex("""(Mali|Immortalis)-?\s*([GT])(\d+)""", RegexOption.IGNORE_CASE)

    private fun identifyRenderer(r: String): GpuIdentity? {
        if (r.isEmpty()) return null
        ADRENO.find(r)?.let { m ->
            return GpuIdentity(GpuVendor.ADRENO, "Adreno ${m.groupValues[1]}${m.groupValues[2]}", m.groupValues[1].toInt())
        }
        if (r.contains("Xclipse", ignoreCase = true)) {
            val model = Regex("""Xclipse\s*(\d+)""", RegexOption.IGNORE_CASE).find(r)?.let { "Xclipse ${it.groupValues[1]}" } ?: "Xclipse"
            return GpuIdentity(GpuVendor.XCLIPSE, model)
        }
        if (r.contains("Mali-G1", ignoreCase = true)) return GpuIdentity(GpuVendor.MALI, "Mali-G1", 14)
        MALI.find(r)?.let { m ->
            val series = m.groupValues[2].uppercase()
            val number = m.groupValues[3].toInt()
            val name = "${m.groupValues[1].replaceFirstChar { it.uppercase() }}-$series$number"
            return GpuIdentity(GpuVendor.MALI, name, maliArch(series, number))
        }
        if (r.contains("PowerVR", ignoreCase = true) || r.contains("IMG ", ignoreCase = true)) {
            return GpuIdentity(GpuVendor.POWERVR, r)
        }
        return null
    }

    /** PanVK's architecture major for a Mali product name. */
    fun maliArch(
        series: String,
        number: Int,
    ): Int =
        if (series == "T") {
            if (number >= 860) 5 else 4 // Midgard
        } else {
            when (number) {
                71, 51 -> 6
                72, 52, 31, 76 -> 7
                77, 57, 68, 78 -> 9
                710, 610, 510, 310 -> 10
                715, 615 -> 11
                720, 620 -> 12
                725, 625, 925 -> 13
                else -> if (number in 700..999) 12 else 9
            }
        }

    fun select(probe: GpuProbe): GpuSelection {
        val id = identify(probe.renderer, probe.socManufacturer, probe.socModel)
        fun hw(
            mode: GpuMode,
            node: String,
            experimental: Boolean,
            what: String,
        ): GpuSelection =
            when {
                mode !in probe.installed ->
                    GpuSelection(id, GpuMode.SOFTWARE, "$what: the guest has no ${mode.value} driver installed", false)
                node !in probe.usableNodes ->
                    GpuSelection(id, GpuMode.SOFTWARE, "$what: $node is not accessible to apps on this device", false)
                else -> GpuSelection(id, mode, what, experimental)
            }
        return when (id.vendor) {
            GpuVendor.ADRENO ->
                hw(GpuMode.KGSL, GpuModeRule.KGSL_DEVICE, (id.arch ?: 6) < 6, "${id.model} via Turnip/freedreno (KGSL)")
            GpuVendor.MALI ->
                if (id.arch != null && id.arch < 6) {
                    GpuSelection(id, GpuMode.SOFTWARE, "${id.model} is Midgard: no PanVK support", false)
                } else {
                    hw(GpuMode.MALI, GpuModeRule.MALI_DEVICE, id.arch !in MALI_VALIDATED_ARCH, "${id.model} via PanVK (kbase) + Zink")
                }
            GpuVendor.XCLIPSE ->
                hw(GpuMode.XCLIPSE, GpuModeRule.DRI_RENDER_DEVICE, id.model !in XCLIPSE_VALIDATED, "${id.model} via RADV (sgpu) + Zink")
            GpuVendor.POWERVR ->
                GpuSelection(id, GpuMode.SOFTWARE, "${id.model}: no open driver for the Android PowerVR kernel interface", false)
            GpuVendor.UNKNOWN ->
                GpuSelection(id, GpuMode.SOFTWARE, "${id.model}: unrecognised GPU", false)
        }
    }
}
