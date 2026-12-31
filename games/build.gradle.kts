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
        versionCode = 1
        versionName = "0.1"
    }
    buildFeatures.aidl = true
    sourceSets.getByName("main").apply {
        aidl.directories.add(rootProject.file("game-window/aidl").path)
        kotlin.directories.add(rootProject.file("game-window/kotlin").path)
    }
}
