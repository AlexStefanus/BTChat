package com.example.btchat

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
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
    private var uiMessageCallback: ((String) -> Unit)? = null
    private val binder = LocalBinder()
    private val channelId = "BTChatMeshChannel"
    private val notificationId = 1

    // BINDER COMPONENT
    inner class LocalBinder : Binder() {
        fun getService(): MeshService = this@MeshService
    }

    // LIFECYCLE
    override fun onCreate() {
        super.onCreate()

        createNotificationChannel()
        startForeground(notificationId, createNotification())

        val database = AppDatabase.getDatabase(this)
        messageDao = database.messageDao()

        val bluetoothManager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        bleConnectionManager = BleConnectionManager(this, bluetoothManager.adapter)
        bleConnectionManager.startServer(bluetoothManager)

        bleConnectionManager.onMessageReceived = { message ->
            val incomingMessage = MessageEntity(
                messageId = UUID.randomUUID().toString(),
                senderId = "RemoteNode",
                isFromMe = false,
                payload = message,
                timestamp = System.currentTimeMillis()
            )
            serviceScope.launch {
                messageDao.insertMessage(incomingMessage)
            }
            uiMessageCallback?.invoke(message)
        }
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

    // NOTIFICATION LOGIC
    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "BTChat Mesh Network",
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
        onMessageReceived: (String) -> Unit,
        onConnectionStateChanged: (Boolean, String) -> Unit
    ) {
        bleConnectionManager.onDeviceFound = onDeviceFound
        bleConnectionManager.onConnectionStateChanged = onConnectionStateChanged
        this.uiMessageCallback = onMessageReceived
    }
}