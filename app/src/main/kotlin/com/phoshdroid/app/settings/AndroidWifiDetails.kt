package com.phoshdroid.app.settings

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import java.net.Inet4Address
import java.net.Inet6Address

/** Current Wi-Fi link only. The optional SSID is read only with the user's location access. */
object AndroidWifiDetails {
    fun read(connectivity: ConnectivityManager?, wifi: WifiManager?, candidates: Collection<Network>,
             nameAccess: Boolean = false): Map<String, Any?> {
        val result = linkedMapOf<String, Any?>(
            "wifiName" to null,
            "wifiAddress" to null, "wifiGateway" to null, "wifiDns" to null,
            "wifiIpv4" to null, "wifiIpv6" to null,
            "wifiSignalDbm" to null, "wifiSignalPercent" to null,
            "wifiFrequencyMhz" to null, "wifiLinkSpeedMbps" to null,
        )
        if (connectivity == null) return result
        val ordered = listOfNotNull(runCatching { connectivity.activeNetwork }.getOrNull()) + candidates
        val links = ordered.distinct().mapNotNull { network ->
            val caps = runCatching { connectivity.getNetworkCapabilities(network) }.getOrNull()
            if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) network to caps else null
        }
        val selected = links.firstOrNull() ?: return result
        val properties = runCatching { connectivity.getLinkProperties(selected.first) }.getOrNull()
        if (properties != null) {
            // Show assigned addresses, including older privacy addresses still valid for
            // existing connections. LinkAddress preference flags are not an assignment test.
            val addresses = properties.linkAddresses.map { it.address }
                .filterNot { it.isLoopbackAddress || it.isLinkLocalAddress }
            val address = addresses.firstOrNull { it is Inet4Address } ?: addresses.firstOrNull()
            val gateways = properties.routes.filter { it.isDefaultRoute }.mapNotNull { it.gateway }
            val gateway = gateways.firstOrNull { it is Inet4Address } ?: gateways.firstOrNull()
            result["wifiAddress"] = address?.hostAddress?.substringBefore('%')
            result["wifiIpv4"] = addresses.filterIsInstance<Inet4Address>().take(4)
                .sortedWith(NetworkAddressOrder)
                .mapNotNull { it.hostAddress }.distinct().joinToString(", ").ifEmpty { null }
            result["wifiIpv6"] = addresses.filterIsInstance<Inet6Address>().take(4)
                .sortedWith(NetworkAddressOrder)
                .mapNotNull { it.hostAddress?.substringBefore('%') }.distinct().joinToString(", ").ifEmpty { null }
            result["wifiGateway"] = gateway?.hostAddress?.substringBefore('%')
            result["wifiDns"] = properties.dnsServers.take(4)
                .sortedWith(NetworkAddressOrder)
                .mapNotNull { it.hostAddress?.substringBefore('%') }.joinToString(", ").ifEmpty { null }
        }
        // transportInfo is the current API. Some platform versions omit it from a
        // non-location callback; the older API still exposes non-sensitive link metrics.
        @Suppress("DEPRECATION")
        val info = selected.second.transportInfo as? WifiInfo
            ?: runCatching { wifi?.connectionInfo }.getOrNull()
        if (info != null) {
            val rssi = info.rssi.takeIf { it in -126..-1 }
            result["wifiSignalDbm"] = rssi
            result["wifiSignalPercent"] = runCatching {
                if (rssi != null && wifi != null && wifi.maxSignalLevel > 0)
                    wifi.calculateSignalLevel(rssi) * 100 / wifi.maxSignalLevel else null
            }.getOrNull()
            result["wifiFrequencyMhz"] = info.frequency.takeIf { it in 1..100_000 }
            result["wifiLinkSpeedMbps"] = info.linkSpeed.takeIf { it in 1..100_000 }
        }
        if (nameAccess) {
            // getNetworkCapabilities redacts SSIDs even when permission is granted. The
            // synchronous compatibility API rechecks permission/location on every read, so
            // revocation cannot leave a cached name. Do not attach the primary link's name
            // to an ambiguous secondary Wi-Fi connection on devices with concurrent links.
            @Suppress("DEPRECATION")
            val current = if (links.size == 1) runCatching { wifi?.connectionInfo }.getOrNull() else null
            result["wifiName"] = WifiNetworkName.display(current?.ssid)
        }
        return result
    }
}
