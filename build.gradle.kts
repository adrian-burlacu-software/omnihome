import java.io.File
import java.nio.file.Files
import java.util.Properties
import org.gradle.api.GradleException

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    // Select the compiler used by AGP built-in Kotlin without applying a second Android plugin.
    alias(libs.plugins.kotlin.jvm) apply false
}

// Make jitpack available to all subprojects (required by termux-shared → hiddenapibypass)
allprojects {
    repositories {
        google()
        mavenCentral()
        maven(url = "https://jitpack.io")
    }
}

// Finalize after each embedded module's own DSL so its upstream template cannot
// overwrite the host compile SDK. Target SDK remains a separate behavior choice.
// Also wire shared release signing for our two application modules (:app and :games)
// so both always carry the same certificate (required by GameLink SIGNATURE_MATCH).
subprojects {
    pluginManager.withPlugin("com.android.application") {
        extensions.configure<com.android.build.api.variant.ApplicationAndroidComponentsExtension> {
            finalizeDsl { extension ->
                extension.compileSdk { version = release(37) { minorApiLevel = 2 } }
                if (project.path == ":app" || project.path == ":games") {
                    fun resolvePath(raw: String): File {
                        val expanded =
                            if (raw.startsWith("~/")) {
                                System.getProperty("user.home") + raw.removePrefix("~")
                            } else {
                                raw
                            }
                        val candidate = File(expanded)
                        return if (candidate.isAbsolute) candidate else rootProject.file(expanded)
                    }

                    fun propOrEnv(name: String): String? =
                        providers.gradleProperty(name).orNull
                            ?: providers.environmentVariable(name).orNull

                    val fileProps = Properties()
                    var signingFileLoaded = false
                    val explicitSigningFile = propOrEnv("OMDROID_SIGNING_PROPERTIES")?.trim()?.takeIf { it.isNotEmpty() }
                    if (explicitSigningFile != null) {
                        val resolved = resolvePath(explicitSigningFile)
                        if (!resolved.isFile) {
                            throw GradleException(
                                "OMDROID_SIGNING_PROPERTIES points to a missing file: ${resolved.absolutePath}",
                            )
                        }
                        resolved.inputStream().use { fileProps.load(it) }
                        signingFileLoaded = true
                    } else {
                        val defaultSigningFile = rootProject.file("signing.properties")
                        val defaultPath = defaultSigningFile.toPath()
                        if (Files.isSymbolicLink(defaultPath) && !defaultSigningFile.isFile) {
                            throw GradleException(
                                "signing.properties is a broken symlink -> ${Files.readSymbolicLink(defaultPath)}",
                            )
                        }
                        if (defaultSigningFile.isFile) {
                            defaultSigningFile.inputStream().use { fileProps.load(it) }
                            signingFileLoaded = true
                        }
                    }

                    fun resolveSecret(name: String): String? =
                        propOrEnv(name)?.takeIf { it.isNotEmpty() }
                            ?: fileProps.getProperty(name)?.takeIf { it.isNotEmpty() }

                    fun resolveValue(name: String): String? =
                        propOrEnv(name)?.trim()?.takeIf { it.isNotEmpty() }
                            ?: fileProps.getProperty(name)?.trim()?.takeIf { it.isNotEmpty() }

                    val storeFilePath = resolveValue("OMDROID_RELEASE_STORE_FILE")
                    val storePassword = resolveSecret("OMDROID_RELEASE_STORE_PASSWORD")
                    val keyAlias = resolveValue("OMDROID_RELEASE_KEY_ALIAS")
                    val keyPassword = resolveSecret("OMDROID_RELEASE_KEY_PASSWORD")
                    val requireReleaseSigning =
                        propOrEnv("OMDROID_REQUIRE_RELEASE_SIGNING")?.trim()?.equals("true", ignoreCase = true) == true

                    val anyConfigured =
                        signingFileLoaded ||
                            listOf(storeFilePath, storePassword, keyAlias, keyPassword).any { !it.isNullOrEmpty() }

                    if (anyConfigured) {
                        val missing = buildList {
                            if (storeFilePath.isNullOrEmpty()) add("OMDROID_RELEASE_STORE_FILE")
                            if (storePassword.isNullOrEmpty()) add("OMDROID_RELEASE_STORE_PASSWORD")
                            if (keyAlias.isNullOrEmpty()) add("OMDROID_RELEASE_KEY_ALIAS")
                            if (keyPassword.isNullOrEmpty()) add("OMDROID_RELEASE_KEY_PASSWORD")
                        }
                        if (missing.isNotEmpty()) {
                            throw GradleException(
                                "Incomplete Omdroid release signing configuration (missing: ${missing.joinToString(", ")}). " +
                                    "Set all four OMDROID_RELEASE_* properties in signing.properties, Gradle properties, or env vars.",
                            )
                        }
                        val keystoreFile = resolvePath(storeFilePath!!)
                        if (!keystoreFile.isFile) {
                            throw GradleException(
                                "Omdroid release keystore not found: ${keystoreFile.absolutePath}",
                            )
                        }
                        val releaseSigning =
                            extension.signingConfigs.maybeCreate("release").apply {
                                storeFile = keystoreFile
                                this.storePassword = storePassword
                                this.keyAlias = keyAlias
                                this.keyPassword = keyPassword
                            }
                        extension.buildTypes.getByName("release").signingConfig = releaseSigning
                    } else if (requireReleaseSigning) {
                        throw GradleException(
                            "OMDROID_REQUIRE_RELEASE_SIGNING=true but no signing.properties or OMDROID_RELEASE_* credentials were configured.",
                        )
                    } else {
                        // Fall back to the debug keystore only when release signing is completely
                        // unconfigured so CI and fresh contributor builds keep working out of the box.
                        extension.buildTypes.getByName("release").signingConfig =
                            extension.signingConfigs.getByName("debug")
                    }
                }
            }
        }
    }
    pluginManager.withPlugin("com.android.library") {
        extensions.configure<com.android.build.api.variant.LibraryAndroidComponentsExtension> {
            finalizeDsl { it.compileSdk { version = release(37) { minorApiLevel = 2 } } }
        }
    }
}
