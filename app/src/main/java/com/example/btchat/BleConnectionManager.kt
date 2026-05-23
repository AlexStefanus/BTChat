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
import android.util.Base64
import java.util.UUID
import javax.crypto.SecretKey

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
    private val MAX_PAYLOAD_LENGTH = 150
    private val PK_SYNC_PREFIX = "PK_SYNC::"

    // STATE VARIABLES SECTION
    val nodeId: String = UUID.randomUUID().toString()
    var username: String = "User_${nodeId.take(4)}"
    private val messageAssembler = MessageAssembler()
    private val cryptoManager = CryptoManager()
    private val keyPair = cryptoManager.generateKeyPair()
    private val e2eSessionKeys = mutableMapOf<String, SecretKey>()
    private val peerNames = mutableMapOf<String, String>()
    private val macToNodeId = mutableMapOf<String, String>()

    private var bluetoothGattServer: BluetoothGattServer? = null
    private val connectedClients = mutableSetOf<BluetoothDevice>()
    private val connectedServers = mutableMapOf<String, BluetoothGatt>()
    private val pendingConnections = mutableSetOf<String>()
    private val bluetoothLeScanner get() = bluetoothAdapter?.bluetoothLeScanner
    private val bluetoothLeAdvertiser get() = bluetoothAdapter?.bluetoothLeAdvertiser
    private val reconnectHandler = Handler(Looper.getMainLooper())
    private val attemptingReconnect = mutableSetOf<String>()

    // CALLBACKS INTERFACE SECTION
    var onDeviceFound: ((BluetoothDevice) -> Unit)? = null
    var onMessageReceived: ((String, String) -> Unit)? = null
    var onConnectionStateChanged: ((Boolean, String) -> Unit)? = null
    var onPeerIdentified: ((String, String, String) -> Unit)? = null

    // CRYPTOGRAPHY & KEY EXCHANGE SECTION
    private fun broadcastMyPublicKey() {
        val publicKeyBytes = keyPair.public.encoded
        val publicKeyBase64 = Base64.encodeToString(publicKeyBytes, Base64.NO_WRAP)
        val payload = "$PK_SYNC_PREFIX$publicKeyBase64::$username"
        transmitToMesh(payload, "BROADCAST")
    }

    private fun processIncomingPublicKey(originId: String, payload: String, deviceAddress: String) {
        val data = payload.removePrefix(PK_SYNC_PREFIX).split("::")
        if (data.isNotEmpty()) {
            val base64Key = data[0]
            val peerName = if (data.size > 1) data[1] else "Unknown_${originId.take(4)}"

            try {
                val peerPublicKeyBytes = Base64.decode(base64Key, Base64.NO_WRAP)
                val sharedSecret = cryptoManager.generateSharedSecret(keyPair.private, peerPublicKeyBytes)
                e2eSessionKeys[originId] = sharedSecret
                peerNames[originId] = peerName
                macToNodeId[deviceAddress] = originId

                Handler(Looper.getMainLooper()).post {
                    onPeerIdentified?.invoke(originId, peerName, deviceAddress)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    // BLE ADVERTISING LOGIC SECTION
    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {}
        override fun onStartFailure(errorCode: Int) {}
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

        val scanResponseData = AdvertiseData.Builder()
            .setIncludeDeviceName(true)
            .build()

        bluetoothLeAdvertiser?.startAdvertising(settings, mainData, scanResponseData, advertiseCallback)
    }

    @SuppressLint("MissingPermission")
    private fun stopAdvertising() {
        bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback)
    }

    // BLE SCANNER LOGIC SECTION
    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            onDeviceFound?.invoke(result.device)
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

        bluetoothLeScanner?.startScan(listOf(filter), scanSettings, scanCallback)
    }

    @SuppressLint("MissingPermission")
    fun stopScanning() {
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
                        broadcastMyPublicKey()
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
                        broadcastMyPublicKey()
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
        var finalPayload = message

        if (finalTargetId != "BROADCAST") {
            val secretKey = e2eSessionKeys[finalTargetId]
            if (secretKey != null) {
                try {
                    val plaintextBytes = message.toByteArray(Charsets.UTF_8)
                    val encryptedBytes = cryptoManager.encrypt(plaintextBytes, secretKey)
                    finalPayload = Base64.encodeToString(encryptedBytes, Base64.NO_WRAP)
                } catch (e: Exception) {
                    e.printStackTrace()
                    return
                }
            } else {
                return
            }
        }

        transmitToMesh(finalPayload, finalTargetId)
    }

    @SuppressLint("MissingPermission")
    private fun transmitToMesh(payload: String, targetId: String) {
        val chunks = payload.chunked(MAX_PAYLOAD_LENGTH)
        val messageId = UUID.randomUUID().toString()
        val totalChunks = chunks.size

        chunks.forEachIndexed { index, chunkPayload ->
            val packet = MeshPacket(
                messageId = messageId,
                originId = nodeId,
                targetId = targetId,
                ttl = 3,
                chunkIndex = index,
                totalChunks = totalChunks,
                payload = chunkPayload
            )

            messageAssembler.processIncomingChunk(packet)

            Handler(Looper.getMainLooper()).postDelayed({
                broadcastBytes(packet.toByteArray())
            }, (index * 60).toLong())
        }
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

        if (messageAssembler.isAlreadyProcessed(packet.messageId)) return

        val fullPayload = messageAssembler.processIncomingChunk(packet)

        if (fullPayload != null) {
            if (fullPayload.startsWith(PK_SYNC_PREFIX)) {
                if (packet.originId != nodeId) {
                    processIncomingPublicKey(packet.originId, fullPayload, senderDevice.address)
                }
            } else if (packet.targetId == "BROADCAST") {
                if (packet.originId != nodeId) {
                    onMessageReceived?.invoke(fullPayload, packet.originId)
                }
            } else if (packet.targetId == nodeId) {
                val secretKey = e2eSessionKeys[packet.originId]
                if (secretKey != null) {
                    try {
                        val encryptedBytes = Base64.decode(fullPayload, Base64.NO_WRAP)
                        val decryptedBytes = cryptoManager.decrypt(encryptedBytes, secretKey)
                        val decryptedMessage = String(decryptedBytes, Charsets.UTF_8)
                        onMessageReceived?.invoke(decryptedMessage, packet.originId)
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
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