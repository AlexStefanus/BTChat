package com.example.btchat

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {

    // STATE VARIABLES
    private var isBound = mutableStateOf(false)
    private var meshService: MeshService? = null
    private val discoveredDevices = mutableStateListOf<BluetoothDevice>()
    private var isConnected = mutableStateOf(false)
    private val chatMessages = mutableStateListOf<String>()
    private var messageInput = mutableStateOf("")

    // SERVICE CONNECTION
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(className: ComponentName, service: IBinder) {
            val binder = service as MeshService.LocalBinder
            meshService = binder.getService()
            isBound.value = true

            meshService?.setCallbacks(
                onDeviceFound = { device ->
                    runOnUiThread {
                        val exists = discoveredDevices.any { it.address == device.address }
                        if (!exists) discoveredDevices.add(device)
                    }
                },
                onMessageReceived = { message ->
                    runOnUiThread {
                        chatMessages.add("Dia: $message")
                    }
                },
                onConnectionStateChanged = { connected, _ ->
                    runOnUiThread {
                        isConnected.value = connected
                    }
                }
            )
        }

        override fun onServiceDisconnected(arg0: ComponentName) {
            isBound.value = false
            meshService = null
        }
    }

    // PERMISSION LAUNCHER
    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        if (permissions.entries.all { it.value }) {
            startAndBindMeshService()
        }
    }

    // LIFECYCLE
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            Column(
                modifier = Modifier.fillMaxSize().padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(text = "BTChat Mesh Node", modifier = Modifier.padding(bottom = 16.dp))

                if (!isBound.value) {
                    Text("Menunggu Izin & Service...")
                } else if (!isConnected.value) {
                    Button(onClick = { meshService?.startScanning() }) {
                        Text("Pindai Perangkat BLE")
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                    LazyColumn {
                        items(discoveredDevices) { device ->
                            @SuppressLint("MissingPermission")
                            val deviceName = device.name ?: "Unknown BLE Device"
                            Text(
                                text = "$deviceName\n${device.address}",
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(8.dp)
                                    .clickable { meshService?.connectToDevice(device) }
                            )
                        }
                    }
                } else {
                    LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        items(chatMessages) { msg ->
                            Text(text = msg, modifier = Modifier.padding(vertical = 4.dp))
                        }
                    }
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = messageInput.value,
                            onValueChange = { messageInput.value = it },
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                val msg = messageInput.value
                                meshService?.sendMessage(msg)
                                chatMessages.add("Saya: $msg")
                                messageInput.value = ""
                            },
                            modifier = Modifier.padding(start = 8.dp)
                        ) {
                            Text("Kirim")
                        }
                    }
                }
            }
        }
        requestBluetoothPermissions()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isBound.value) {
            unbindService(connection)
            isBound.value = false
        }
    }

    // PERMISSION LOGIC
    private fun requestBluetoothPermissions() {
        val permissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_ADVERTISE,
                Manifest.permission.ACCESS_FINE_LOCATION
            )
        } else {
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION
            )
        }
        requestPermissionLauncher.launch(permissions)
    }

    // SERVICE CONTROL LOGIC
    private fun startAndBindMeshService() {
        val serviceIntent = Intent(this, MeshService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }
        bindService(serviceIntent, connection, Context.BIND_AUTO_CREATE)
    }
}