package com.example.btchat

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import androidx.core.content.edit
import java.util.Locale
import java.util.UUID

@Suppress("DEPRECATION")
@SuppressLint("MissingPermission")
class BleConnectionManager(
    private val context: Context,
    private val bluetoothAdapter: BluetoothAdapter?
) {

    // CONSTANTS AND PROTOCOL PREFIXES SECTION
    val SERVICE_UUID: UUID = UUID.fromString("8ce255c0-200a-11e0-ac64-0800200c9a66")
    val CHARACTERISTIC_UUID: UUID = UUID.fromString("8ce255c0-200a-11e0-ac64-0800200c9a67")
    private val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    private val MAX_CONNECTIONS = 5
    private val RECONNECT_DELAY_MS = 4000L
    val MAX_PAYLOAD_LENGTH = 150
    val DEFAULT_TTL = 3
    private val USER_SYNC_PREFIX = "USER_SYNC::"
    private val PEER_LEFT_PREFIX = "PEER_LEFT::"
    private val MESH_PROBE_PREFIX = "MESH_PROBE::"
    private val TIME_SYNC_REQ_PREFIX = "TS_REQ::"
    private val TIME_SYNC_RESP_PREFIX = "TS_RESP::"
    private val TIME_SYNC_CONFIRM_PREFIX = "TS_CONFIRM::"

    companion object {
        const val PREFS_PEER_NAMES = "btchat_peer_names"
        const val PREFS_MAC_MAPPINGS = "btchat_mac_mappings"

        fun getDefaultDeviceName(): String {
            val manufacturer = Build.MANUFACTURER.replaceFirstChar {
                if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString()
            }
            val model = Build.MODEL
            val fullName = if (model.startsWith(manufacturer, ignoreCase = true)) {
                model
            } else {
                "$manufacturer $model"
            }.trim()

            return if (fullName.isNotBlank()) fullName.take(25) else "Android Device"
        }

        fun getOrGenerateNodeId(context: Context): String {
            val prefs = context.getSharedPreferences("btchat_prefs", Context.MODE_PRIVATE)
            var savedId = prefs.getString("persistent_node_id", null)
            if (savedId.isNullOrBlank()) {
                savedId = UUID.randomUUID().toString().replace("-", "").take(8).uppercase()
                prefs.edit { putString("persistent_node_id", savedId) }
            }
            return savedId
        }

        fun getOrInitUsername(context: Context): String {
            val prefs = context.getSharedPreferences("btchat_prefs", Context.MODE_PRIVATE)
            var savedName = prefs.getString("user_display_name", null)
            if (savedName.isNullOrBlank()) {
                savedName = getDefaultDeviceName()
                prefs.edit { putString("user_display_name", savedName) }
            }
            return savedName
        }
    }

    // NODE IDENTITY AND PERSISTENCE SECTION
    val nodeId: String = getOrGenerateNodeId(context)
    var username: String = getOrInitUsername(context)
    private val messageAssembler = MessageAssembler()
    private val peerNames = mutableMapOf<String, String>()
    private val macToNodeId = mutableMapOf<String, String>()

    init {
        loadPersistedPeerData()
    }

    private fun loadPersistedPeerData() {
        try {
            val peerPrefs = context.getSharedPreferences(PREFS_PEER_NAMES, Context.MODE_PRIVATE)
            peerPrefs.all.forEach { (key, value) ->
                if (value is String && key.isNotBlank() && value.isNotBlank()) {
                    synchronized(peerNames) {
                        peerNames[key] = value
                    }
                }
            }

            val macPrefs = context.getSharedPreferences(PREFS_MAC_MAPPINGS, Context.MODE_PRIVATE)
            macPrefs.all.forEach { (key, value) ->
                if (value is String && key.isNotBlank() && value.isNotBlank()) {
                    synchronized(macToNodeId) {
                        macToNodeId[key] = value
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun savePeerName(nodeId: String, name: String) {
        val trimmedNodeId = nodeId.trim()
        val trimmedName = name.trim()
        if (trimmedNodeId.isBlank() || trimmedName.isBlank()) return

        synchronized(peerNames) {
            val existing = peerNames[trimmedNodeId]
            if (trimmedName.startsWith("Node ", ignoreCase = true) && !existing.isNullOrBlank() && !existing.startsWith("Node ", ignoreCase = true)) {
                return
            }
            peerNames[trimmedNodeId] = trimmedName
        }

        try {
            context.getSharedPreferences(PREFS_PEER_NAMES, Context.MODE_PRIVATE)
                .edit {
                    putString(trimmedNodeId, trimmedName)
                }
        } catch (_: Exception) {
        }
    }

    fun saveMacMapping(macAddress: String, nodeId: String) {
        val trimmedMac = macAddress.trim()
        val trimmedNodeId = nodeId.trim()
        if (trimmedMac.isBlank() || trimmedNodeId.isBlank() || trimmedNodeId == this.nodeId) return

        synchronized(macToNodeId) {
            macToNodeId[trimmedMac] = trimmedNodeId
        }

        try {
            context.getSharedPreferences(PREFS_MAC_MAPPINGS, Context.MODE_PRIVATE)
                .edit {
                    putString(trimmedMac, trimmedNodeId)
                }
        } catch (_: Exception) {
        }
    }

    fun resolveToNodeId(rawId: String): String {
        if (rawId == "BROADCAST") return "BROADCAST"
        val trimmed = rawId.trim()
        if (trimmed.contains(":")) {
            synchronized(macToNodeId) {
                return macToNodeId[trimmed] ?: trimmed
            }
        }
        return trimmed
    }

    fun getMacToNodeIdMap(): Map<String, String> = synchronized(macToNodeId) { macToNodeId.toMap() }
    fun getPeerNamesMap(): Map<String, String> = synchronized(peerNames) { peerNames.toMap() }

    // CONNECTION STATE AND CALLBACKS SECTION
    private val connectionLock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var bluetoothGattServer: BluetoothGattServer? = null
    private val connectedClients = mutableMapOf<String, BluetoothDevice>()
    private val connectedServers = mutableMapOf<String, BluetoothGatt>()
    private val pendingConnections = mutableSetOf<String>()
    private val pendingGattMap = mutableMapOf<String, BluetoothGatt>()
    private val mtuPendingAddresses = mutableSetOf<String>()
    private val attemptingReconnect = mutableSetOf<String>()
    private val firstSeenPeers = mutableMapOf<String, Long>()
    private val bluetoothLeScanner get() = bluetoothAdapter?.bluetoothLeScanner
    private val bluetoothLeAdvertiser get() = bluetoothAdapter?.bluetoothLeAdvertiser

    private val connectionCooldowns = mutableMapOf<String, Long>()
    private val COOLDOWN_MS = 3000L
    private val TIE_BREAKER_FALLBACK_MS = 5000L
    private val SCAN_PERIOD_MS = 10000L
    private val SCAN_PAUSE_MS = 2000L
    private var isPeriodicScanActive: Boolean = false
    private var isAdvertisingActive: Boolean = false
    private var isServiceActive: Boolean = false

    @Volatile
    var isScanningActive: Boolean = false
        private set

    // Reachable mesh peers: nodeId -> last seen timestamp (ms)
    private val activeMeshPeers = mutableMapOf<String, Long>()
    private val HEARTBEAT_INTERVAL_MS = 5000L
    private val PEER_REACHABLE_TIMEOUT_MS = 12000L
    private val DIRECT_DROP_GRACE_MS = 3000L
    private var lastIdentityBroadcastAt = 0L
    private var lastProbeBroadcastAt = 0L

    // Per-link BLE write/notify queues so burst packets don't drop with ERROR_BUSY
    private val clientWriteQueues = mutableMapOf<String, ArrayDeque<ByteArray>>()
    private val clientWriteInFlight = mutableSetOf<String>()
    private val serverNotifyQueues = mutableMapOf<String, ArrayDeque<ByteArray>>()
    private val serverNotifyInFlight = mutableSetOf<String>()
    private val MAX_QUEUE_SIZE = 20
    private val WRITE_INFLIGHT_TIMEOUT_MS = 250L

    private fun totalConnectionCount(): Int = synchronized(connectionLock) {
        connectedClients.size + connectedServers.size
    }

    fun getActiveMeshPeers(): Set<String> {
        val now = System.currentTimeMillis()
        val result = getDirectlyConnectedNodeIds().toMutableSet()
        if (isMeshConnected()) {
            synchronized(activeMeshPeers) {
                val iterator = activeMeshPeers.entries.iterator()
                while (iterator.hasNext()) {
                    val entry = iterator.next()
                    if (now - entry.value <= PEER_REACHABLE_TIMEOUT_MS) {
                        result.add(entry.key)
                    } else if (!result.contains(entry.key)) {
                        iterator.remove()
                    }
                }
            }
        }
        result.remove(nodeId)
        return result
    }

    fun isMeshConnected(): Boolean = synchronized(connectionLock) {
        connectedClients.isNotEmpty() || connectedServers.isNotEmpty()
    }

    fun getDirectlyConnectedNodeIds(): Set<String> {
        val clientAddrs: List<String>
        val serverAddrs: List<String>
        synchronized(connectionLock) {
            clientAddrs = connectedClients.keys.toList()
            serverAddrs = connectedServers.keys.toList()
        }
        val result = mutableSetOf<String>()
        synchronized(macToNodeId) {
            clientAddrs.forEach { addr ->
                result.add(macToNodeId[addr] ?: addr)
            }
            serverAddrs.forEach { addr ->
                result.add(macToNodeId[addr] ?: addr)
            }
        }
        return result
    }

    private fun isPeerDirectlyConnected(peerNodeId: String): Boolean {
        return getDirectlyConnectedNodeIds().contains(peerNodeId)
    }

    fun isNodeConnected(targetId: String): Boolean {
        if (targetId == "BROADCAST") return isMeshConnected()
        val resolved = resolveToNodeId(targetId)
        val reachable = getActiveMeshPeers()
        return isMeshConnected() && (reachable.contains(resolved) || reachable.contains(targetId))
    }

    var onDeviceFound: ((BluetoothDevice) -> Unit)? = null
    var onMessageReceived: ((payload: String, originId: String, latency: Long, messageId: String, sentTimestamp: Long, receivedTimestamp: Long, initialTtl: Int, finalTtl: Int) -> Unit)? = null
    var onConnectionStateChanged: ((Boolean, String) -> Unit)? = null
    var onPeerIdentified: ((String, String, String) -> Unit)? = null
    var onPeerDeparted: ((String) -> Unit)? = null
    var onReachablePeersChanged: ((Set<String>) -> Unit)? = null

    private fun markPeerReachable(peerId: String) {
        if (peerId.isBlank() || peerId == nodeId) return
        val changed: Boolean
        synchronized(activeMeshPeers) {
            val prev = activeMeshPeers.put(peerId, System.currentTimeMillis())
            changed = (prev == null)
        }
        if (changed) {
            notifyReachablePeers()
        }
    }

    private fun notifyReachablePeers() {
        val snapshot = getActiveMeshPeers()
        mainHandler.post {
            onReachablePeersChanged?.invoke(snapshot)
        }
    }

    // TIME SYNCHRONIZATION AND LATENCY SECTION
    private val peerClockOffsets = mutableMapOf<String, Long>()

    fun sendTimeSyncRequest(targetId: String) {
        if (targetId.isBlank() || targetId == "BROADCAST") return
        val resolvedTarget = resolveToNodeId(targetId)
        val t1 = System.currentTimeMillis()
        val payload = "$TIME_SYNC_REQ_PREFIX$nodeId::$t1"
        transmitToMesh(payload, resolvedTarget)
    }

    fun calculateNormalizedLatency(
        originId: String,
        packetTimestamp: Long,
        receivedTimestamp: Long = System.currentTimeMillis()
    ): Long {
        val calibratedOffset = synchronized(peerClockOffsets) { peerClockOffsets[originId] }

        if (calibratedOffset != null) {
            val senderTimeInMyDomain = packetTimestamp - calibratedOffset
            val rawLatency = receivedTimestamp - senderTimeInMyDomain
            return rawLatency.coerceAtLeast(1L)
        }

        sendTimeSyncRequest(originId)

        val rawDiff = receivedTimestamp - packetTimestamp
        return if (rawDiff > 0L) rawDiff else 1L
    }

    private fun notifyConnectionState(targetAddress: String = "") {
        val isConnected = isMeshConnected()
        if (!isConnected) {
            synchronized(activeMeshPeers) { activeMeshPeers.clear() }
        }
        val reachableSnapshot = getActiveMeshPeers()
        mainHandler.post {
            onConnectionStateChanged?.invoke(isConnected, targetAddress)
            onReachablePeersChanged?.invoke(reachableSnapshot)
        }
    }

    fun broadcastIdentity(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastIdentityBroadcastAt < 1200L) return
        if (!isMeshConnected()) return
        lastIdentityBroadcastAt = now
        val payload = "$USER_SYNC_PREFIX$username"
        transmitToMesh(payload, "BROADCAST")
    }

    private fun sendMeshProbe(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastProbeBroadcastAt < 1200L) return
        if (!isMeshConnected()) return
        lastProbeBroadcastAt = now
        transmitToMesh("$MESH_PROBE_PREFIX$nodeId", "BROADCAST")
    }

    private fun processIncomingIdentity(originId: String, payload: String, directDeviceAddress: String) {
        val peerName = payload.removePrefix(USER_SYNC_PREFIX).trim()
        val finalPeerName = if (peerName.isNotEmpty()) peerName else "Node $originId"

        savePeerName(originId, finalPeerName)
        if (directDeviceAddress.isNotBlank()) {
            saveMacMapping(directDeviceAddress, originId)
        }

        markPeerReachable(originId)

        val hasOffset = synchronized(peerClockOffsets) { peerClockOffsets.containsKey(originId) }
        if (!hasOffset) {
            sendTimeSyncRequest(originId)
        }

        val resolvedName = synchronized(peerNames) { peerNames[originId] ?: finalPeerName }

        mainHandler.post {
            onPeerIdentified?.invoke(originId, resolvedName, directDeviceAddress)
        }
    }

    // BLE ADVERTISING, SCANNING, AND HEARTBEAT SECTION
    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            isAdvertisingActive = true
        }

        override fun onStartFailure(errorCode: Int) {
            isAdvertisingActive = false
        }
    }

    private fun getSafeMfrPayload(nodeId: String, username: String): ByteArray {
        val prefix = "$nodeId:"
        val prefixBytes = prefix.toByteArray(Charsets.UTF_8)
        val maxUserBytes = 27 - prefixBytes.size
        var trimmedName = username
        while (trimmedName.isNotEmpty() && trimmedName.toByteArray(Charsets.UTF_8).size > maxUserBytes) {
            trimmedName = trimmedName.dropLast(1)
        }
        return prefixBytes + trimmedName.toByteArray(Charsets.UTF_8)
    }

    @SuppressLint("MissingPermission")
    private fun startAdvertising() {
        if (bluetoothAdapter?.isEnabled != true) return
        if (totalConnectionCount() >= MAX_CONNECTIONS) return
        if (isAdvertisingActive) return

        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(true)
            .build()

        val mainData = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addServiceUuid(ParcelUuid(SERVICE_UUID))
            .build()

        val mfrPayload = getSafeMfrPayload(nodeId, username)
        val scanResponseData = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addManufacturerData(0xFFFF, mfrPayload)
            .build()

        try {
            bluetoothLeAdvertiser?.startAdvertising(settings, mainData, scanResponseData, advertiseCallback)
        } catch (e: Exception) {
            isAdvertisingActive = false
            e.printStackTrace()
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopAdvertising() {
        isAdvertisingActive = false
        try {
            bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    @SuppressLint("MissingPermission")
    fun updateUsername(newUsername: String) {
        username = newUsername
        broadcastIdentity(force = true)
        if (totalConnectionCount() < MAX_CONNECTIONS) {
            stopAdvertising()
            startAdvertising()
        }
    }

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            parseScanResult(result)
            onDeviceFound?.invoke(result.device)
            autoConnectIfEligible(result.device)
        }

        @SuppressLint("MissingPermission")
        override fun onBatchScanResults(results: MutableList<ScanResult>?) {
            results?.forEach { result ->
                parseScanResult(result)
                onDeviceFound?.invoke(result.device)
                autoConnectIfEligible(result.device)
            }
        }

        private fun parseScanResult(result: ScanResult) {
            val mfrData = result.scanRecord?.getManufacturerSpecificData(0xFFFF)
            if (mfrData != null && mfrData.isNotEmpty()) {
                val combined = String(mfrData, Charsets.UTF_8)
                val parts = combined.split(":", limit = 2)
                val peerNodeId = parts[0].trim()
                val peerUsername = if (parts.size > 1) parts[1].trim() else ""

                if (peerNodeId.isNotBlank() && peerNodeId != nodeId) {
                    saveMacMapping(result.device.address, peerNodeId)
                    if (peerUsername.isNotBlank()) {
                        savePeerName(peerNodeId, peerUsername)
                    }
                }
            } else {
                val serviceData = result.scanRecord?.getServiceData(ParcelUuid(SERVICE_UUID))
                if (serviceData != null && serviceData.isNotEmpty()) {
                    val peerNodeId = String(serviceData, Charsets.UTF_8).trim()
                    if (peerNodeId.isNotBlank() && peerNodeId != nodeId) {
                        saveMacMapping(result.device.address, peerNodeId)
                    }
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun autoConnectIfEligible(device: BluetoothDevice) {
        val address = device.address
        if (address.isNullOrBlank()) return

        val peerNodeId = synchronized(macToNodeId) { macToNodeId[address] }
        if (peerNodeId == nodeId) return

        val now = System.currentTimeMillis()
        synchronized(connectionLock) {
            if (connectedClients.size + connectedServers.size >= MAX_CONNECTIONS) return
            if (connectedServers.containsKey(address)) return
            if (connectedClients.containsKey(address)) return
            if (pendingConnections.contains(address)) return
            val cooldownUntil = connectionCooldowns[address] ?: 0L
            if (now < cooldownUntil) return
        }

        if (!peerNodeId.isNullOrBlank()) {
            if (isPeerDirectlyConnected(peerNodeId)) return

            if (nodeId <= peerNodeId) {
                val firstSeen = synchronized(connectionLock) {
                    firstSeenPeers.getOrPut(peerNodeId) { now }
                }
                if (now - firstSeen < TIE_BREAKER_FALLBACK_MS) {
                    return
                }
            }
        }

        connectToDevice(device)
    }

    private val scanCycleRunnable = object : Runnable {
        override fun run() {
            if (!isPeriodicScanActive) return

            if (isScanningActive) {
                stopBleScan()
                mainHandler.postDelayed(this, SCAN_PAUSE_MS)
            } else {
                if (totalConnectionCount() < MAX_CONNECTIONS) {
                    startBleScan()
                }
                mainHandler.postDelayed(this, SCAN_PERIOD_MS)
            }
        }
    }

    private val heartbeatRunnable = object : Runnable {
        override fun run() {
            if (!isServiceActive) return

            val now = System.currentTimeMillis()
            if (isMeshConnected()) {
                broadcastIdentity(force = true)

                val directNodes = getDirectlyConnectedNodeIds()
                val departedPeers = mutableListOf<String>()
                synchronized(activeMeshPeers) {
                    val iterator = activeMeshPeers.entries.iterator()
                    while (iterator.hasNext()) {
                        val entry = iterator.next()
                        if (!directNodes.contains(entry.key) && (now - entry.value > PEER_REACHABLE_TIMEOUT_MS)) {
                            departedPeers.add(entry.key)
                            iterator.remove()
                        }
                    }
                }
                if (departedPeers.isNotEmpty()) {
                    notifyReachablePeers()
                    departedPeers.forEach { departedId ->
                        onPeerDeparted?.invoke(departedId)
                    }
                }
            }

            if (totalConnectionCount() < MAX_CONNECTIONS && bluetoothAdapter?.isEnabled == true) {
                startAdvertising()
                if (!isPeriodicScanActive) {
                    startPeriodicScan()
                }
            }

            mainHandler.postDelayed(this, HEARTBEAT_INTERVAL_MS)
        }
    }

    fun startPeriodicScan() {
        if (isPeriodicScanActive) return
        isPeriodicScanActive = true
        startBleScan()
        mainHandler.removeCallbacks(scanCycleRunnable)
        mainHandler.postDelayed(scanCycleRunnable, SCAN_PERIOD_MS)
    }

    fun stopPeriodicScan() {
        isPeriodicScanActive = false
        mainHandler.removeCallbacks(scanCycleRunnable)
        stopBleScan()
    }

    @SuppressLint("MissingPermission")
    private fun startBleScan() {
        if (isScanningActive) return
        if (bluetoothAdapter?.isEnabled != true) return
        if (totalConnectionCount() >= MAX_CONNECTIONS) return

        try {
            val filter = ScanFilter.Builder()
                .setServiceUuid(ParcelUuid(SERVICE_UUID))
                .build()

            val scanSettings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build()

            isScanningActive = true
            bluetoothLeScanner?.startScan(listOf(filter), scanSettings, scanCallback)
        } catch (e: Exception) {
            e.printStackTrace()
            isScanningActive = false
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopBleScan() {
        if (!isScanningActive) return
        isScanningActive = false
        try {
            bluetoothLeScanner?.stopScan(scanCallback)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    @SuppressLint("MissingPermission")
    fun startScanning() {
        startBleScan()
        if (isPeriodicScanActive) {
            mainHandler.removeCallbacks(scanCycleRunnable)
            mainHandler.postDelayed(scanCycleRunnable, SCAN_PERIOD_MS)
        }
    }

    @SuppressLint("MissingPermission")
    fun stopScanning() {
        if (!isPeriodicScanActive) {
            stopBleScan()
        }
    }

    // GATT SERVER SECTION
    @SuppressLint("MissingPermission")
    fun startServer(bluetoothManager: BluetoothManager) {
        if (bluetoothAdapter?.isEnabled != true) return
        isServiceActive = true

        try {
            bluetoothGattServer?.close()
        } catch (_: Exception) {
        }

        bluetoothGattServer = bluetoothManager.openGattServer(context, gattServerCallback)

        val service = BluetoothGattService(SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val characteristic = BluetoothGattCharacteristic(
            CHARACTERISTIC_UUID,
            BluetoothGattCharacteristic.PROPERTY_READ or
                BluetoothGattCharacteristic.PROPERTY_WRITE or
                BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE or
                BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ or
                BluetoothGattCharacteristic.PERMISSION_WRITE
        )

        val cccdDescriptor = BluetoothGattDescriptor(
            CCCD_UUID,
            BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE
        )
        characteristic.addDescriptor(cccdDescriptor)

        service.addCharacteristic(characteristic)
        bluetoothGattServer?.addService(service)

        mainHandler.removeCallbacks(heartbeatRunnable)
        mainHandler.postDelayed(heartbeatRunnable, HEARTBEAT_INTERVAL_MS)
    }

    private fun handleDirectLinkDisconnected(address: String, deviceForReconnect: BluetoothDevice?, wasConnected: Boolean) {
        val now = System.currentTimeMillis()
        synchronized(connectionLock) {
            connectionCooldowns[address] = now + COOLDOWN_MS
            serverNotifyQueues.remove(address)
            serverNotifyInFlight.remove(address)
            clientWriteQueues.remove(address)
            clientWriteInFlight.remove(address)
        }

        val peerNodeId = synchronized(macToNodeId) { macToNodeId[address] }
        val stillDirectlyConnected = !peerNodeId.isNullOrBlank() && isPeerDirectlyConnected(peerNodeId)

        if (!peerNodeId.isNullOrBlank() && !stillDirectlyConnected) {
            synchronized(connectionLock) {
                firstSeenPeers.remove(peerNodeId)
            }
            if (!isMeshConnected()) {
                synchronized(activeMeshPeers) { activeMeshPeers.clear() }
                notifyConnectionState(address)
                mainHandler.post {
                    onPeerDeparted?.invoke(peerNodeId)
                }
            } else {
                // Keep peer reachable for a short grace window while probing alternative multi-hop routes
                synchronized(activeMeshPeers) {
                    val existing = activeMeshPeers[peerNodeId]
                    val graceBase = now - (PEER_REACHABLE_TIMEOUT_MS - DIRECT_DROP_GRACE_MS)
                    activeMeshPeers[peerNodeId] = if (existing != null) minOf(existing, graceBase) else graceBase
                }
                notifyConnectionState(address)
                sendMeshProbe(force = true)
                mainHandler.postDelayed({
                    if (!isServiceActive) return@postDelayed
                    val checkNow = System.currentTimeMillis()
                    val expired = synchronized(activeMeshPeers) {
                        val lastSeen = activeMeshPeers[peerNodeId]
                        if (lastSeen != null && !isPeerDirectlyConnected(peerNodeId) && (checkNow - lastSeen >= PEER_REACHABLE_TIMEOUT_MS)) {
                            activeMeshPeers.remove(peerNodeId)
                            true
                        } else {
                            false
                        }
                    }
                    if (expired) {
                        notifyReachablePeers()
                        onPeerDeparted?.invoke(peerNodeId)
                    }
                }, DIRECT_DROP_GRACE_MS + 250L)
            }
        } else {
            notifyConnectionState(address)
        }

        if (wasConnected && deviceForReconnect != null && totalConnectionCount() < MAX_CONNECTIONS) {
            val shouldSchedule = synchronized(connectionLock) {
                attemptingReconnect.add(address)
            }
            if (shouldSchedule) {
                mainHandler.postDelayed({
                    val stillNeedsReconnect = synchronized(connectionLock) {
                        attemptingReconnect.remove(address) &&
                            (connectedClients.size + connectedServers.size < MAX_CONNECTIONS) &&
                            !connectedServers.containsKey(address) &&
                            !connectedClients.containsKey(address)
                    }
                    if (stillNeedsReconnect && isServiceActive) {
                        connectToDevice(deviceForReconnect)
                    }
                }, RECONNECT_DELAY_MS)
            }
        }

        if (totalConnectionCount() < MAX_CONNECTIONS) {
            startScanning()
            startAdvertising()
        }
    }

    private val gattServerCallback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService?) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                startAdvertising()
                startPeriodicScan()
            }
        }

        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            val address = device.address ?: return
            if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                val removed = synchronized(connectionLock) {
                    connectedClients.remove(address) != null
                }
                if (removed) {
                    handleDirectLinkDisconnected(address, null, wasConnected = true)
                } else {
                    synchronized(connectionLock) {
                        serverNotifyQueues.remove(address)
                        serverNotifyInFlight.remove(address)
                    }
                }
            }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray
        ) {
            if (characteristic.uuid == CHARACTERISTIC_UUID) {
                processIncomingPacket(value, device)

                if (responseNeeded) {
                    try {
                        @SuppressLint("MissingPermission")
                        bluetoothGattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
            }
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            val address = device.address ?: return
            drainNextServerNotify(address, device)
        }

        @SuppressLint("MissingPermission")
        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray
        ) {
            if (descriptor.uuid == CCCD_UUID) {
                if (responseNeeded) {
                    try {
                        bluetoothGattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }

                val address = device.address ?: return
                var added = false
                var duplicateGattToClose: BluetoothGatt? = null
                val peerNodeId = synchronized(macToNodeId) { macToNodeId[address] }

                synchronized(connectionLock) {
                    if (!connectedClients.containsKey(address)) {
                        if (connectedClients.size + connectedServers.size >= MAX_CONNECTIONS) return
                        connectedClients[address] = device
                        connectionCooldowns.remove(address)
                        pendingConnections.remove(address)
                        added = true

                        if (!peerNodeId.isNullOrBlank()) {
                            firstSeenPeers.remove(peerNodeId)
                            val duplicateEntry = connectedServers.entries.find { entry ->
                                entry.key == address || synchronized(macToNodeId) { macToNodeId[entry.key] == peerNodeId }
                            }
                            if (duplicateEntry != null && nodeId <= peerNodeId) {
                                duplicateGattToClose = connectedServers.remove(duplicateEntry.key)
                                clientWriteQueues.remove(duplicateEntry.key)
                                clientWriteInFlight.remove(duplicateEntry.key)
                            }
                        }
                    }
                }

                if (duplicateGattToClose != null) {
                    try {
                        duplicateGattToClose?.disconnect()
                        duplicateGattToClose?.close()
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }

                if (added) {
                    if (!peerNodeId.isNullOrBlank()) {
                        markPeerReachable(peerNodeId)
                    }

                    mainHandler.post {
                        notifyConnectionState(address)
                        broadcastIdentity(force = true)
                        sendMeshProbe()
                    }

                    if (totalConnectionCount() >= MAX_CONNECTIONS) {
                        stopBleScan()
                        stopAdvertising()
                    }
                }
            }
        }
    }

    // GATT CLIENT SECTION
    @SuppressLint("MissingPermission")
    fun connectToDevice(device: BluetoothDevice) {
        if (bluetoothAdapter?.isEnabled != true) return
        val address = device.address
        if (address.isNullOrBlank()) return

        val peerNodeId = synchronized(macToNodeId) { macToNodeId[address] }
        if (peerNodeId == nodeId) return

        synchronized(connectionLock) {
            if (connectedServers.containsKey(address) || connectedClients.containsKey(address)) {
                notifyConnectionState(address)
                return
            }

            if (!peerNodeId.isNullOrBlank() && isPeerDirectlyConnected(peerNodeId)) {
                notifyConnectionState(address)
                return
            }

            if (pendingConnections.contains(address)) return
            if (connectedServers.size + connectedClients.size >= MAX_CONNECTIONS) return

            pendingConnections.add(address)
        }

        mainHandler.postDelayed({
            var staleGatt: BluetoothGatt? = null
            val timedOut = synchronized(connectionLock) {
                if (pendingConnections.remove(address)) {
                    mtuPendingAddresses.remove(address)
                    staleGatt = pendingGattMap.remove(address)
                    connectionCooldowns[address] = System.currentTimeMillis() + COOLDOWN_MS
                    true
                } else {
                    false
                }
            }
            if (timedOut && staleGatt != null) {
                try {
                    staleGatt?.disconnect()
                    staleGatt?.close()
                } catch (_: Exception) {
                }
            }
        }, 12000L)

        try {
            val gatt = device.connectGatt(context, false, gattClientCallback, BluetoothDevice.TRANSPORT_LE)
            if (gatt != null) {
                synchronized(connectionLock) {
                    pendingGattMap[address] = gatt
                }
            } else {
                synchronized(connectionLock) {
                    pendingConnections.remove(address)
                    connectionCooldowns[address] = System.currentTimeMillis() + COOLDOWN_MS
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
            synchronized(connectionLock) {
                pendingConnections.remove(address)
                pendingGattMap.remove(address)
                connectionCooldowns[address] = System.currentTimeMillis() + COOLDOWN_MS
            }
        }
    }

    private fun closePendingClientGatt(gatt: BluetoothGatt, address: String) {
        synchronized(connectionLock) {
            pendingConnections.remove(address)
            pendingGattMap.remove(address)
            mtuPendingAddresses.remove(address)
            connectionCooldowns[address] = System.currentTimeMillis() + COOLDOWN_MS
        }
        try {
            gatt.disconnect()
            gatt.close()
        } catch (_: Exception) {
        }
    }

    private val gattClientCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            val address = gatt.device.address ?: return
            if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                synchronized(connectionLock) {
                    attemptingReconnect.remove(address)
                    connectionCooldowns.remove(address)
                    mtuPendingAddresses.add(address)
                }
                mainHandler.postDelayed({
                    val stillPending = synchronized(connectionLock) {
                        pendingConnections.contains(address) && mtuPendingAddresses.contains(address)
                    }
                    if (!stillPending) return@postDelayed

                    val mtuRequested = try {
                        gatt.requestMtu(512)
                    } catch (_: Exception) {
                        false
                    }
                    if (!mtuRequested) {
                        synchronized(connectionLock) { mtuPendingAddresses.remove(address) }
                        try {
                            gatt.discoverServices()
                        } catch (_: Exception) {
                            closePendingClientGatt(gatt, address)
                        }
                    } else {
                        mainHandler.postDelayed({
                            val mtuHung = synchronized(connectionLock) {
                                mtuPendingAddresses.remove(address) && pendingConnections.contains(address)
                            }
                            if (mtuHung) {
                                try {
                                    gatt.discoverServices()
                                } catch (_: Exception) {
                                    closePendingClientGatt(gatt, address)
                                }
                            }
                        }, 2500L)
                    }
                }, 250L)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                val wasConnected: Boolean
                synchronized(connectionLock) {
                    pendingConnections.remove(address)
                    pendingGattMap.remove(address)
                    mtuPendingAddresses.remove(address)
                    wasConnected = connectedServers.remove(address) != null
                }
                try {
                    gatt.close()
                } catch (e: Exception) {
                    e.printStackTrace()
                }
                handleDirectLinkDisconnected(address, gatt.device, wasConnected)
            }
        }

        @SuppressLint("MissingPermission")
        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            super.onMtuChanged(gatt, mtu, status)
            val address = gatt.device.address ?: return
            val shouldDiscover = synchronized(connectionLock) {
                mtuPendingAddresses.remove(address)
            }
            if (shouldDiscover) {
                mainHandler.postDelayed({
                    try {
                        gatt.discoverServices()
                    } catch (_: Exception) {
                        closePendingClientGatt(gatt, address)
                    }
                }, 200L)
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            val address = gatt.device.address ?: return
            if (status == BluetoothGatt.GATT_SUCCESS) {
                val characteristic = gatt.getService(SERVICE_UUID)?.getCharacteristic(CHARACTERISTIC_UUID)
                val descriptor = characteristic?.getDescriptor(CCCD_UUID)
                if (characteristic != null && descriptor != null) {
                    gatt.setCharacteristicNotification(characteristic, true)
                    val writeStarted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        gatt.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
                    } else {
                        descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        gatt.writeDescriptor(descriptor)
                    }
                    if (!writeStarted) {
                        closePendingClientGatt(gatt, address)
                    }
                    return
                }
            }
            closePendingClientGatt(gatt, address)
        }

        @SuppressLint("MissingPermission")
        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            super.onDescriptorWrite(gatt, descriptor, status)
            val address = gatt.device.address ?: return
            if (descriptor.uuid != CCCD_UUID) return

            if (status != BluetoothGatt.GATT_SUCCESS) {
                closePendingClientGatt(gatt, address)
                return
            }

            val peerNodeId = synchronized(macToNodeId) { macToNodeId[address] }
            var closeAsDuplicate = false
            var added = false

            synchronized(connectionLock) {
                pendingConnections.remove(address)
                pendingGattMap.remove(address)
                mtuPendingAddresses.remove(address)
                connectionCooldowns.remove(address)

                val alreadyConnectedInClients = connectedClients.entries.any { (cltAddr, _) ->
                    cltAddr == address || (!peerNodeId.isNullOrBlank() && synchronized(macToNodeId) { macToNodeId[cltAddr] == peerNodeId })
                }
                if (alreadyConnectedInClients && !peerNodeId.isNullOrBlank() && nodeId <= peerNodeId) {
                    closeAsDuplicate = true
                } else if (!connectedServers.containsKey(address)) {
                    connectedServers[address] = gatt
                    added = true
                    if (!peerNodeId.isNullOrBlank()) {
                        firstSeenPeers.remove(peerNodeId)
                    }
                }
            }

            if (closeAsDuplicate) {
                try {
                    gatt.disconnect()
                    gatt.close()
                } catch (e: Exception) {
                    e.printStackTrace()
                }
                return
            }

            if (added) {
                if (!peerNodeId.isNullOrBlank()) {
                    markPeerReachable(peerNodeId)
                }

                mainHandler.post {
                    notifyConnectionState(address)
                    broadcastIdentity(force = true)
                    sendMeshProbe()
                }

                if (totalConnectionCount() >= MAX_CONNECTIONS) {
                    stopBleScan()
                    stopAdvertising()
                }
            }
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            val address = gatt.device.address ?: return
            if (characteristic.uuid == CHARACTERISTIC_UUID) {
                drainNextClientWrite(address, gatt)
            }
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            if (characteristic.uuid == CHARACTERISTIC_UUID) {
                processIncomingPacket(value, gatt.device)
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                if (characteristic.uuid == CHARACTERISTIC_UUID) {
                    val valueBytes = characteristic.value
                    if (valueBytes != null) {
                        processIncomingPacket(valueBytes, gatt.device)
                    }
                }
            }
        }
    }

    // MULTI-HOP ROUTING AND CONTROLLED FLOODING SECTION
    fun sendMessage(
        message: String,
        targetId: String = "BROADCAST",
        messageId: String = UUID.randomUUID().toString(),
        timestamp: Long = System.currentTimeMillis()
    ) {
        val finalTargetId = resolveToNodeId(targetId)
        transmitToMesh(message, finalTargetId, messageId, timestamp)
    }

    @SuppressLint("MissingPermission")
    private fun transmitToMesh(
        payload: String,
        targetId: String,
        messageId: String = UUID.randomUUID().toString(),
        timestamp: Long = System.currentTimeMillis()
    ) {
        val finalTargetId = resolveToNodeId(targetId)
        val safePayload = if (payload.length > MAX_PAYLOAD_LENGTH) payload.take(MAX_PAYLOAD_LENGTH) else payload
        val packet = MeshPacket(
            messageId = messageId,
            originId = nodeId,
            targetId = finalTargetId,
            ttl = DEFAULT_TTL,
            payload = safePayload,
            timestamp = timestamp
        )

        messageAssembler.markAsProcessed(packet.messageId)
        broadcastBytes(packet.toByteArray())
    }

    private fun enqueueClientWrite(address: String, gatt: BluetoothGatt, payloadBytes: ByteArray) {
        var shouldStartNow = false
        synchronized(connectionLock) {
            if (!connectedServers.containsKey(address)) return
            val queue = clientWriteQueues.getOrPut(address) { ArrayDeque() }
            if (queue.size >= MAX_QUEUE_SIZE) {
                queue.removeFirst()
            }
            queue.addLast(payloadBytes)
            if (!clientWriteInFlight.contains(address)) {
                clientWriteInFlight.add(address)
                shouldStartNow = true
            }
        }
        if (shouldStartNow) {
            drainNextClientWrite(address, gatt, initialDispatch = true)
        }
    }

    @SuppressLint("MissingPermission")
    private fun drainNextClientWrite(address: String, gatt: BluetoothGatt, initialDispatch: Boolean = false) {
        val nextPayload: ByteArray? = synchronized(connectionLock) {
            if (!connectedServers.containsKey(address)) {
                clientWriteQueues.remove(address)
                clientWriteInFlight.remove(address)
                return
            }
            val queue = clientWriteQueues[address]
            if (queue == null || queue.isEmpty()) {
                clientWriteInFlight.remove(address)
                null
            } else {
                queue.removeFirst()
            }
        }

        if (nextPayload == null) return

        val characteristic = gatt.getService(SERVICE_UUID)?.getCharacteristic(CHARACTERISTIC_UUID)
        if (characteristic == null) {
            synchronized(connectionLock) { clientWriteInFlight.remove(address) }
            return
        }

        characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        val dispatched = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeCharacteristic(characteristic, nextPayload, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) == BluetoothStatusCodes.SUCCESS
            } else {
                characteristic.value = nextPayload
                gatt.writeCharacteristic(characteristic)
            }
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }

        if (dispatched) {
            // Fallback guard in case onCharacteristicWrite does not fire
            mainHandler.postDelayed({
                val stillWaiting = synchronized(connectionLock) {
                    clientWriteInFlight.contains(address) && connectedServers.containsKey(address)
                }
                if (stillWaiting) {
                    drainNextClientWrite(address, gatt)
                }
            }, WRITE_INFLIGHT_TIMEOUT_MS)
        } else {
            if (initialDispatch) {
                mainHandler.postDelayed({
                    drainNextClientWrite(address, gatt)
                }, 40L)
            } else {
                drainNextClientWrite(address, gatt)
            }
        }
    }

    private fun enqueueServerNotify(address: String, device: BluetoothDevice, payloadBytes: ByteArray) {
        var shouldStartNow = false
        synchronized(connectionLock) {
            if (!connectedClients.containsKey(address)) return
            val queue = serverNotifyQueues.getOrPut(address) { ArrayDeque() }
            if (queue.size >= MAX_QUEUE_SIZE) {
                queue.removeFirst()
            }
            queue.addLast(payloadBytes)
            if (!serverNotifyInFlight.contains(address)) {
                serverNotifyInFlight.add(address)
                shouldStartNow = true
            }
        }
        if (shouldStartNow) {
            drainNextServerNotify(address, device, initialDispatch = true)
        }
    }

    @SuppressLint("MissingPermission")
    private fun drainNextServerNotify(address: String, device: BluetoothDevice, initialDispatch: Boolean = false) {
        val nextPayload: ByteArray? = synchronized(connectionLock) {
            if (!connectedClients.containsKey(address)) {
                serverNotifyQueues.remove(address)
                serverNotifyInFlight.remove(address)
                return
            }
            val queue = serverNotifyQueues[address]
            if (queue == null || queue.isEmpty()) {
                serverNotifyInFlight.remove(address)
                null
            } else {
                queue.removeFirst()
            }
        }

        if (nextPayload == null) return

        val serverCharacteristic = bluetoothGattServer?.getService(SERVICE_UUID)?.getCharacteristic(CHARACTERISTIC_UUID)
        if (serverCharacteristic == null) {
            synchronized(connectionLock) { serverNotifyInFlight.remove(address) }
            return
        }

        val dispatched = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                bluetoothGattServer?.notifyCharacteristicChanged(device, serverCharacteristic, false, nextPayload) == BluetoothStatusCodes.SUCCESS
            } else {
                serverCharacteristic.value = nextPayload
                bluetoothGattServer?.notifyCharacteristicChanged(device, serverCharacteristic, false) == true
            }
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }

        if (dispatched) {
            mainHandler.postDelayed({
                val stillWaiting = synchronized(connectionLock) {
                    serverNotifyInFlight.contains(address) && connectedClients.containsKey(address)
                }
                if (stillWaiting) {
                    drainNextServerNotify(address, device)
                }
            }, WRITE_INFLIGHT_TIMEOUT_MS)
        } else {
            if (initialDispatch) {
                mainHandler.postDelayed({
                    drainNextServerNotify(address, device)
                }, 40L)
            } else {
                drainNextServerNotify(address, device)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun broadcastBytes(payloadBytes: ByteArray, excludeDevice: BluetoothDevice? = null) {
        val dispatchedTargets = mutableSetOf<String>()
        if (excludeDevice != null) {
            val excludeAddr = excludeDevice.address
            val excludeKey = synchronized(macToNodeId) { macToNodeId[excludeAddr] ?: excludeAddr }
            dispatchedTargets.add(excludeKey)
            dispatchedTargets.add(excludeAddr)
        }

        val serverEntries: List<Pair<String, BluetoothGatt>>
        val clientEntries: List<Pair<String, BluetoothDevice>>
        synchronized(connectionLock) {
            serverEntries = connectedServers.entries.map { it.key to it.value }
            clientEntries = connectedClients.entries.map { it.key to it.value }
        }

        serverEntries.forEach { (addr, gatt) ->
            val targetKey = synchronized(macToNodeId) { macToNodeId[addr] ?: addr }
            if (!dispatchedTargets.contains(targetKey) && !dispatchedTargets.contains(addr)) {
                dispatchedTargets.add(targetKey)
                dispatchedTargets.add(addr)
                enqueueClientWrite(addr, gatt, payloadBytes)
            }
        }

        clientEntries.forEach { (addr, client) ->
            val targetKey = synchronized(macToNodeId) { macToNodeId[addr] ?: addr }
            if (!dispatchedTargets.contains(targetKey) && !dispatchedTargets.contains(addr)) {
                dispatchedTargets.add(targetKey)
                dispatchedTargets.add(addr)
                enqueueServerNotify(addr, client, payloadBytes)
            }
        }
    }

    private fun decrementAndForwardIfAlive(packet: MeshPacket, senderDevice: BluetoothDevice) {
        if (packet.ttl > 0) {
            packet.ttl -= 1
            broadcastBytes(packet.toByteArray(), senderDevice)
        }
    }

    private fun processIncomingPacket(data: ByteArray, senderDevice: BluetoothDevice) {
        val packet = MeshPacket.fromByteArray(data) ?: return

        if (messageAssembler.isDuplicateOrMark(packet.messageId)) return

        if (packet.originId == nodeId) return

        val isDirectHop = (packet.ttl == packet.initialTtl)
        val senderAddress = senderDevice.address ?: ""
        if (isDirectHop && packet.originId.isNotBlank() && senderAddress.isNotBlank()) {
            saveMacMapping(senderAddress, packet.originId)
        }

        // Refresh reachability of both the packet originator and the immediate neighbor that sent it
        if (packet.originId.isNotBlank()) {
            markPeerReachable(packet.originId)
        }
        val directNeighborId = synchronized(macToNodeId) { macToNodeId[senderAddress] }
        if (!directNeighborId.isNullOrBlank()) {
            markPeerReachable(directNeighborId)
        }

        if (packet.payload.startsWith(USER_SYNC_PREFIX)) {
            processIncomingIdentity(packet.originId, packet.payload, if (isDirectHop) senderAddress else "")
            decrementAndForwardIfAlive(packet, senderDevice)
            return
        }

        if (packet.payload.startsWith(MESH_PROBE_PREFIX)) {
            decrementAndForwardIfAlive(packet, senderDevice)
            broadcastIdentity()
            return
        }

        if (packet.payload.startsWith(PEER_LEFT_PREFIX)) {
            val departedNodeId = packet.payload.removePrefix(PEER_LEFT_PREFIX).trim()
            if (departedNodeId.isNotBlank() && !isPeerDirectlyConnected(departedNodeId)) {
                synchronized(activeMeshPeers) { activeMeshPeers.remove(departedNodeId) }
                notifyReachablePeers()
                mainHandler.post {
                    onPeerDeparted?.invoke(departedNodeId)
                }
            }
            decrementAndForwardIfAlive(packet, senderDevice)
            return
        }

        val isForMe = (packet.targetId == nodeId || synchronized(macToNodeId) { macToNodeId[packet.targetId] == nodeId })

        if (packet.payload.startsWith(TIME_SYNC_REQ_PREFIX)) {
            if (isForMe) {
                val parts = packet.payload.removePrefix(TIME_SYNC_REQ_PREFIX).split("::")
                if (parts.size >= 2) {
                    val requesterId = parts[0]
                    val t1 = parts[1].toLongOrNull() ?: 0L
                    val t2 = System.currentTimeMillis()
                    val respPayload = "$TIME_SYNC_RESP_PREFIX$requesterId::$nodeId::$t1::$t2"
                    transmitToMesh(respPayload, requesterId)
                }
            } else {
                decrementAndForwardIfAlive(packet, senderDevice)
            }
            return
        }

        if (packet.payload.startsWith(TIME_SYNC_RESP_PREFIX)) {
            val parts = packet.payload.removePrefix(TIME_SYNC_RESP_PREFIX).split("::")
            if (parts.size >= 4) {
                val forMe = parts[0]
                val responderId = parts[1]
                val t1 = parts[2].toLongOrNull() ?: 0L
                val t2 = parts[3].toLongOrNull() ?: 0L
                if (forMe == nodeId && t1 > 0L) {
                    val t3 = System.currentTimeMillis()
                    val rtt = (t3 - t1).coerceAtLeast(1L)
                    val offset = t2 - (t1 + rtt / 2)
                    synchronized(peerClockOffsets) {
                        peerClockOffsets[responderId] = offset
                    }
                    val confirmPayload = "$TIME_SYNC_CONFIRM_PREFIX$responderId::$nodeId::$offset"
                    transmitToMesh(confirmPayload, responderId)
                } else if (forMe != nodeId) {
                    decrementAndForwardIfAlive(packet, senderDevice)
                }
            }
            return
        }

        if (packet.payload.startsWith(TIME_SYNC_CONFIRM_PREFIX)) {
            val parts = packet.payload.removePrefix(TIME_SYNC_CONFIRM_PREFIX).split("::")
            if (parts.size >= 3) {
                val forMe = parts[0]
                val responderId = parts[1]
                val offset = parts[2].toLongOrNull() ?: 0L
                if (forMe == nodeId) {
                    synchronized(peerClockOffsets) {
                        peerClockOffsets[responderId] = -offset
                    }
                } else {
                    decrementAndForwardIfAlive(packet, senderDevice)
                }
            }
            return
        }

        val receivedAt = System.currentTimeMillis()
        val latency = calculateNormalizedLatency(packet.originId, packet.timestamp, receivedAt)
        val normalizedSentAt = (receivedAt - latency).coerceAtLeast(0L)

        if (packet.targetId == "BROADCAST") {
            onMessageReceived?.invoke(packet.payload, packet.originId, latency, packet.messageId, normalizedSentAt, receivedAt, packet.initialTtl, packet.ttl)
            decrementAndForwardIfAlive(packet, senderDevice)
            return
        }

        if (isForMe) {
            onMessageReceived?.invoke(packet.payload, packet.originId, latency, packet.messageId, normalizedSentAt, receivedAt, packet.initialTtl, packet.ttl)
        } else {
            decrementAndForwardIfAlive(packet, senderDevice)
        }
    }

    // CLEANUP AND SHUTDOWN SECTION
    @SuppressLint("MissingPermission")
    fun stopAll() {
        isServiceActive = false
        stopPeriodicScan()
        stopAdvertising()
        try {
            bluetoothGattServer?.close()
        } catch (e: Exception) {
            e.printStackTrace()
        }
        bluetoothGattServer = null
        mainHandler.removeCallbacksAndMessages(null)

        val serversToClose: List<BluetoothGatt>
        val pendingGattsToClose: List<BluetoothGatt>
        synchronized(connectionLock) {
            attemptingReconnect.clear()
            pendingConnections.clear()
            connectionCooldowns.clear()
            firstSeenPeers.clear()
            mtuPendingAddresses.clear()
            clientWriteQueues.clear()
            clientWriteInFlight.clear()
            serverNotifyQueues.clear()
            serverNotifyInFlight.clear()
            serversToClose = connectedServers.values.toList()
            pendingGattsToClose = pendingGattMap.values.toList()
            connectedServers.clear()
            connectedClients.clear()
            pendingGattMap.clear()
        }

        serversToClose.forEach {
            try {
                it.close()
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
        pendingGattsToClose.forEach {
            try {
                it.close()
            } catch (_: Exception) {
            }
        }

        synchronized(activeMeshPeers) {
            activeMeshPeers.clear()
        }
        synchronized(peerClockOffsets) {
            peerClockOffsets.clear()
        }
        notifyConnectionState()
    }
}
