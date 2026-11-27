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
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import com.example.btchat.data.AppDatabase
import com.example.btchat.data.ContactDao
import com.example.btchat.data.ContactEntity
import com.example.btchat.data.MessageDao
import com.example.btchat.data.MessageEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import java.util.UUID

class MeshService : Service() {

    private lateinit var bleConnectionManager: BleConnectionManager
    private lateinit var messageDao: MessageDao
    private lateinit var contactDao: ContactDao
    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val binder = LocalBinder()
    private val channelId = "BTChatMeshChannel"
    private val notificationId = 1

    private val bluetoothStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                when (state) {
                    BluetoothAdapter.STATE_OFF -> {
                        bleConnectionManager.stopAll()
                    }
                    BluetoothAdapter.STATE_ON -> {
                        val bluetoothManager = getSystemService(BluetoothManager::class.java)
                        if (bluetoothManager != null) {
                            bleConnectionManager.startServer(bluetoothManager)
                            bleConnectionManager.startPeriodicScan()
                        }
                    }
                }
            }
        }
    }

    inner class LocalBinder : Binder() {
        fun getService(): MeshService = this@MeshService
    }

    override fun onCreate() {
        super.onCreate()
        val database = AppDatabase.getDatabase(this)
        messageDao = database.messageDao()
        contactDao = database.contactDao()

        val bluetoothManager = getSystemService(BluetoothManager::class.java)
        bleConnectionManager = BleConnectionManager(this, bluetoothManager?.adapter)

        val prefs = getSharedPreferences("btchat_prefs", MODE_PRIVATE)
        val savedName = prefs.getString("user_display_name", null)
        if (!savedName.isNullOrBlank()) {
            bleConnectionManager.username = savedName
        }

        bleConnectionManager.onMessageReceived = { payload, originId, latency, messageId, sentTimestamp, receivedTimestamp, initialTtl, finalTtl ->
            val incomingMessage = MessageEntity(
                messageId = messageId.ifBlank { UUID.randomUUID().toString() },
                senderId = originId,
                targetId = bleConnectionManager.nodeId,
                isFromMe = false,
                payload = payload,
                timestamp = receivedTimestamp,
                sentTimestamp = sentTimestamp,
                latency = latency,
                initialTtl = initialTtl,
                finalTtl = finalTtl
            )
            serviceScope.launch {
                messageDao.insertMessage(incomingMessage)
            }
        }

        bleConnectionManager.startServer(bluetoothManager)
        bleConnectionManager.startPeriodicScan()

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

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            channelId,
            "Mesh Network Service",
            NotificationManager.IMPORTANCE_LOW
        )
        val manager = getSystemService(NotificationManager::class.java)
        manager?.createNotificationChannel(channel)
    }

    private fun createNotification(): Notification {
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("BTChat")
            .setContentText("Mesh network sedang berjalan di latar belakang")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    fun startScanning() {
        bleConnectionManager.startScanning()
    }

    fun stopScanning() {
        bleConnectionManager.stopScanning()
    }

    fun connectToDevice(device: BluetoothDevice) {
        bleConnectionManager.connectToDevice(device)
    }

    fun sendMessage(message: String, targetId: String = "BROADCAST") {
        val resolvedTargetId = bleConnectionManager.resolveToNodeId(targetId)
        val safeMessage = if (message.length > bleConnectionManager.MAX_PAYLOAD_LENGTH) {
            message.take(bleConnectionManager.MAX_PAYLOAD_LENGTH)
        } else {
            message
        }

        val messageId = UUID.randomUUID().toString()
        val sentAt = System.currentTimeMillis()
        val outgoingMessage = MessageEntity(
            messageId = messageId,
            senderId = bleConnectionManager.nodeId,
            targetId = resolvedTargetId,
            isFromMe = true,
            payload = safeMessage,
            timestamp = sentAt,
            sentTimestamp = sentAt,
            latency = 0L,
            initialTtl = bleConnectionManager.DEFAULT_TTL,
            finalTtl = bleConnectionManager.DEFAULT_TTL
        )
        serviceScope.launch {
            messageDao.insertMessage(outgoingMessage)
        }
        bleConnectionManager.sendMessage(safeMessage, resolvedTargetId, messageId, sentAt)
    }

    fun isConnected(): Boolean = bleConnectionManager.isMeshConnected()

    fun isNodeConnected(targetId: String): Boolean = bleConnectionManager.isNodeConnected(targetId)

    fun getReachablePeers(): Set<String> = bleConnectionManager.getActiveMeshPeers()

    fun getAllMessages(): Flow<List<MessageEntity>> {
        return messageDao.getAllMessages()
    }

    fun getMessagesForConversation(ids: List<String>): Flow<List<MessageEntity>> {
        return messageDao.getMessagesForConversation(ids)
    }

    fun deleteConversation(ids: List<String>) {
        serviceScope.launch {
            messageDao.deleteConversation(ids)
        }
    }

    fun getMacToNodeIdMap(): Map<String, String> {
        return bleConnectionManager.getMacToNodeIdMap()
    }

    fun setCallbacks(
        onDeviceFound: (BluetoothDevice) -> Unit,
        onConnectionStateChanged: (Boolean, String) -> Unit,
        onPeerIdentified: (String, String, String) -> Unit,
        onPeerDeparted: (String) -> Unit,
        onReachablePeersChanged: (Set<String>) -> Unit
    ) {
        bleConnectionManager.onDeviceFound = onDeviceFound
        bleConnectionManager.onConnectionStateChanged = onConnectionStateChanged
        bleConnectionManager.onPeerDeparted = onPeerDeparted
        bleConnectionManager.onReachablePeersChanged = onReachablePeersChanged
        bleConnectionManager.onPeerIdentified = { peerId, peerName, macAddress ->
            if (macAddress.isNotBlank()) {
                serviceScope.launch {
                    messageDao.migrateMacTargetToNodeId(macAddress, peerId)
                    messageDao.migrateMacSenderToNodeId(macAddress, peerId)
                }
            }
            onPeerIdentified.invoke(peerId, peerName, macAddress)
        }
    }

    fun broadcastIdentity() {
        bleConnectionManager.broadcastIdentity()
    }

    fun getMyUsername(): String = bleConnectionManager.username

    fun getMyNodeId(): String = bleConnectionManager.nodeId

    fun getPeerNamesMap(): Map<String, String> = bleConnectionManager.getPeerNamesMap()

    fun setMyUsername(name: String) {
        val prefs = getSharedPreferences("btchat_prefs", MODE_PRIVATE)
        prefs.edit { putString("user_display_name", name) }

        bleConnectionManager.updateUsername(name)
    }

    fun saveContact(nodeId: String, displayName: String) {
        val resolvedId = bleConnectionManager.resolveToNodeId(nodeId)
        serviceScope.launch {
            contactDao.insertOrUpdateContact(ContactEntity(resolvedId, displayName))
        }
    }

    fun deleteContact(nodeId: String) {
        serviceScope.launch {
            contactDao.deleteContact(nodeId)
        }
    }

    fun getAllContacts(): Flow<List<ContactEntity>> {
        return contactDao.getAllContacts()
    }
}
