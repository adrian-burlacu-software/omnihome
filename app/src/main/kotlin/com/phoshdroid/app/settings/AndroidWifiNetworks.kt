package com.phoshdroid.app.settings

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.net.TrafficStats
import android.os.Process
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import android.os.FileObserver
import android.os.Handler
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.phoshdroid.app.launch.DisplayLaunch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** On-demand scan/connection backend for Omarchy's built-in network list and password form. */
internal class AndroidWifiNetworks(
    private val context: Context,
    private val directory: File,
    private val main: Handler,
    private val displayId: Int?,
    private val requestAccess: () -> Unit,
) {
    private val requests = File(directory, "wifi-requests")
    private val wifi get() = context.getSystemService(WifiManager::class.java)
    private var observeUntil = 0L
    private var ping: Any? = null
    private var probing = false
    private var executor = Executors.newSingleThreadExecutor()
    private val metricsTick = object : Runnable {
        override fun run() {
            if (!running || SystemClock.elapsedRealtime() >= observeUntil) return
            publish()
            if (!probing) {
                probing = true
                executor.execute {
                    val measured = measurePing()
                    main.post { probing = false; if (running) ping = measured }
                }
            }
            main.postDelayed(this, 1500)
        }
    }
    private var observer: FileObserver? = null
    private var running = false
    private var lastScan = -30_000L
    private var scanning = false
    private var status = "idle"
    private var rows = emptyList<WifiAccessPoint>()
    private var joinId = ""
    private var joinStatus = ""
    private var joinStartedAt = 0L
    private val scanTimeout = Runnable {
        if (running && scanning) { scanning = false; status = "cached"; readResults(); publish() }
    }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == WifiJoinActivity.RESULT_ACTION) {
                if (intent.getStringExtra("id") != joinId) return
                joinStatus = intent.getStringExtra("status") ?: "failed"
            } else {
                // Read passive scan broadcasts only while the panel/test has an active lease
                // or our explicitly requested scan is still pending.
                if (status == "idle" || (!scanning && SystemClock.elapsedRealtime() >= observeUntil)) return
                scanning = false
                main.removeCallbacks(scanTimeout)
                status = if (intent.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED, false)) "ready" else "cached"
                readResults()
            }
            publish()
        }
    }

    private val joinReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = receiver.onReceive(context, intent)
    }

    fun start() {
        if (executor.isShutdown) executor = Executors.newSingleThreadExecutor()
        if (!usableDirectory(requests)) return
        requests.listFiles()?.take(64)?.forEach { it.delete() }
        // SCAN_RESULTS_AVAILABLE_ACTION is a protected system broadcast; Wi-Fi may run
        // under a privileged UID other than system. Join results remain app-private.
        ContextCompat.registerReceiver(context, receiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION), ContextCompat.RECEIVER_EXPORTED)
        ContextCompat.registerReceiver(context, joinReceiver, IntentFilter(WifiJoinActivity.RESULT_ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
        running = true
        observer = object : FileObserver(requests, MOVED_TO or CLOSE_WRITE) {
            override fun onEvent(event: Int, path: String?) {
                if (path?.endsWith(".request") == true) main.post { takeRequests() }
            }
        }.also { it.startWatching() }
        publish()
    }

    fun stop() {
        if (!running) return
        running = false
        observer?.stopWatching()
        observer = null
        main.removeCallbacks(scanTimeout)
        main.removeCallbacks(metricsTick)
        executor.shutdownNow()
        runCatching { context.unregisterReceiver(receiver) }
        runCatching { context.unregisterReceiver(joinReceiver) }
        File(directory, "wifi.json").delete()
        requests.listFiles()?.take(64)?.forEach { it.delete() }
    }

    private fun permitted(): Boolean = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
        context.getSystemService(LocationManager::class.java)?.isLocationEnabled == true

    private fun scan() {
        if (!permitted()) {
            rows = emptyList(); scanning = false; status = "permission"; publish()
            return // The existing header access button owns the optional permission request.
        }
        if (wifi?.isWifiEnabled != true) {
            rows = emptyList(); scanning = false; status = "off"; publish(); return
        }
        readResults()
        val now = SystemClock.elapsedRealtime()
        if (now - lastScan < 30_000) { status = "cached"; publish(); return }
        lastScan = now
        @Suppress("DEPRECATION")
        val accepted = runCatching { wifi?.startScan() == true }.getOrDefault(false)
        scanning = accepted
        status = if (accepted) "scanning" else "cached"
        if (accepted) { main.removeCallbacks(scanTimeout); main.postDelayed(scanTimeout, 12_000) }
        publish()
    }

    @Suppress("DEPRECATION", "MissingPermission")
    private fun readResults() {
        if (!permitted()) { rows = emptyList(); status = "permission"; return }
        val elapsed = SystemClock.elapsedRealtime()
        val now = System.currentTimeMillis()
        rows = runCatching {
            WifiNetworkModel.rows(wifi?.scanResults.orEmpty().take(256).map { result ->
                WifiAccessPoint(result.SSID, WifiNetworkModel.security(result.capabilities),
                    WifiManager.calculateSignalLevel(result.level, 101), now - (elapsed - result.timestamp / 1000))
            }, now)
        }.getOrElse { status = "unavailable"; emptyList() }
    }

    private fun takeRequests() {
        if (!running || !usableDirectory(requests)) return
        for (file in requests.listFiles().orEmpty().filter { it.name.endsWith(".request") }.take(16)) {
            val request = runCatching {
                if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) ||
                    file.length() !in 1..2048 || System.currentTimeMillis() - file.lastModified() !in 0..30_000) return@runCatching null
                val bytes = Files.newInputStream(file.toPath(), LinkOption.NOFOLLOW_LINKS).use { stream ->
                    val buffer = ByteArray(2049)
                    buffer.copyOf(stream.read(buffer).coerceAtLeast(0))
                }
                if (bytes.size > 2048) null else JSONObject(bytes.toString(Charsets.UTF_8))
            }.getOrNull()
            file.delete() // Includes the passphrase: consume once, never log or retain it.
            if (request == null) continue
            when (request.optString("action")) {
                "scan" -> scan()
                "observe" -> {
                    val inactive = SystemClock.elapsedRealtime() >= observeUntil
                    observeUntil = SystemClock.elapsedRealtime() + 15_000
                    if (inactive) { main.removeCallbacks(metricsTick); metricsTick.run() }
                }
                "access" -> requestAccess()
                "connect" -> join(request)
            }
        }
    }

    private fun join(request: JSONObject) {
        val now = SystemClock.elapsedRealtime()
        if (joinStatus == "confirming" && now - joinStartedAt < 120_000) return
        val id = request.optString("id")
        if (!id.matches(Regex("[a-f0-9]{32}"))) return
        val ssid = request.optString("ssid")
        val security = request.optString("security")
        val password = request.optString("password")
        joinId = id
        joinStatus = if (WifiNetworkModel.validCredentials(ssid, security, password)) "confirming" else "invalid"
        joinStartedAt = now
        publish()
        if (joinStatus != "confirming") return
        try {
            DisplayLaunch.start(context, Intent(context, WifiJoinActivity::class.java)
                .putExtra("id", id).putExtra("ssid", ssid).putExtra("security", security)
                .putExtra("password", password).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), displayId)
        } catch (_: Exception) { joinStatus = "unavailable"; publish() }
    }

    private fun measurePing(): Any? {
        var process: java.lang.Process? = null
        return try {
            process = ProcessBuilder("/system/bin/ping", "-n", "-c", "1", "-W", "1", "1.1.1.1")
                .redirectErrorStream(true).start()
            if (!process.waitFor(2, TimeUnit.SECONDS)) return null
            val output = process.inputStream.bufferedReader().readText().take(4096)
            val match = Regex("time[=<]([0-9.]+)").find(output)
            match?.groupValues?.get(1)?.toDoubleOrNull()
                ?: if ("packets transmitted" in output) "" else null
        } catch (_: Exception) { null } finally { process?.destroy() }
    }

    private fun publish() {
        if (!running || !usableDirectory(directory)) return
        val now = System.currentTimeMillis()
        val items = JSONArray()
        for (row in WifiNetworkModel.rows(rows, now)) items.put(JSONObject()
            .put("ssid", row.ssid).put("security", row.security).put("signal", row.signal).put("seenAt", row.seenAt))
        val body = JSONObject().put("schema", 1).put("timestamp", now).put("scanning", scanning)
            .put("status", status).put("networks", items).put("joinId", joinId).put("joinStatus", joinStatus)
        if (SystemClock.elapsedRealtime() < observeUntil) {
            val rx = TrafficStats.getUidRxBytes(Process.myUid())
            val tx = TrafficStats.getUidTxBytes(Process.myUid())
            if (rx >= 0 && tx >= 0) body.put("rx_bytes", rx).put("tx_bytes", tx)
            ping?.let { body.put("internet_ping_ms", it) }
        }
        writeSnapshot(directory, "wifi.json", body.toString())
    }
}
