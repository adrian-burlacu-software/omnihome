package com.phoshdroid.app.settings

internal object BluetoothDeviceModel {
    const val MAX_DEVICES = 64
    const val MAX_AGE_MS = 120_000L
    fun validId(value: String) = value.matches(Regex("[a-f0-9]{32}"))
    fun displayName(value: String?): String = value.orEmpty().filterNot {
        it.code < 32 || it.code in 127..159 || it.code in 0x202a..0x202e || it.code in 0x2066..0x2069
    }.trim().take(128)
    fun fresh(seenAt: Long, now: Long) = now - seenAt in 0..MAX_AGE_MS
    fun validAction(action: String, device: String) = when (action) {
        "observe", "stop", "scan", "access", "power", "manage" -> device.isEmpty()
        "pair" -> validId(device)
        else -> false
    }
}
