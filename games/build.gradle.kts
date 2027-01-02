plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.phoshdroid.games"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "com.phoshdroid.games"
        minSdk = 31
        targetSdk = 35
        versionCode = 2
        versionName = "0.2"
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            // Release signing is finalized in root build.gradle.kts so :games
            // shares the exact certificate with :app (required by GameLink).
        }
    }
    buildFeatures.aidl = true
    sourceSets.getByName("main").apply {
        aidl.directories.add(rootProject.file("game-window/aidl").path)
        kotlin.directories.add(rootProject.file("game-window/kotlin").path)
    }
}
