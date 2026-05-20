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
import java.util.UUID

class BleConnectionManager(
    private val context: Context,
    private val bluetoothAdapter: BluetoothAdapter?
) {

    // CONSTANTS
    val SERVICE_UUID: UUID = UUID.fromString("8ce255c0-200a-11e0-ac64-0800200c9a66")
    val CHARACTERISTIC_UUID: UUID = UUID.fromString("8ce255c0-200a-11e0-ac64-0800200c9a67")
    private val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    private val MAX_CONNECTIONS = 4

    // STATE VARIABLES
    val nodeId: String = UUID.randomUUID().toString()
    private val processedMessageIds = object : LinkedHashMap<String, Boolean>(100, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean {
            return size > 100
        }
    }

    private var bluetoothGattServer: BluetoothGattServer? = null
    private val connectedClients = mutableSetOf<BluetoothDevice>()
    private val connectedServers = mutableMapOf<String, BluetoothGatt>()
    private val bluetoothLeScanner = bluetoothAdapter?.bluetoothLeScanner
    private val bluetoothLeAdvertiser = bluetoothAdapter?.bluetoothLeAdvertiser

    // CALLBACKS INTERFACE
    var onDeviceFound: ((BluetoothDevice) -> Unit)? = null
    var onMessageReceived: ((String) -> Unit)? = null
    var onConnectionStateChanged: ((Boolean, String) -> Unit)? = null

    // BLE ADVERTISING LOGIC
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

        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addServiceUuid(ParcelUuid(SERVICE_UUID))
            .build()

        bluetoothLeAdvertiser?.startAdvertising(settings, data, advertiseCallback)
    }

    @SuppressLint("MissingPermission")
    private fun stopAdvertising() {
        bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback)
    }

    // BLE SCANNER LOGIC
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

    // GATT SERVER LOGIC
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
            if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                if (connectedClients.size + connectedServers.size >= MAX_CONNECTIONS) {
                    return
                }
                connectedClients.add(device)
                onConnectionStateChanged?.invoke(true, device.address)
                if (connectedClients.size + connectedServers.size >= MAX_CONNECTIONS) {
                    stopScanning()
                    stopAdvertising()
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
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
                    onConnectionStateChanged?.invoke(true, device.address)
                    if (connectedClients.size + connectedServers.size >= MAX_CONNECTIONS) {
                        stopScanning()
                        stopAdvertising()
                    }
                }
            }
        }
    }

    // GATT CLIENT LOGIC
    @SuppressLint("MissingPermission")
    fun connectToDevice(device: BluetoothDevice) {
        if (connectedServers.containsKey(device.address)) {
            onConnectionStateChanged?.invoke(true, device.address)
            return
        }
        if (connectedServers.size + connectedClients.size >= MAX_CONNECTIONS) {
            return
        }
        val gatt = device.connectGatt(context, false, gattClientCallback)
        connectedServers[device.address] = gatt
        if (connectedServers.size + connectedClients.size >= MAX_CONNECTIONS) {
            stopScanning()
            stopAdvertising()
        }
    }

    private val gattClientCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                onConnectionStateChanged?.invoke(true, gatt.device.address)
                gatt.requestMtu(512)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                val wasFull = connectedClients.size + connectedServers.size >= MAX_CONNECTIONS
                onConnectionStateChanged?.invoke(false, gatt.device.address)
                connectedServers.remove(gatt.device.address)
                gatt.close()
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
                            @Suppress("DEPRECATION")
                            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                            @Suppress("DEPRECATION")
                            gatt.writeDescriptor(descriptor)
                        }
                    }
                }
            }
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            super.onCharacteristicWrite(gatt, characteristic, status)
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            super.onDescriptorWrite(gatt, descriptor, status)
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

        @Suppress("DEPRECATION")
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

    // COMMUNICATION LOGIC
    @SuppressLint("MissingPermission")
    fun sendMessage(message: String) {
        val packet = MeshPacket(
            originId = nodeId,
            targetId = "BROADCAST",
            ttl = 3,
            payload = message
        )

        val payloadBytes = packet.toByteArray()
        processedMessageIds[packet.messageId] = true

        connectedServers.values.forEach { gatt ->
            val characteristic = gatt.getService(SERVICE_UUID)?.getCharacteristic(CHARACTERISTIC_UUID)
            if (characteristic != null) {
                characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        gatt.writeCharacteristic(characteristic, payloadBytes, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
                    } else {
                        @Suppress("DEPRECATION")
                        characteristic.value = payloadBytes
                        @Suppress("DEPRECATION")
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
                        @Suppress("DEPRECATION")
                        serverCharacteristic.value = payloadBytes
                        bluetoothGattServer?.notifyCharacteristicChanged(client, serverCharacteristic, false)
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    }

    // CLEANUP LOGIC
    @SuppressLint("MissingPermission")
    fun stopAll() {
        stopScanning()
        bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback)
        bluetoothGattServer?.close()
        connectedServers.values.forEach { it.close() }
        connectedServers.clear()
        connectedClients.clear()
    }

    // MULTI-HOP ROUTING LOGIC
    private fun processIncomingPacket(data: ByteArray, senderDevice: BluetoothDevice) {
        val packet = MeshPacket.fromByteArray(data) ?: return

        if (processedMessageIds.containsKey(packet.messageId)) return
        processedMessageIds[packet.messageId] = true

        if (packet.targetId == "BROADCAST" || packet.targetId == nodeId) {
            if (packet.originId != nodeId) {
                onMessageReceived?.invoke(packet.payload)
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
                        @Suppress("DEPRECATION")
                        characteristic.value = payloadBytes
                        @Suppress("DEPRECATION")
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
                        @Suppress("DEPRECATION")
                        serverCharacteristic.value = payloadBytes
                        bluetoothGattServer?.notifyCharacteristicChanged(client, serverCharacteristic, false)
                    }
                }
            }
        }
    }
}