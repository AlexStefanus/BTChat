package com.example.btchat

import android.app.Service
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.IBinder

class MeshService : Service() {

    // STATE VARIABLES
    private lateinit var bleConnectionManager: BleConnectionManager
    private val binder = LocalBinder()

    // BINDER COMPONENT
    inner class LocalBinder : Binder() {
        fun getService(): MeshService = this@MeshService
    }

    // LIFECYCLE
    override fun onCreate() {
        super.onCreate()
        val bluetoothManager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        bleConnectionManager = BleConnectionManager(this, bluetoothManager.adapter)
        bleConnectionManager.startServer(bluetoothManager)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder {
        return binder
    }

    override fun onDestroy() {
        super.onDestroy()
        bleConnectionManager.stopAll()
    }

    // EXPOSED PUBLIC API
    fun startScanning() {
        bleConnectionManager.startScanning()
    }

    fun connectToDevice(device: BluetoothDevice) {
        bleConnectionManager.connectToDevice(device)
    }

    fun sendMessage(message: String) {
        bleConnectionManager.sendMessage(message)
    }

    fun setCallbacks(
        onDeviceFound: (BluetoothDevice) -> Unit,
        onMessageReceived: (String) -> Unit,
        onConnectionStateChanged: (Boolean, String) -> Unit
    ) {
        bleConnectionManager.onDeviceFound = onDeviceFound
        bleConnectionManager.onMessageReceived = onMessageReceived
        bleConnectionManager.onConnectionStateChanged = onConnectionStateChanged
    }
}