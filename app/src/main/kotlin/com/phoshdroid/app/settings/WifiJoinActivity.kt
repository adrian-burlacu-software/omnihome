package com.phoshdroid.app.settings

import android.app.Activity
import android.content.Intent
import android.net.wifi.WifiNetworkSuggestion
import android.os.Bundle
import android.provider.Settings

/** Routes the native widget's form through Android's mandatory saved-network confirmation. */
class WifiJoinActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        val ssid = intent.getStringExtra("ssid") ?: ""
        val security = intent.getStringExtra("security") ?: ""
        val password = intent.getStringExtra("password") ?: ""
        intent.removeExtra("password")
        if (!WifiNetworkModel.validCredentials(ssid, security, password)) {
            complete("invalid")
            return
        }
        try {
            val builder = WifiNetworkSuggestion.Builder().setSsid(ssid)
            when (security) {
                "wpa2" -> builder.setWpa2Passphrase(password)
                "wpa3" -> builder.setWpa3Passphrase(password)
                "owe" -> builder.setIsEnhancedOpen(true)
            }
            val confirmation = Intent(Settings.ACTION_WIFI_ADD_NETWORKS)
                .putParcelableArrayListExtra(Settings.EXTRA_WIFI_NETWORK_LIST, arrayListOf(builder.build()))
            @Suppress("DEPRECATION")
            startActivityForResult(confirmation, 1)
        } catch (_: Exception) {
            complete("unavailable")
        }
    }

    @Deprecated("Used for the platform Wi-Fi confirmation result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 1) return
        val result = data?.getIntegerArrayListExtra(Settings.EXTRA_WIFI_NETWORK_RESULT_LIST)?.firstOrNull()
        complete(when {
            resultCode != RESULT_OK -> "cancelled"
            result == Settings.ADD_WIFI_RESULT_SUCCESS -> "saved"
            result == Settings.ADD_WIFI_RESULT_ALREADY_EXISTS -> "exists"
            else -> "failed"
        })
    }

    private fun complete(status: String) {
        sendBroadcast(Intent(RESULT_ACTION).setPackage(packageName)
            .putExtra("id", intent.getStringExtra("id")).putExtra("status", status))
        finish()
    }

    companion object { const val RESULT_ACTION = "com.phoshdroid.app.WIFI_JOIN_RESULT" }
}
