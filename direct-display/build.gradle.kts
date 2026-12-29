// Omnihome: the Android half of direct display (Settings > Direct display, experimental): lends
// Android's display buffers to Hyprland's direct display backend and shows what it draws.
// One small native library, in its own module so no upstream file carries it.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.omnihome.directdisplay"
    ndkVersion = "29.0.14206865"
    defaultConfig {
        minSdk = 31
        ndk { abiFilters += listOf("arm64-v8a") }
        externalNativeBuild { cmake { arguments += "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON" } }
    }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt") } }
}
