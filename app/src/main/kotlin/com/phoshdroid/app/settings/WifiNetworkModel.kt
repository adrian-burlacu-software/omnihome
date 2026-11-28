package com.phoshdroid.app.settings

/** Primitive scan data: no saved profiles or passwords are exported to the guest. */
internal data class WifiAccessPoint(val ssid: String, val security: String, val signal: Int, val seenAt: Long)

internal object WifiNetworkModel {
    const val MAX_NETWORKS = 32
    const val MAX_AGE_MS = 120_000L
    val securityTypes = setOf("open", "owe", "wpa2", "wpa3", "unsupported")

    fun validSsid(ssid: String): Boolean = ssid.isNotEmpty() && ssid.toByteArray(Charsets.UTF_8).size <= 32 &&
        ssid.none { it.code < 32 || it.code in 127..159 || it.code in 0x202a..0x202e || it.code in 0x2066..0x2069 }

    fun security(capabilities: String): String = when {
        "EAP" in capabilities || "WEP" in capabilities || "WAPI" in capabilities -> "unsupported"
        "PSK" in capabilities -> "wpa2" // WPA2/WPA3 transition networks accept WPA2 credentials.
        "SAE" in capabilities -> "wpa3"
        "OWE" in capabilities -> "owe"
        "RSN" in capabilities || "WPA" in capabilities -> "unsupported"
        else -> "open"
    }

    fun rows(scans: List<WifiAccessPoint>, now: Long): List<WifiAccessPoint> = scans.asSequence()
        .filter { validSsid(it.ssid) && it.security in securityTypes && now - it.seenAt in 0..MAX_AGE_MS }
        .sortedWith(compareByDescending<WifiAccessPoint> { it.signal }.thenBy { it.ssid })
        .distinctBy { it.ssid }.take(MAX_NETWORKS).toList()

    fun validCredentials(ssid: String, security: String, password: String): Boolean {
        if (!validSsid(ssid)) return false
        return when (security) {
            "open", "owe" -> password.isEmpty()
            "wpa2" -> password.length in 8..63 && password.all { it.code in 32..126 }
            "wpa3" -> password.length in 1..63 && password.all { it.code in 32..126 }
            else -> false
        }
    }
}
