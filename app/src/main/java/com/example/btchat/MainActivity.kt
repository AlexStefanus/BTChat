package com.example.btchat

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {

    // STATE VARIABLES
    private var isBound = mutableStateOf(false)
    private var meshService: MeshService? = null
    private val discoveredDevices = mutableStateListOf<BluetoothDevice>()
    private var isConnected = mutableStateOf(false)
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
                onMessageReceived = {},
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

    // LIFECYCLE
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            val messagesState = remember(isBound.value) {
                meshService?.getAllMessages()
            }?.collectAsState(initial = emptyList())

            val messages = messagesState?.value ?: emptyList()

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
                                    .clickable { meshService?.connectToDevice(device) }
                                    .padding(16.dp)
                            )
                        }
                    }
                } else {
                    LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        items(messages) { msg ->
                            val prefix = if (msg.isFromMe) "Saya: " else "Dia: "
                            Text(text = "$prefix${msg.payload}", modifier = Modifier.padding(vertical = 4.dp))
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
                                if (msg.isNotBlank()) {
                                    meshService?.sendMessage(msg)
                                    messageInput.value = ""
                                }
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

    // PERMISSIONS SECTION
    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val allGranted = permissions.entries.all { it.value }
        if (allGranted) {
            startAndBindMeshService()
        } else {
            isBound.value = false
        }
    }

    private fun requestBluetoothPermissions() {
        val permissionsToRequest = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissionsToRequest.add(Manifest.permission.BLUETOOTH_SCAN)
            permissionsToRequest.add(Manifest.permission.BLUETOOTH_CONNECT)
            permissionsToRequest.add(Manifest.permission.BLUETOOTH_ADVERTISE)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissionsToRequest.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        val missingPermissions = permissionsToRequest.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missingPermissions.isEmpty()) {
            startAndBindMeshService()
        } else {
            requestPermissionLauncher.launch(missingPermissions.toTypedArray())
        }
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