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

    var isScanningActive: Boolean = false
        private set

    // CALLBACKS INTERFACE SECTION
    var onDeviceFound: ((BluetoothDevice) -> Unit)? = null
    var onMessageReceived: ((String, String) -> Unit)? = null
    var onConnectionStateChanged: ((Boolean, String) -> Unit)? = null
    var onPeerIdentified: ((String, String, String) -> Unit)? = null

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
        }

        @SuppressLint("MissingPermission")
        override fun onBatchScanResults(results: MutableList<ScanResult>?) {
            results?.forEach { result ->
                parseScanResult(result)
                onDeviceFound?.invoke(result.device)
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
    fun startScanning() {
        if (connectedClients.size + connectedServers.size >= MAX_CONNECTIONS) return
        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(SERVICE_UUID))
            .build()

        val scanSettings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        isScanningActive = true
        bluetoothLeScanner?.startScan(listOf(filter), scanSettings, scanCallback)
    }

    @SuppressLint("MissingPermission")
    fun stopScanning() {
        isScanningActive = false
        bluetoothLeScanner?.stopScan(scanCallback)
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
            }
        }

        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                val wasFull = connectedClients.size + connectedServers.size >= MAX_CONNECTIONS
                connectedClients.remove(device)
                onConnectionStateChanged?.invoke(false, device.address)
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

                    Handler(Looper.getMainLooper()).post {
                        onConnectionStateChanged?.invoke(true, device.address)
                        broadcastIdentity()
                    }

                    if (connectedClients.size + connectedServers.size >= MAX_CONNECTIONS) {
                        stopScanning()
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
        if (connectedServers.containsKey(address) || pendingConnections.contains(address)) {
            if (connectedServers.containsKey(address)) {
                onConnectionStateChanged?.invoke(true, address)
            }
            return
        }
        if (connectedServers.size + connectedClients.size >= MAX_CONNECTIONS) {
            return
        }
        pendingConnections.add(address)
        device.connectGatt(context, false, gattClientCallback)
    }

    private val gattClientCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            val address = gatt.device.address
            if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                attemptingReconnect.remove(address)
                gatt.requestMtu(512)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                pendingConnections.remove(address)
                val wasConnected = connectedServers.containsKey(address)
                val wasFull = connectedClients.size + connectedServers.size >= MAX_CONNECTIONS

                onConnectionStateChanged?.invoke(false, address)
                connectedServers.remove(address)
                gatt.close()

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

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            super.onDescriptorWrite(gatt, descriptor, status)
            val address = gatt.device.address
            if (status == BluetoothGatt.GATT_SUCCESS && descriptor.uuid == CCCD_UUID) {
                pendingConnections.remove(address)
                if (!connectedServers.containsKey(address)) {
                    connectedServers[address] = gatt

                    Handler(Looper.getMainLooper()).post {
                        onConnectionStateChanged?.invoke(true, address)
                        broadcastIdentity()
                    }

                    if (connectedServers.size + connectedClients.size >= MAX_CONNECTIONS) {
                        stopScanning()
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
    fun sendMessage(message: String, targetId: String = "BROADCAST") {
        val finalTargetId = macToNodeId[targetId] ?: targetId
        transmitToMesh(message, finalTargetId)
    }

    @SuppressLint("MissingPermission")
    private fun transmitToMesh(payload: String, targetId: String) {
        val safePayload = if (payload.length > MAX_PAYLOAD_LENGTH) payload.take(MAX_PAYLOAD_LENGTH) else payload
        val packet = MeshPacket(
            originId = nodeId,
            targetId = targetId,
            ttl = 3,
            payload = safePayload
        )

        messageAssembler.markAsProcessed(packet.messageId)
        broadcastBytes(packet.toByteArray())
    }

    @SuppressLint("MissingPermission")
    private fun broadcastBytes(payloadBytes: ByteArray) {
        connectedServers.values.forEach { gatt ->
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

        val serverCharacteristic = bluetoothGattServer?.getService(SERVICE_UUID)?.getCharacteristic(CHARACTERISTIC_UUID)
        if (serverCharacteristic != null) {
            connectedClients.forEach { client ->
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

    // MULTI-HOP ROUTING LOGIC SECTION
    private fun processIncomingPacket(data: ByteArray, senderDevice: BluetoothDevice) {
        val packet = MeshPacket.fromByteArray(data) ?: return

        if (messageAssembler.isDuplicateOrMark(packet.messageId)) return

        if (packet.originId.isNotBlank() && senderDevice.address.isNotBlank()) {
            saveMacMapping(senderDevice.address, packet.originId)
        }

        if (packet.payload.startsWith(USER_SYNC_PREFIX)) {
            if (packet.originId != nodeId) {
                processIncomingIdentity(packet.originId, packet.payload, senderDevice.address)
            }
        } else if (packet.targetId == "BROADCAST") {
            if (packet.originId != nodeId) {
                onMessageReceived?.invoke(packet.payload, packet.originId)
            }
        } else if (packet.targetId == nodeId || synchronized(macToNodeId) { macToNodeId[packet.targetId] == nodeId }) {
            if (packet.originId != nodeId) {
                onMessageReceived?.invoke(packet.payload, packet.originId)
            }
        }

        if (packet.ttl > 1) {
            packet.ttl -= 1
            forwardPacket(packet, senderDevice)
        }
    }

    @SuppressLint("MissingPermission")
    private fun forwardPacket(packet: MeshPacket, excludeDevice: BluetoothDevice) {
        val payloadBytes = packet.toByteArray()

        connectedServers.values.forEach { gatt ->
            if (gatt.device.address != excludeDevice.address) {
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
                if (client.address != excludeDevice.address) {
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
        stopScanning()
        bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback)
        bluetoothGattServer?.close()
        reconnectHandler.removeCallbacksAndMessages(null)
        attemptingReconnect.clear()
        pendingConnections.clear()
        connectedServers.values.forEach { it.close() }
        connectedServers.clear()
        connectedClients.clear()
    }
}
