package com.phoshdroid.app.settings

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.FileObserver
import android.os.Handler
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.phoshdroid.app.launch.DisplayLaunch
import com.termux.x11.MainActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.UUID

/** Android data/actions for the stock desktop widget. No MAC addresses or pairing keys cross into the guest. */
@SuppressLint("MissingPermission") // Each entry point reads current runtime permissions; service calls can still refuse.
internal class AndroidBluetooth(private val context: Context, private val directory: File,
    private val main: Handler, private val displayId: Int?) {
    private val adapter get() = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val requests = File(directory, "bluetooth-requests")
    private data class Entry(val device: BluetoothDevice, val id: String = UUID.randomUUID().toString().replace("-", ""),
        var name: String? = null, var seenAt: Long = 0)
    private val entries = linkedMapOf<String, Entry>()
    private val profiles = mutableMapOf<Int, BluetoothProfile>()
    private val requestedProfiles = mutableSetOf<Int>()
    private val aclConnected = mutableSetOf<String>()
    private var observer: FileObserver? = null
    private var running = false
    private var leaseUntil = 0L
    private val leases = mutableMapOf<String, Long>()
    private var publishPending = false
    private val publishTick = Runnable { publishPending = false; publish() }
    private var scanUntil = 0L
    private var lastScan = -30_000L
    private var ownsClassicScan = false
    private var ownsLeScan = false
    private var status = "idle"
    private var result = ""
    private var resultDevice = ""
    private var resultStamp = 0L
    private var lastResultKey = ""
    private var lastSemanticSnapshot: String? = null
    private var pairingAddress: String? = null
    private var pairingUntil = 0L
    private var lastActionAt = -1000L
    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            if (SystemClock.elapsedRealtime() >= leaseUntil) { stopScan(); publish(); return }
            refresh()
            main.postDelayed(this, 3000)
        }
    }
    private val scanTimeout = Runnable { stopScan(); publish() }
    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            main.post {
                if (!running || !permitted()) runCatching { adapter?.closeProfileProxy(profile, proxy) }
                else { profiles[profile] = proxy; refresh() }
            }
        }
        override fun onServiceDisconnected(profile: Int) { main.post { profiles.remove(profile); publish() } }
    }
    private val leCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            main.post {
                if (running && ownsLeScan && permitted() && result.isConnectable) {
                    remember(result.device, result.scanRecord?.deviceName, true)
                    schedulePublish()
                }
            }
        }
        override fun onScanFailed(errorCode: Int) { main.post { ownsLeScan = false; if (running) publish() } }
    }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!running) return
            if (intent.action == BluetoothDevice.ACTION_FOUND && !ownsClassicScan) return
            @Suppress("DEPRECATION")
            val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
            if (permitted() && device != null) {
                runCatching {
                    when (intent.action) {
                        BluetoothDevice.ACTION_FOUND -> if (ownsClassicScan) remember(device, intent.getStringExtra(BluetoothDevice.EXTRA_NAME), true)
                        BluetoothDevice.ACTION_ACL_CONNECTED -> { remember(device); aclConnected.add(device.address) }
                        BluetoothDevice.ACTION_ACL_DISCONNECTED -> aclConnected.remove(device.address)
                        BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                            remember(device)
                            if (device.address == pairingAddress && device.bondState != BluetoothDevice.BOND_BONDING) {
                                result = if (device.bondState == BluetoothDevice.BOND_BONDED) "paired" else "not-paired"
                                pairingAddress = null
                            }
                        }
                        BluetoothDevice.ACTION_NAME_CHANGED -> remember(device)
                    }
                }
            }
            if (intent.action == BluetoothAdapter.ACTION_DISCOVERY_FINISHED) ownsClassicScan = false
            if (intent.action == BluetoothDevice.ACTION_FOUND) schedulePublish() else refresh()
        }
    }

    private fun permitted() = context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED

    fun start() {
        if (running || !usableDirectory(requests)) return
        requests.listFiles()?.forEach { it.delete() }
        running = true
        val filter = IntentFilter().apply {
            listOf(BluetoothAdapter.ACTION_STATE_CHANGED, BluetoothAdapter.ACTION_DISCOVERY_FINISHED,
                BluetoothDevice.ACTION_FOUND, BluetoothDevice.ACTION_ACL_CONNECTED, BluetoothDevice.ACTION_ACL_DISCONNECTED,
                BluetoothDevice.ACTION_BOND_STATE_CHANGED, BluetoothDevice.ACTION_NAME_CHANGED).forEach { addAction(it) }
        }
        // These are protected platform broadcasts sent by the Bluetooth service's own UID.
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        observer = object : FileObserver(requests, MOVED_TO or CLOSE_WRITE) {
            override fun onEvent(event: Int, path: String?) {
                if (path?.endsWith(".request") == true) main.post { takeRequests() }
            }
        }.also { it.startWatching() }
        refresh()
    }

    fun stop() {
        if (!running) return
        running = false
        stopScan()
        main.removeCallbacks(tick)
        main.removeCallbacks(publishTick)
        publishPending = false
        leases.clear()
        observer?.stopWatching()
        observer = null
        runCatching { context.unregisterReceiver(receiver) }
        clearDevices()
        lastSemanticSnapshot = null
        requests.listFiles()?.forEach { it.delete() }
        File(directory, "bluetooth.json").delete()
    }

    private fun clearDevices() {
        profiles.forEach { (id, proxy) -> runCatching { adapter?.closeProfileProxy(id, proxy) } }
        profiles.clear(); requestedProfiles.clear(); entries.clear(); aclConnected.clear()
        pairingAddress = null; result = ""; resultDevice = ""
    }

    private fun remember(device: BluetoothDevice, name: String? = null, discovered: Boolean = false) {
        val address = device.address
        if (address !in entries && entries.size >= BluetoothDeviceModel.MAX_DEVICES) {
            val victim = entries.entries.filter { (key, value) ->
                key != pairingAddress && key !in aclConnected &&
                    runCatching { value.device.bondState == BluetoothDevice.BOND_NONE }.getOrDefault(false)
            }.minByOrNull { it.value.seenAt }
            if (victim == null) return
            entries.remove(victim.key)
        }
        val entry = entries.getOrPut(address) { Entry(device) }
        entry.name = name ?: device.name ?: entry.name
        if (discovered) entry.seenAt = System.currentTimeMillis()
    }

    private fun schedulePublish() {
        if (running && !publishPending) { publishPending = true; main.postDelayed(publishTick, 250) }
    }

    fun refreshState() = refresh()

    private fun refresh() {
        if (!running) return
        if (!permitted()) { stopScan(); clearDevices(); status = "permission"; publish(); return }
        if (adapter?.isEnabled != true) { stopScan(); clearDevices(); status = "off"; publish(); return }
        // Reconfirm saved/profile state on the shared eight-second tick so the bar
        // is accurate before opening the panel. This never starts discovery.
        runCatching { adapter?.bondedDevices.orEmpty().take(BluetoothDeviceModel.MAX_DEVICES).forEach { remember(it) } }
        // HID_HOST (4) is a platform profile ID absent from the public SDK constants.
        // getProfileProxy and BluetoothProfile's read-only methods are public; unsupported
        // OEMs may reject this optional query. Never reflect or invoke hidden connect APIs.
        val ids = listOf(BluetoothProfile.HEADSET, BluetoothProfile.A2DP, 4, BluetoothProfile.HEARING_AID) +
            if (Build.VERSION.SDK_INT >= 33) listOf(BluetoothProfile.LE_AUDIO) else emptyList()
        ids.filter { requestedProfiles.add(it) }.forEach { id -> runCatching { adapter?.getProfileProxy(context, profileListener, id) } }
        if (status == "permission" || status == "off" || status == "idle" ||
            status == "recent-scan" && SystemClock.elapsedRealtime() - lastScan >= 30_000) status = "ready"
        if (pairingAddress != null && SystemClock.elapsedRealtime() >= pairingUntil) {
            pairingAddress = null; result = "timeout"
        }
        publish()
    }

    private fun scan() {
        if (!permitted() || adapter?.isEnabled != true) { refresh(); return }
        val now = SystemClock.elapsedRealtime()
        if (now - lastScan < 30_000) { status = "recent-scan"; publish(); return }
        lastScan = now
        scanUntil = now + 12_000
        status = "ready"
        if (pairingAddress == null) { result = ""; resultDevice = "" }
        // Do not take ownership of another application's discovery session.
        ownsClassicScan = runCatching { adapter?.isDiscovering == false && adapter?.startDiscovery() == true }.getOrDefault(false)
        ownsLeScan = runCatching {
            val scanner = adapter?.bluetoothLeScanner ?: return@runCatching false
            scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build(), leCallback)
            true
        }.getOrDefault(false)
        main.removeCallbacks(scanTimeout); main.postDelayed(scanTimeout, 12_000)
        if (!ownsClassicScan && !ownsLeScan) status = "scan-unavailable"
        publish()
    }

    private fun stopScan() {
        main.removeCallbacks(scanTimeout)
        if (ownsClassicScan) runCatching { adapter?.cancelDiscovery() }
        if (ownsLeScan) runCatching { adapter?.bluetoothLeScanner?.stopScan(leCallback) }
        ownsClassicScan = false; ownsLeScan = false; scanUntil = 0
    }

    private fun takeRequests() {
        if (!running || !usableDirectory(requests)) return
        requests.listFiles().orEmpty().filter { it.name.endsWith(".request") }.take(16).forEach { file ->
            val body = runCatching {
                if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) || file.length() !in 1..512 ||
                    System.currentTimeMillis() - file.lastModified() !in 0..30_000) return@runCatching null
                val bytes = Files.newInputStream(file.toPath(), LinkOption.NOFOLLOW_LINKS).use { stream ->
                    val buffer = ByteArray(513)
                    var size = 0
                    while (size < buffer.size) {
                        val count = stream.read(buffer, size, buffer.size - size)
                        if (count <= 0) break
                        size += count
                    }
                    buffer.copyOf(size)
                }
                if (bytes.size > 512) null else JSONObject(bytes.toString(Charsets.UTF_8))
            }.getOrNull()
            file.delete()
            if (body != null) {
                val action = body.optString("action"); val id = body.optString("device"); val client = body.optString("client")
                if (BluetoothDeviceModel.validAction(action, id) && BluetoothDeviceModel.validId(client))
                    runCatching { act(action, id, client) }.onFailure { result = "unavailable"; publish() }
            }
        }
    }

    private fun act(action: String, id: String, client: String) {
        val now = SystemClock.elapsedRealtime()
        leases.entries.removeAll { it.value <= now }
        if (action in setOf("observe", "scan")) {
            if (client !in leases && leases.size >= 8) return
            leases[client] = now + 15_000
            leaseUntil = leases.values.maxOrNull() ?: 0
            main.removeCallbacks(tick); tick.run()
            if (action == "scan") scan()
            return
        }
        if (action == "stop") {
            leases.remove(client); leaseUntil = leases.values.maxOrNull() ?: 0
            if (leaseUntil <= now) { stopScan(); main.removeCallbacks(tick) }
            publish(); return
        }
        if (now - lastActionAt < 500) return
        lastActionAt = now
        when (action) {
            "access" -> requestAccess()
            "manage" -> { stopScan(); open(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
            "power" -> if (!permitted()) requestAccess() else {
                stopScan()
                open(Intent(if (adapter?.isEnabled == false) BluetoothAdapter.ACTION_REQUEST_ENABLE else Settings.ACTION_BLUETOOTH_SETTINGS))
            }
            "pair" -> {
                if (!permitted() || adapter?.isEnabled != true || pairingAddress != null) return
                val entry = entries.values.find { it.id == id } ?: return
                resultDevice = id
                if (!BluetoothDeviceModel.fresh(entry.seenAt, System.currentTimeMillis())) { result = "expired"; publish(); return }
                stopScan()
                if (entry.device.bondState == BluetoothDevice.BOND_BONDED) { result = "paired"; publish(); return }
                result = if (entry.device.createBond()) "pairing" else "failed"
                if (result == "pairing") { pairingAddress = entry.device.address; pairingUntil = now + 120_000 }
                publish()
            }
        }
    }

    private fun requestAccess() {
        val activity = MainActivity.getInstance()?.takeUnless { it.isFinishing || it.isDestroyed } ?: return
        val permissions = arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
            .filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (permissions.isEmpty()) { refresh(); return }
        val prefs = context.getSharedPreferences("bluetooth-access", Context.MODE_PRIVATE)
        if (prefs.getBoolean("asked", false) && permissions.none { activity.shouldShowRequestPermissionRationale(it) })
            open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
        else { prefs.edit().putBoolean("asked", true).apply(); activity.requestPermissions(permissions.toTypedArray(), 8173) }
    }

    private fun open(intent: Intent) { DisplayLaunch.start(context, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), displayId) }

    private fun publish() {
        if (!running || !usableDirectory(directory)) return
        val access = permitted()
        val enabled = runCatching { adapter?.isEnabled == true }.getOrDefault(false)
        val now = System.currentTimeMillis()
        val resultKey = "$result:$resultDevice"
        if (resultKey != lastResultKey) { lastResultKey = resultKey; resultStamp = now }
        val connected = mutableSetOf<String>()
        if (access && enabled) {
            connected.addAll(aclConnected)
            profiles.values.forEach { proxy -> runCatching { proxy.connectedDevices.forEach { remember(it); connected.add(it.address) } } }
        }
        val rows = JSONArray()
        if (access && enabled) {
            val iterator = entries.iterator()
            while (iterator.hasNext()) {
                val (address, entry) = iterator.next()
                val bond = runCatching { entry.device.bondState }.getOrDefault(BluetoothDevice.BOND_NONE)
                if (bond == BluetoothDevice.BOND_NONE && address !in connected && !BluetoothDeviceModel.fresh(entry.seenAt, now)) { iterator.remove(); continue }
                val name = BluetoothDeviceModel.displayName(entry.name).ifEmpty {
                    if (bond != BluetoothDevice.BOND_NONE || address in connected) "Paired device" else ""
                }
                rows.put(JSONObject().put("id", entry.id).put("name", name)
                    .put("paired", bond == BluetoothDevice.BOND_BONDED).put("pairing", bond == BluetoothDevice.BOND_BONDING)
                    .put("connected", address in connected && bond != BluetoothDevice.BOND_BONDING).put("seenAt", entry.seenAt))
            }
        }
        val scanning = access && enabled && (ownsClassicScan || ownsLeScan) && SystemClock.elapsedRealtime() < scanUntil
        val effectiveStatus = if (!access) "permission" else status
        val effectiveResult = if (access) result else ""
        val effectiveResultDevice = if (access) resultDevice else ""
        val payload = JSONObject().put("schema", 1)
            .put("available", adapter != null).put("permitted", access).put("enabled", enabled)
            .put("scanning", scanning)
            .put("status", effectiveStatus).put("devices", rows)
            .put("result", effectiveResult).put("resultDevice", effectiveResultDevice)
            .put("resultAt", resultStamp)
        val semantic = payload.toString()
        val hasActiveLease = SystemClock.elapsedRealtime() < leaseUntil
        if (!hasActiveLease && !scanning && semantic == lastSemanticSnapshot) return
        lastSemanticSnapshot = semantic
        payload.put("timestamp", now)
        writeSnapshot(directory, "bluetooth.json", payload.toString())
    }
}
