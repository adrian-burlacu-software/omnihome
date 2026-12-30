pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "Phoshdroid"

include(":app")

// Termux terminal emulator library
include(":terminal-emulator")
project(":terminal-emulator").projectDir = file("termux-app/terminal-emulator")

// Termux terminal view widget (required by termux-shared)
include(":terminal-view")
project(":terminal-view").projectDir = file("termux-app/terminal-view")

// Termux shared utilities
include(":termux-shared")
project(":termux-shared").projectDir = file("termux-app/termux-shared")


// Omnihome: the Android half of the desktop's display (direct display).
include(":direct-display")
