package com.phoshdroid.app.launch

/** Which guest workload `ProotService` is currently hosting. */
enum class SessionKind {
    /** Full graphical desktop (Hyprland on the direct display -> Omarchy shell). */
    DESKTOP,

    /** Headless local AI inference session (TensorFold engine + loopback chat proxy). */
    AI,
}
