package com.example.btchat

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.example.btchat.data.AppDatabase
import com.example.btchat.data.MessageDao
import com.example.btchat.data.MessageEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import java.util.UUID

class MeshService : Service() {

    // STATE VARIABLES
    private lateinit var bleConnectionManager: BleConnectionManager
    private lateinit var messageDao: MessageDao
    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val binder = LocalBinder()
    private val channelId = "BTChatMeshChannel"
    private val notificationId = 1

    // BROADCAST RECEIVER SECTION
    private val bluetoothStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                when (state) {
                    BluetoothAdapter.STATE_OFF -> {
                        bleConnectionManager.stopAll()
                    }
                    BluetoothAdapter.STATE_ON -> {
                        val bluetoothManager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
                        bleConnectionManager.startServer(bluetoothManager)
                    }
                }
            }
        }
    }

    // BINDER COMPONENT
    inner class LocalBinder : Binder() {
        fun getService(): MeshService = this@MeshService
    }

    // LIFECYCLE
    override fun onCreate() {
        super.onCreate()
        val database = AppDatabase.getDatabase(this)
        messageDao = database.messageDao()

        val bluetoothManager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        bleConnectionManager = BleConnectionManager(this, bluetoothManager.adapter)

        // PENAMBAHAN LOGIKA: Mencegat pesan masuk dan menyimpannya ke Database
        bleConnectionManager.onMessageReceived = { payload ->
            val incomingMessage = MessageEntity(
                messageId = UUID.randomUUID().toString(),
                senderId = "RemoteNode",
                isFromMe = false,
                payload = payload,
                timestamp = System.currentTimeMillis()
            )
            serviceScope.launch {
                messageDao.insertMessage(incomingMessage)
            }
        }

        bleConnectionManager.startServer(bluetoothManager)

        createNotificationChannel()
        startForeground(notificationId, createNotification())

        registerReceiver(bluetoothStateReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
    }

    override fun onDestroy() {
        super.onDestroy()
        unregisterReceiver(bluetoothStateReceiver)
        bleConnectionManager.stopAll()
    }

    override fun onBind(intent: Intent?): IBinder {
        return binder
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    // NOTIFICATION SECTION
    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "Mesh Network Service",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun createNotification(): Notification {
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("BTChat")
            .setContentText("Mesh network sedang berjalan di latar belakang")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    // EXPOSED PUBLIC API
    fun startScanning() {
        bleConnectionManager.startScanning()
    }

    fun connectToDevice(device: BluetoothDevice) {
        bleConnectionManager.connectToDevice(device)
    }

    fun sendMessage(message: String) {
        val outgoingMessage = MessageEntity(
            messageId = UUID.randomUUID().toString(),
            senderId = bleConnectionManager.nodeId,
            isFromMe = true,
            payload = message,
            timestamp = System.currentTimeMillis()
        )
        serviceScope.launch {
            messageDao.insertMessage(outgoingMessage)
        }
        bleConnectionManager.sendMessage(message)
    }

    fun getAllMessages(): Flow<List<MessageEntity>> {
        return messageDao.getAllMessages()
    }

    fun setCallbacks(
        onDeviceFound: (BluetoothDevice) -> Unit,
        onConnectionStateChanged: (Boolean, String) -> Unit
    ) {
        // Callback onMessageReceived dihapus dari sini agar tidak menimpa instruksi database
        bleConnectionManager.onDeviceFound = onDeviceFound
        bleConnectionManager.onConnectionStateChanged = onConnectionStateChanged
    }
}