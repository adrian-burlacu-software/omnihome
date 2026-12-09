package com.phoshdroid.app.launch

import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest
import java.util.Properties

/** Check the library cohort before updating the desktop or its native overlay. */
object GuestRuntimeCompatibility {
    const val MANIFEST_ASSET = "guest-runtime.properties"

    /**
     * Stable 64-hex sentinel target identity used when a product flavour declares
     * `cohort=none` (the headless Agent image carries no desktop graphics stack).
     * Keeps callers that require a 64-hex targetId working without requiring a
     * desktop graphics package cohort.
     */
    const val NO_COHORT_TARGET_ID = "0000000000000000000000000000000000000000000000000000000000000000"

    private val AGENT_REQUIRED_PATHS = listOf("usr/bin/bash", "usr/bin/python3")

    data class Requirement(
        val version: String,
        val manifestSha256: String,
        val targetId: String? = null,
        val cohortRequired: Boolean = true,
    ) {
        companion object {
            fun read(input: InputStream): Requirement {
                val values = Properties().apply { load(input) }
                require(values.getProperty("format") == "1") { "Unsupported guest runtime requirement" }
                val cohort = values.getProperty("cohort")
                if (cohort == "none") {
                    require(
                        values.getProperty("graphics_version") == null &&
                            values.getProperty("graphics_manifest_sha256") == null,
                    ) { "A no-cohort runtime requirement must not declare graphics cohort fields" }
                    val targetId = values.getProperty("target_id") ?: NO_COHORT_TARGET_ID
                    require(targetId.matches(Regex("[0-9a-f]{64}"))) { "Invalid package target identity" }
                    return Requirement(
                        version = "",
                        manifestSha256 = "",
                        targetId = targetId,
                        cohortRequired = false,
                    )
                }
                require(cohort == null || cohort == "graphics") { "Unsupported guest runtime cohort mode" }
                val version = values.getProperty("graphics_version", "")
                val hash = values.getProperty("graphics_manifest_sha256", "")
                val targetId = values.getProperty("target_id")
                require(version.matches(Regex("[A-Za-z0-9.+_-]+"))) { "Invalid graphics version" }
                require(hash.matches(Regex("[0-9a-f]{64}"))) { "Invalid graphics manifest hash" }
                require(targetId == null || targetId.matches(Regex("[0-9a-f]{64}"))) { "Invalid package target identity" }
                return Requirement(version, hash, targetId, cohortRequired = true)
            }
        }
    }

    /**
     * A matching graphics build alone does not establish the package target:
     * Qt/media/font/provider updates can leave the graphics build unchanged.
     * This marker is written by fresh-image validation or a validated clone.
     * It records the last accepted distribution target, not arbitrary later
     * packages installed by the user, and is checked before root publication.
     *
     * Product flavours that declare `cohort=none` carry no desktop graphics
     * stack (for example standalone Omdroid Agent) and skip the desktop
     * graphics cohort check, verifying only the headless guest binaries.
     */
    fun checkTarget(root: File, requirement: Requirement) {
        if (!requirement.cohortRequired) {
            checkNoCohortRoot(root)
            return
        }
        check(root, requirement)
        val targetId = checkNotNull(requirement.targetId) { "The APK has no package target identity" }
        val marker = File(root, "usr/share/omdroid/runtime-target")
        check(Files.isRegularFile(marker.toPath(), NOFOLLOW_LINKS) && marker.length() <= 65 &&
            marker.readText().trim() == targetId) { "The guest requires a complete package migration" }
    }

    /** Read-only: an incompatible existing guest remains usable with its prior APK. */
    fun check(root: File, requirement: Requirement) {
        if (!requirement.cohortRequired) {
            checkNoCohortRoot(root)
            return
        }
        val packageDir = File(root, "var/lib/pacman/local/omdroid-graphics-runtime-${requirement.version}")
        val desc = File(packageDir, "desc")
        check(desc.isFile) { "The required graphics package is not installed" }
        val fields = desc.readText().trim().split("\n\n").associate { block ->
            val lines = block.lines()
            lines.first() to lines.drop(1)
        }
        check(fields["%NAME%"] == listOf("omdroid-graphics-runtime") &&
            fields["%VERSION%"] == listOf(requirement.version) &&
            fields["%ARCH%"] == listOf("aarch64")) { "The graphics package metadata does not match" }
        val manifest = File(root, "usr/share/omdroid/graphics-runtime.json")
        check(manifest.isFile) { "The graphics package is incomplete" }
        val actual = MessageDigest.getInstance("SHA-256").digest(manifest.readBytes())
            .joinToString("") { "%02x".format(it) }
        check(actual == requirement.manifestSha256) { "The graphics build cohort does not match this APK" }
    }

    private fun checkNoCohortRoot(root: File) {
        check(Files.isDirectory(root.toPath(), NOFOLLOW_LINKS)) { "The guest root directory is missing" }
        for (path in AGENT_REQUIRED_PATHS) {
            check(Files.exists(File(root, path).toPath(), NOFOLLOW_LINKS)) {
                "The headless guest runtime is missing required binary: $path"
            }
        }
    }
}
