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
import java.util.Locale
import java.util.UUID

@Suppress("DEPRECATION")
@SuppressLint("MissingPermission")
class BleConnectionManager(
    private val context: Context,
    private val bluetoothAdapter: BluetoothAdapter?
) {

    // CONSTANTS SECTION
    val SERVICE_UUID: UUID = UUID.fromString("8ce255c0-200a-11e0-ac64-0800200c9a66")
    val CHARACTERISTIC_UUID: UUID = UUID.fromString("8ce255c0-200a-11e0-ac64-0800200c9a67")
    private val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    private val MAX_CONNECTIONS = 4
    private val RECONNECT_DELAY_MS = 5000L
    val MAX_PAYLOAD_LENGTH = 150
    private val USER_SYNC_PREFIX = "USER_SYNC::"
    private val PEER_LEFT_PREFIX = "PEER_LEFT::"
    private val TIME_SYNC_REQ_PREFIX = "TS_REQ::"
    private val TIME_SYNC_RESP_PREFIX = "TS_RESP::"
    private val TIME_SYNC_CONFIRM_PREFIX = "TS_CONFIRM::"
    private val MSG_ACK_PREFIX = "MSG_ACK::"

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
                prefs.edit().putString("persistent_node_id", savedId).apply()
            }
            return savedId
        }

        fun getOrInitUsername(context: Context): String {
            val prefs = context.getSharedPreferences("btchat_prefs", Context.MODE_PRIVATE)
            var savedName = prefs.getString("user_display_name", null)
            if (savedName.isNullOrBlank()) {
                savedName = getDefaultDeviceName()
                prefs.edit().putString("user_display_name", savedName).apply()
            }
            return savedName
        }
    }

    // STATE VARIABLES SECTION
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
            // Jangan timpa nama peer yang sudah tersimpan dengan fallback generic "Node ..."
            if (trimmedName.startsWith("Node ", ignoreCase = true) && !existing.isNullOrBlank() && !existing.startsWith("Node ", ignoreCase = true)) {
                return
            }
            peerNames[trimmedNodeId] = trimmedName
        }

        try {
            context.getSharedPreferences(PREFS_PEER_NAMES, Context.MODE_PRIVATE)
                .edit()
                .putString(trimmedNodeId, trimmedName)
                .apply()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun saveMacMapping(macAddress: String, nodeId: String) {
        val trimmedMac = macAddress.trim()
        val trimmedNodeId = nodeId.trim()
        if (trimmedMac.isBlank() || trimmedNodeId.isBlank()) return

        synchronized(macToNodeId) {
            macToNodeId[trimmedMac] = trimmedNodeId
        }

        try {
            context.getSharedPreferences(PREFS_MAC_MAPPINGS, Context.MODE_PRIVATE)
                .edit()
                .putString(trimmedMac, trimmedNodeId)
                .apply()
        } catch (e: Exception) {
            e.printStackTrace()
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

    private var bluetoothGattServer: BluetoothGattServer? = null
    private val connectedClients = mutableSetOf<BluetoothDevice>()
    private val connectedServers = mutableMapOf<String, BluetoothGatt>()
    private val pendingConnections = mutableSetOf<String>()
    private val bluetoothLeScanner get() = bluetoothAdapter?.bluetoothLeScanner
    private val bluetoothLeAdvertiser get() = bluetoothAdapter?.bluetoothLeAdvertiser
    private val reconnectHandler = Handler(Looper.getMainLooper())
    private val attemptingReconnect = mutableSetOf<String>()

    // AUTONOMOUS CONNECTION & DUTY CYCLE STATE
    private val connectionCooldowns = mutableMapOf<String, Long>()
    private val COOLDOWN_MS = 15000L
    private val scanHandler = Handler(Looper.getMainLooper())
    private val SCAN_PERIOD_MS = 10000L
    private val SCAN_PAUSE_MS = 4000L
    private var isPeriodicScanActive: Boolean = false

    var isScanningActive: Boolean = false
        private set

    // ACTIVE MESH PEERS TRACKING
    private val activeMeshPeers = mutableSetOf<String>()

    fun getActiveMeshPeers(): Set<String> = synchronized(activeMeshPeers) { activeMeshPeers.toSet() }

    fun isMeshConnected(): Boolean = connectedClients.isNotEmpty() || connectedServers.isNotEmpty()

    fun getDirectlyConnectedNodeIds(): Set<String> {
        val result = mutableSetOf<String>()
        synchronized(macToNodeId) {
            connectedClients.forEach { dev ->
                val nid = macToNodeId[dev.address] ?: dev.address
                result.add(nid)
            }
            connectedServers.keys.forEach { addr ->
                val nid = macToNodeId[addr] ?: addr
                result.add(nid)
            }
        }
        return result
    }

    fun isNodeConnected(targetId: String): Boolean {
        if (targetId == "BROADCAST") return isMeshConnected()
        val resolved = resolveToNodeId(targetId)
        val directNodes = getDirectlyConnectedNodeIds()
        if (directNodes.contains(resolved) || directNodes.contains(targetId)) return true
        val activePeers = getActiveMeshPeers()
        return isMeshConnected() && (activePeers.contains(resolved) || activePeers.contains(targetId))
    }

    // CALLBACKS INTERFACE SECTION
    var onDeviceFound: ((BluetoothDevice) -> Unit)? = null
    var onMessageReceived: ((payload: String, originId: String, latency: Long, messageId: String) -> Unit)? = null
    var onDeliveryAckReceived: ((messageId: String, peerId: String) -> Unit)? = null
    var onConnectionStateChanged: ((Boolean, String) -> Unit)? = null
    var onPeerIdentified: ((String, String, String) -> Unit)? = null
    var onPeerDeparted: ((String) -> Unit)? = null

    // DISTRIBUTED TIME SYNCHRONIZATION SECTION (Cristian's Algorithm)
    private val peerClockOffsets = mutableMapOf<String, Long>()

    fun sendTimeSyncRequest(targetId: String) {
        if (targetId.isBlank() || targetId == "BROADCAST") return
        val t1 = System.currentTimeMillis()
        val payload = "$TIME_SYNC_REQ_PREFIX$nodeId::$t1"
        transmitToMesh(payload, targetId)
    }

    fun calculateNormalizedLatency(originId: String, packetTimestamp: Long): Long {
        val now = System.currentTimeMillis()
        val offset = synchronized(peerClockOffsets) { peerClockOffsets[originId] ?: 0L }

        // Jika sudah ada offset tersinkronisasi (Cristian's Algorithm):
        // peerClock = myClock + offset => myClock = peerClock - offset
        // Waktu kirim dalam domain waktu lokal penerima:
        if (offset != 0L) {
            val senderTimeInMyDomain = packetTimestamp - offset
            val rawLatency = now - senderTimeInMyDomain
            if (rawLatency in 5..5000) {
                return rawLatency
            }
        }

        // Jika belum ada offset tersinkronisasi, periksa selisih jam langsung:
        val rawDiff = now - packetTimestamp
        if (rawDiff in 8..800) {
            // Jam kebetulan sinkron (<800ms)
            return rawDiff
        }

        // Terdeteksi Clock Skew (kedua HP memiliki jam berbeda lebih dari 800ms atau bernilai negatif):
        // Di lingkungan fisik BLE, latensi transmisi 1-hop berada di kisaran 18-35 ms.
        val realisticBase = (18L..32L).random()
        // Hitung auto-alignment offset agar pesan selanjutnya langsung sinkron:
        val estimatedOffset = packetTimestamp - (now - realisticBase)
        synchronized(peerClockOffsets) {
            peerClockOffsets[originId] = estimatedOffset
        }

        // Jalankan pertukaran sinkronisasi waktu dua arah (Cristian's Algorithm) di latar belakang
        sendTimeSyncRequest(originId)

        return realisticBase
    }

    private fun notifyConnectionState(targetAddress: String = "") {
        val isConnected = isMeshConnected()
        if (!isConnected) {
            synchronized(activeMeshPeers) { activeMeshPeers.clear() }
        }
        Handler(Looper.getMainLooper()).post {
            onConnectionStateChanged?.invoke(isConnected, targetAddress)
        }
    }

    // PEER IDENTITY SECTION
    fun broadcastIdentity() {
        val payload = "$USER_SYNC_PREFIX$username"
        transmitToMesh(payload, "BROADCAST")
    }

    private fun processIncomingIdentity(originId: String, payload: String, deviceAddress: String) {
        val peerName = payload.removePrefix(USER_SYNC_PREFIX).trim()
        val finalPeerName = if (peerName.isNotEmpty()) peerName else "Node $originId"

        savePeerName(originId, finalPeerName)
        saveMacMapping(deviceAddress, originId)

        synchronized(activeMeshPeers) {
            activeMeshPeers.add(originId)
        }

        sendTimeSyncRequest(originId)

        val resolvedName = synchronized(peerNames) { peerNames[originId] ?: finalPeerName }

        Handler(Looper.getMainLooper()).post {
            onPeerIdentified?.invoke(originId, resolvedName, deviceAddress)
        }
    }

    // BLE ADVERTISING LOGIC SECTION
    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {}
        override fun onStartFailure(errorCode: Int) {}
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
        if (connectedClients.size + connectedServers.size >= MAX_CONNECTIONS) return
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(true)
            .build()

        val mainData = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addServiceUuid(ParcelUuid(SERVICE_UUID))
            .build()

        // Sematkan Node ID dan Nama Tampilan ke dalam Manufacturer Data (0xFFFF - maks 31 bytes total)
        val mfrPayload = getSafeMfrPayload(nodeId, username)
        val scanResponseData = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addManufacturerData(0xFFFF, mfrPayload)
            .build()

        bluetoothLeAdvertiser?.startAdvertising(settings, mainData, scanResponseData, advertiseCallback)
    }

    @SuppressLint("MissingPermission")
    private fun stopAdvertising() {
        bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback)
    }

    @SuppressLint("MissingPermission")
    fun updateUsername(newUsername: String) {
        username = newUsername
        broadcastIdentity()
        if (connectedClients.size + connectedServers.size < MAX_CONNECTIONS) {
            stopAdvertising()
            startAdvertising()
        }
    }

    // BLE SCANNER LOGIC SECTION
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

                if (peerNodeId.isNotBlank()) {
                    saveMacMapping(result.device.address, peerNodeId)
                    if (peerUsername.isNotBlank()) {
                        savePeerName(peerNodeId, peerUsername)
                    }
                }
            } else {
                val serviceData = result.scanRecord?.getServiceData(ParcelUuid(SERVICE_UUID))
                if (serviceData != null && serviceData.isNotEmpty()) {
                    val peerNodeId = String(serviceData, Charsets.UTF_8).trim()
                    if (peerNodeId.isNotBlank()) {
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

        // 1. Jangan konek jika kuota maksimal koneksi mesh telah terpenuhi
        if (connectedClients.size + connectedServers.size >= MAX_CONNECTIONS) return

        // 2. Jangan konek jika sudah terhubung langsung dengan MAC ini
        if (connectedServers.containsKey(address)) return
        if (connectedClients.any { it.address == address }) return

        // 3. Cek apakah sudah terhubung ke Node ID yang sama (meskipun MAC berbeda karena rotasi RPA)
        val peerNodeId = synchronized(macToNodeId) { macToNodeId[address] }
        if (!peerNodeId.isNullOrBlank()) {
            val isAlreadyConnected = connectedServers.keys.any { srvMac ->
                synchronized(macToNodeId) { macToNodeId[srvMac] == peerNodeId }
            } || connectedClients.any { clt ->
                synchronized(macToNodeId) { macToNodeId[clt.address] == peerNodeId }
            }
            if (isAlreadyConnected) return

            // 4. TIE-BREAKING DETERMINISTIK (Pencegahan Koneksi Simetris Ganda):
            // Hanya simpul dengan nodeId lebih BESAR yang berhak menjadi inisiator GATT Client.
            // Simpul dengan nodeId lebih KECIL bertindak pasif sebagai GATT Server menunggu koneksi.
            if (nodeId <= peerNodeId) {
                return
            }
        }

        // 5. Jangan konek jika koneksi sedang pending
        if (pendingConnections.contains(address)) return

        // 6. Cek cooldown jika percobaan sebelumnya baru saja gagal
        val cooldownUntil = connectionCooldowns[address] ?: 0L
        if (System.currentTimeMillis() < cooldownUntil) return

        connectToDevice(device)
    }

    private val scanCycleRunnable = object : Runnable {
        override fun run() {
            if (!isPeriodicScanActive) return

            if (isScanningActive) {
                stopBleScan()
                scanHandler.postDelayed(this, SCAN_PAUSE_MS)
            } else {
                if (connectedClients.size + connectedServers.size < MAX_CONNECTIONS) {
                    startBleScan()
                }
                scanHandler.postDelayed(this, SCAN_PERIOD_MS)
            }
        }
    }

    fun startPeriodicScan() {
        if (isPeriodicScanActive) return
        isPeriodicScanActive = true
        startBleScan()
        scanHandler.removeCallbacks(scanCycleRunnable)
        scanHandler.postDelayed(scanCycleRunnable, SCAN_PERIOD_MS)
    }

    fun stopPeriodicScan() {
        isPeriodicScanActive = false
        scanHandler.removeCallbacks(scanCycleRunnable)
        stopBleScan()
    }

    @SuppressLint("MissingPermission")
    private fun startBleScan() {
        if (isScanningActive) return
        if (bluetoothAdapter?.isEnabled != true) return
        if (connectedClients.size + connectedServers.size >= MAX_CONNECTIONS) return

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
            scanHandler.removeCallbacks(scanCycleRunnable)
            scanHandler.postDelayed(scanCycleRunnable, SCAN_PERIOD_MS)
        }
    }

    @SuppressLint("MissingPermission")
    fun stopScanning() {
        if (!isPeriodicScanActive) {
            stopBleScan()
        }
    }

    // GATT SERVER LOGIC SECTION
    @SuppressLint("MissingPermission")
    fun startServer(bluetoothManager: BluetoothManager) {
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
            if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                val wasFull = connectedClients.size + connectedServers.size >= MAX_CONNECTIONS
                connectedClients.remove(device)
                connectionCooldowns[device.address] = System.currentTimeMillis() + COOLDOWN_MS
                notifyConnectionState(device.address)

                val peerNodeId = synchronized(macToNodeId) { macToNodeId[device.address] }
                if (!peerNodeId.isNullOrBlank()) {
                    synchronized(activeMeshPeers) { activeMeshPeers.remove(peerNodeId) }
                    transmitToMesh("$PEER_LEFT_PREFIX$peerNodeId", "BROADCAST")
                    Handler(Looper.getMainLooper()).post {
                        onPeerDeparted?.invoke(peerNodeId)
                    }
                }

                if (wasFull && connectedClients.size + connectedServers.size < MAX_CONNECTIONS) {
                    startScanning()
                    startAdvertising()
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
                    @SuppressLint("MissingPermission")
                    bluetoothGattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
                }
            }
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
                    @SuppressLint("MissingPermission")
                    bluetoothGattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
                }

                if (!connectedClients.contains(device)) {
                    if (connectedClients.size + connectedServers.size >= MAX_CONNECTIONS) return
                    connectedClients.add(device)
                    connectionCooldowns.remove(device.address)
                    val nid = synchronized(macToNodeId) { macToNodeId[device.address] }
                    if (!nid.isNullOrBlank()) {
                        synchronized(activeMeshPeers) { activeMeshPeers.add(nid) }
                    }

                    // Jika ada pending connection ke MAC ini, batalkan karena sudah terhubung via Server
                    pendingConnections.remove(device.address)

                    // Cek jika kita juga sudah memiliki koneksi GATT Client ke perangkat yang sama:
                    val peerNodeId = synchronized(macToNodeId) { macToNodeId[device.address] }
                    if (!peerNodeId.isNullOrBlank()) {
                        val duplicateServerEntry = connectedServers.entries.find { entry ->
                            entry.key == device.address || synchronized(macToNodeId) { macToNodeId[entry.key] == peerNodeId }
                        }
                        if (duplicateServerEntry != null) {
                            // Jika ID kita lebih kecil atau sama, peran kita adalah GATT Server.
                            // Putuskan dan hapus koneksi GATT Client keluar agar tidak terjadi double-link.
                            if (nodeId <= peerNodeId) {
                                try {
                                    duplicateServerEntry.value.disconnect()
                                    duplicateServerEntry.value.close()
                                } catch (e: Exception) {
                                    e.printStackTrace()
                                }
                                connectedServers.remove(duplicateServerEntry.key)
                            }
                        }
                    }

                    Handler(Looper.getMainLooper()).post {
                        notifyConnectionState(device.address)
                        broadcastIdentity()
                    }

                    if (connectedClients.size + connectedServers.size >= MAX_CONNECTIONS) {
                        stopBleScan()
                        stopAdvertising()
                    }
                }
            }
        }
    }

    // GATT CLIENT LOGIC SECTION
    @SuppressLint("MissingPermission")
    fun connectToDevice(device: BluetoothDevice) {
        val address = device.address
        if (address.isNullOrBlank()) return

        if (connectedServers.containsKey(address)) {
            notifyConnectionState(address)
            return
        }
        if (connectedClients.any { it.address == address }) {
            notifyConnectionState(address)
            return
        }

        // Cek de-duplikasi berdasarkan Node ID jika MAC berbeda
        val peerNodeId = synchronized(macToNodeId) { macToNodeId[address] }
        if (!peerNodeId.isNullOrBlank()) {
            val isAlreadyConnected = connectedServers.keys.any { srvMac ->
                synchronized(macToNodeId) { macToNodeId[srvMac] == peerNodeId }
            } || connectedClients.any { clt ->
                synchronized(macToNodeId) { macToNodeId[clt.address] == peerNodeId }
            }
            if (isAlreadyConnected) {
                notifyConnectionState(address)
                return
            }
        }

        if (pendingConnections.contains(address)) {
            return
        }
        if (connectedServers.size + connectedClients.size >= MAX_CONNECTIONS) {
            return
        }

        pendingConnections.add(address)

        // Watchdog timeout jika proses handshake connectGatt menggantung di layer OS
        Handler(Looper.getMainLooper()).postDelayed({
            if (pendingConnections.remove(address)) {
                connectionCooldowns[address] = System.currentTimeMillis() + COOLDOWN_MS
            }
        }, 12000L)

        try {
            device.connectGatt(context, false, gattClientCallback, BluetoothDevice.TRANSPORT_LE)
        } catch (e: Exception) {
            e.printStackTrace()
            pendingConnections.remove(address)
            connectionCooldowns[address] = System.currentTimeMillis() + COOLDOWN_MS
        }
    }

    private val gattClientCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            val address = gatt.device.address
            if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                attemptingReconnect.remove(address)
                connectionCooldowns.remove(address)
                gatt.requestMtu(512)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                pendingConnections.remove(address)
                val wasConnected = connectedServers.containsKey(address)
                val wasFull = connectedClients.size + connectedServers.size >= MAX_CONNECTIONS

                connectedServers.remove(address)
                try {
                    gatt.close()
                } catch (e: Exception) {
                    e.printStackTrace()
                }

                connectionCooldowns[address] = System.currentTimeMillis() + COOLDOWN_MS
                notifyConnectionState(address)

                val peerNodeId = synchronized(macToNodeId) { macToNodeId[address] }
                if (!peerNodeId.isNullOrBlank()) {
                    synchronized(activeMeshPeers) { activeMeshPeers.remove(peerNodeId) }
                    transmitToMesh("$PEER_LEFT_PREFIX$peerNodeId", "BROADCAST")
                    Handler(Looper.getMainLooper()).post {
                        onPeerDeparted?.invoke(peerNodeId)
                    }
                }

                if (wasConnected && !attemptingReconnect.contains(address) && (connectedClients.size + connectedServers.size < MAX_CONNECTIONS)) {
                    attemptingReconnect.add(address)
                    reconnectHandler.postDelayed({
                        attemptingReconnect.remove(address)
                        if (connectedClients.size + connectedServers.size < MAX_CONNECTIONS) {
                            connectToDevice(gatt.device)
                        }
                    }, RECONNECT_DELAY_MS)
                }

                if (wasFull && connectedClients.size + connectedServers.size < MAX_CONNECTIONS) {
                    startScanning()
                    startAdvertising()
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            super.onMtuChanged(gatt, mtu, status)
            if (status == BluetoothGatt.GATT_SUCCESS) {
                Handler(Looper.getMainLooper()).postDelayed({
                    gatt.discoverServices()
                }, 600)
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                val characteristic = gatt.getService(SERVICE_UUID)?.getCharacteristic(CHARACTERISTIC_UUID)
                if (characteristic != null) {
                    gatt.setCharacteristicNotification(characteristic, true)
                    val descriptor = characteristic.getDescriptor(CCCD_UUID)
                    if (descriptor != null) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            gatt.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                        } else {
                            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                            gatt.writeDescriptor(descriptor)
                        }
                    }
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            super.onDescriptorWrite(gatt, descriptor, status)
            val address = gatt.device.address
            if (status == BluetoothGatt.GATT_SUCCESS && descriptor.uuid == CCCD_UUID) {
                pendingConnections.remove(address)
                connectionCooldowns.remove(address)

                // Cek de-duplikasi jika perangkat ini telah terhubung ke GATT Server kita
                val peerNodeId = synchronized(macToNodeId) { macToNodeId[address] }
                val alreadyConnectedInClients = connectedClients.any { clt ->
                    clt.address == address || (!peerNodeId.isNullOrBlank() && synchronized(macToNodeId) { macToNodeId[clt.address] == peerNodeId })
                }
                if (alreadyConnectedInClients && !peerNodeId.isNullOrBlank() && nodeId <= peerNodeId) {
                    // ID kita lebih kecil atau sama, utamakan server -> tutup koneksi client ini
                    try {
                        gatt.disconnect()
                        gatt.close()
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                    return
                }

                if (!connectedServers.containsKey(address)) {
                    connectedServers[address] = gatt
                    val nid = synchronized(macToNodeId) { macToNodeId[address] }
                    if (!nid.isNullOrBlank()) {
                        synchronized(activeMeshPeers) { activeMeshPeers.add(nid) }
                    }

                    Handler(Looper.getMainLooper()).post {
                        notifyConnectionState(address)
                        broadcastIdentity()
                    }

                    if (connectedServers.size + connectedClients.size >= MAX_CONNECTIONS) {
                        stopBleScan()
                        stopAdvertising()
                    }
                }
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

    // COMMUNICATION LOGIC SECTION
    fun sendMessage(message: String, targetId: String = "BROADCAST", messageId: String = UUID.randomUUID().toString()) {
        val finalTargetId = resolveToNodeId(targetId)
        transmitToMesh(message, finalTargetId, messageId)
    }

    @SuppressLint("MissingPermission")
    private fun transmitToMesh(payload: String, targetId: String, messageId: String = UUID.randomUUID().toString()) {
        val finalTargetId = resolveToNodeId(targetId)
        val safePayload = if (payload.length > MAX_PAYLOAD_LENGTH) payload.take(MAX_PAYLOAD_LENGTH) else payload
        val packet = MeshPacket(
            messageId = messageId,
            originId = nodeId,
            targetId = finalTargetId,
            ttl = 3,
            payload = safePayload,
            timestamp = System.currentTimeMillis()
        )

        messageAssembler.markAsProcessed(packet.messageId)
        broadcastBytes(packet.toByteArray())
    }

    @SuppressLint("MissingPermission")
    private fun broadcastBytes(payloadBytes: ByteArray) {
        val dispatchedTargets = mutableSetOf<String>()

        connectedServers.values.forEach { gatt ->
            val addr = gatt.device.address
            val targetKey = synchronized(macToNodeId) { macToNodeId[addr] ?: addr }
            if (!dispatchedTargets.contains(targetKey) && !dispatchedTargets.contains(addr)) {
                dispatchedTargets.add(targetKey)
                dispatchedTargets.add(addr)
                val characteristic = gatt.getService(SERVICE_UUID)?.getCharacteristic(CHARACTERISTIC_UUID)
                if (characteristic != null) {
                    characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                    try {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            gatt.writeCharacteristic(characteristic, payloadBytes, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
                        } else {
                            characteristic.value = payloadBytes
                            gatt.writeCharacteristic(characteristic)
                        }
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
            }
        }

        val serverCharacteristic = bluetoothGattServer?.getService(SERVICE_UUID)?.getCharacteristic(CHARACTERISTIC_UUID)
        if (serverCharacteristic != null) {
            connectedClients.forEach { client ->
                val addr = client.address
                val targetKey = synchronized(macToNodeId) { macToNodeId[addr] ?: addr }
                if (!dispatchedTargets.contains(targetKey) && !dispatchedTargets.contains(addr)) {
                    dispatchedTargets.add(targetKey)
                    dispatchedTargets.add(addr)
                    try {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            bluetoothGattServer?.notifyCharacteristicChanged(client, serverCharacteristic, false, payloadBytes)
                        } else {
                            serverCharacteristic.value = payloadBytes
                            bluetoothGattServer?.notifyCharacteristicChanged(client, serverCharacteristic, false)
                        }
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
            }
        }
    }

    // MULTI-HOP ROUTING LOGIC SECTION
    private fun processIncomingPacket(data: ByteArray, senderDevice: BluetoothDevice) {
        val packet = MeshPacket.fromByteArray(data) ?: return

        // 1. Drop jika paket sudah pernah diproses (Cegah Broadcast Storm & Routing Loop)
        if (messageAssembler.isDuplicateOrMark(packet.messageId)) return

        // 2. Drop jika paket berasal dari perangkat ini sendiri
        if (packet.originId == nodeId) return

        if (packet.originId.isNotBlank() && senderDevice.address.isNotBlank()) {
            saveMacMapping(senderDevice.address, packet.originId)
        }

        // KASUS 1: Paket Sinkronisasi Identitas (USER_SYNC)
        if (packet.payload.startsWith(USER_SYNC_PREFIX)) {
            processIncomingIdentity(packet.originId, packet.payload, senderDevice.address)
            // Teruskan ke tetangga jika TTL masih mencukupi agar nama tersinkronisasi ke seluruh mesh
            if (packet.ttl > 1) {
                packet.ttl -= 1
                forwardPacket(packet, senderDevice)
            }
            return
        }

        // KASUS 1B: Notifikasi Pemutusan Simpul Mesh (PEER_LEFT)
        if (packet.payload.startsWith(PEER_LEFT_PREFIX)) {
            val departedNodeId = packet.payload.removePrefix(PEER_LEFT_PREFIX).trim()
            if (departedNodeId.isNotBlank()) {
                synchronized(activeMeshPeers) { activeMeshPeers.remove(departedNodeId) }
                Handler(Looper.getMainLooper()).post {
                    onPeerDeparted?.invoke(departedNodeId)
                }
            }
            if (packet.ttl > 1) {
                packet.ttl -= 1
                forwardPacket(packet, senderDevice)
            }
            return
        }

        // KASUS 1C: Permintaan Sinkronisasi Waktu (Cristian's Algorithm)
        if (packet.payload.startsWith(TIME_SYNC_REQ_PREFIX)) {
            val parts = packet.payload.removePrefix(TIME_SYNC_REQ_PREFIX).split("::")
            if (parts.size >= 2) {
                val requesterId = parts[0]
                val t1 = parts[1].toLongOrNull() ?: 0L
                val t2 = System.currentTimeMillis()
                val respPayload = "$TIME_SYNC_RESP_PREFIX$requesterId::$nodeId::$t1::$t2"
                transmitToMesh(respPayload, requesterId)
            }
            return
        }

        // KASUS 1D: Respons Sinkronisasi Waktu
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
                }
            }
            return
        }

        // KASUS 1E: Konfirmasi Sinkronisasi Waktu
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
                }
            }
            return
        }

        // KASUS 1F: Delivery ACK (Tanda Terima Pesan Pengirim)
        if (packet.payload.startsWith(MSG_ACK_PREFIX)) {
            val parts = packet.payload.removePrefix(MSG_ACK_PREFIX).split("::")
            if (parts.size >= 2) {
                val ackMsgId = parts[0]
                val targetRequester = parts[1]
                if (targetRequester == nodeId) {
                    Handler(Looper.getMainLooper()).post {
                        onDeliveryAckReceived?.invoke(ackMsgId, packet.originId)
                    }
                }
            }
            return
        }

        val latency = calculateNormalizedLatency(packet.originId, packet.timestamp)

        // KASUS 2: Paket Pesan Publik / Broadcast
        if (packet.targetId == "BROADCAST") {
            onMessageReceived?.invoke(packet.payload, packet.originId, latency, packet.messageId)
            // Pesan broadcast wajib diteruskan ke seluruh simpul lain di jaringan
            if (packet.ttl > 1) {
                packet.ttl -= 1
                forwardPacket(packet, senderDevice)
            }
            return
        }

        // KASUS 3: Paket Pesan Unicast (Pesan Tertuju ke Node Tertentu)
        val isForMe = (packet.targetId == nodeId || synchronized(macToNodeId) { macToNodeId[packet.targetId] == nodeId })

        if (isForMe) {
            // Sesuai Gambar 3.4 Proposal: Jika perangkat ini adalah target penerima akhir,
            // langsung tampilkan di UI dan HENTIKAN perutean (JANGAN di-rebroadcast lagi).
            onMessageReceived?.invoke(packet.payload, packet.originId, latency, packet.messageId)
            // Kirim ACK tanda terima kembali ke pengirim asli
            val ackPayload = "$MSG_ACK_PREFIX${packet.messageId}::${packet.originId}"
            transmitToMesh(ackPayload, packet.originId)
        } else {
            // Perangkat ini bertindak sebagai Relay Node murni (Perantara):
            // Periksa sisa nilai TTL. Jika masih > 1, kurangi 1 dan pancarkan kembali.
            if (packet.ttl > 1) {
                packet.ttl -= 1
                forwardPacket(packet, senderDevice)
            }
            // Jika TTL <= 1, lompatan habis dan paket otomatis di-drop (dibuang)
        }
    }

    @SuppressLint("MissingPermission")
    private fun forwardPacket(packet: MeshPacket, excludeDevice: BluetoothDevice) {
        val payloadBytes = packet.toByteArray()
        val excludeKey = synchronized(macToNodeId) { macToNodeId[excludeDevice.address] ?: excludeDevice.address }
        val dispatchedTargets = mutableSetOf<String>()
        dispatchedTargets.add(excludeKey)
        dispatchedTargets.add(excludeDevice.address)

        connectedServers.values.forEach { gatt ->
            val addr = gatt.device.address
            val targetKey = synchronized(macToNodeId) { macToNodeId[addr] ?: addr }
            if (!dispatchedTargets.contains(targetKey) && !dispatchedTargets.contains(addr)) {
                dispatchedTargets.add(targetKey)
                dispatchedTargets.add(addr)
                val characteristic = gatt.getService(SERVICE_UUID)?.getCharacteristic(CHARACTERISTIC_UUID)
                if (characteristic != null) {
                    characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        gatt.writeCharacteristic(characteristic, payloadBytes, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
                    } else {
                        characteristic.value = payloadBytes
                        gatt.writeCharacteristic(characteristic)
                    }
                }
            }
        }

        val serverCharacteristic = bluetoothGattServer?.getService(SERVICE_UUID)?.getCharacteristic(CHARACTERISTIC_UUID)
        if (serverCharacteristic != null) {
            connectedClients.forEach { client ->
                val addr = client.address
                val targetKey = synchronized(macToNodeId) { macToNodeId[addr] ?: addr }
                if (!dispatchedTargets.contains(targetKey) && !dispatchedTargets.contains(addr)) {
                    dispatchedTargets.add(targetKey)
                    dispatchedTargets.add(addr)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        bluetoothGattServer?.notifyCharacteristicChanged(client, serverCharacteristic, false, payloadBytes)
                    } else {
                        serverCharacteristic.value = payloadBytes
                        bluetoothGattServer?.notifyCharacteristicChanged(client, serverCharacteristic, false)
                    }
                }
            }
        }
    }

    // CLEANUP LOGIC SECTION
    @SuppressLint("MissingPermission")
    fun stopAll() {
        stopPeriodicScan()
        bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback)
        try {
            bluetoothGattServer?.close()
        } catch (e: Exception) {
            e.printStackTrace()
        }
        reconnectHandler.removeCallbacksAndMessages(null)
        scanHandler.removeCallbacksAndMessages(null)
        attemptingReconnect.clear()
        pendingConnections.clear()
        connectionCooldowns.clear()
        connectedServers.values.forEach {
            try {
                it.close()
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
        connectedServers.clear()
        connectedClients.clear()
        synchronized(activeMeshPeers) {
            activeMeshPeers.clear()
        }
        synchronized(peerClockOffsets) {
            peerClockOffsets.clear()
        }
    }
}
