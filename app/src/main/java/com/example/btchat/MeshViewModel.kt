package com.example.btchat

import android.annotation.SuppressLint
import android.app.Application
import android.bluetooth.BluetoothDevice
import android.content.Context
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.btchat.data.ContactEntity
import com.example.btchat.data.MessageEntity
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MeshUiState(
    val isServiceBound: Boolean = false,
    val isConnected: Boolean = false,
    val isScanning: Boolean = false,
    val isDarkMode: Boolean = false,
    val myUsername: String = BleConnectionManager.getDefaultDeviceName(),
    val myNodeId: String = "",
    val discoveredDevices: List<BluetoothDevice> = emptyList(),
    val currentTargetId: String = "BROADCAST",
    val activePeers: Map<String, String> = emptyMap(),
    val reachablePeers: Set<String> = emptySet(),
    val macToNodeId: Map<String, String> = emptyMap(),
    val contacts: List<ContactEntity> = emptyList()
)

class MeshViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = application.getSharedPreferences("btchat_prefs", Context.MODE_PRIVATE)

    companion object {
        const val PREFS_PEER_NAMES = BleConnectionManager.PREFS_PEER_NAMES
        const val PREFS_MAC_MAPPINGS = BleConnectionManager.PREFS_MAC_MAPPINGS

        fun getPersistedPeerNames(context: Context): Map<String, String> {
            return try {
                val p = context.getSharedPreferences(PREFS_PEER_NAMES, Context.MODE_PRIVATE)
                p.all.mapNotNull { (k, v) -> if (v is String && v.isNotBlank()) k to v else null }.toMap()
            } catch (_: Exception) {
                emptyMap()
            }
        }

        fun getPersistedMacMappings(context: Context): Map<String, String> {
            return try {
                val p = context.getSharedPreferences(PREFS_MAC_MAPPINGS, Context.MODE_PRIVATE)
                p.all.mapNotNull { (k, v) -> if (v is String && v.isNotBlank()) k to v else null }.toMap()
            } catch (_: Exception) {
                emptyMap()
            }
        }
    }

    private val _uiState = MutableStateFlow(
        MeshUiState(
            isDarkMode = prefs.getBoolean("is_dark_mode", false),
            myUsername = prefs.getString("user_display_name", null) ?: BleConnectionManager.getDefaultDeviceName(),
            activePeers = getPersistedPeerNames(application),
            macToNodeId = getPersistedMacMappings(application)
        )
    )
    val uiState: StateFlow<MeshUiState> = _uiState.asStateFlow()

    private val _messages = MutableStateFlow<List<MessageEntity>>(emptyList())
    val messages: StateFlow<List<MessageEntity>> = _messages.asStateFlow()

    private val _allMessages = MutableStateFlow<List<MessageEntity>>(emptyList())
    val allMessages: StateFlow<List<MessageEntity>> = _allMessages.asStateFlow()

    @SuppressLint("StaticFieldLeak")
    private var meshService: MeshService? = null
    private var messageObservationJob: Job? = null
    private var allMessageObservationJob: Job? = null
    private var contactObservationJob: Job? = null
    private var scanTimeoutJob: Job? = null

    fun setService(service: MeshService?) {
        meshService = service

        if (service != null) {
            val currentPeers = _uiState.value.activePeers.toMutableMap()
            currentPeers.putAll(service.getPeerNamesMap())

            val currentMacMap = _uiState.value.macToNodeId.toMutableMap()
            currentMacMap.putAll(service.getMacToNodeIdMap())

            _uiState.update {
                it.copy(
                    isServiceBound = true,
                    isConnected = service.isConnected(),
                    myUsername = service.getMyUsername(),
                    myNodeId = service.getMyNodeId(),
                    activePeers = currentPeers,
                    reachablePeers = service.getReachablePeers(),
                    macToNodeId = currentMacMap
                )
            }

            observeMessages(_uiState.value.currentTargetId)
            observeAllMessages()
            observeContacts()

            service.setCallbacks(
                onDeviceFound = { device ->
                    val currentList = _uiState.value.discoveredDevices
                    val updatedList = if (currentList.none { it.address == device.address }) {
                        currentList + device
                    } else {
                        currentList
                    }
                    val currentMacMap = _uiState.value.macToNodeId.toMutableMap()
                    service.getMacToNodeIdMap().forEach { (mac, nid) ->
                        currentMacMap[mac] = nid
                    }
                    val currentPeers = _uiState.value.activePeers.toMutableMap()
                    service.getPeerNamesMap().forEach { (nid, name) ->
                        currentPeers[nid] = name
                    }
                    _uiState.update {
                        it.copy(
                            discoveredDevices = updatedList,
                            macToNodeId = currentMacMap,
                            activePeers = currentPeers
                        )
                    }
                },
                onConnectionStateChanged = { connected, _ ->
                    _uiState.update { it.copy(isConnected = connected) }
                },
                onPeerIdentified = { peerId, peerName, macAddress ->
                    val currentPeers = _uiState.value.activePeers.toMutableMap()
                    currentPeers[peerId] = peerName

                    val currentMacMap = _uiState.value.macToNodeId.toMutableMap()
                    if (macAddress.isNotBlank()) {
                        currentMacMap[macAddress] = peerId
                    }

                    _uiState.update {
                        it.copy(
                            activePeers = currentPeers,
                            macToNodeId = currentMacMap,
                            isConnected = true
                        )
                    }

                    if (macAddress.isNotBlank() && _uiState.value.currentTargetId == macAddress) {
                        _uiState.update { it.copy(currentTargetId = peerId) }
                        observeMessages(peerId)
                    }
                },
                onPeerDeparted = { _ ->
                    // Reachability updates arrive via onReachablePeersChanged; keep known peer names in activePeers
                },
                onReachablePeersChanged = { reachable ->
                    _uiState.update { it.copy(reachablePeers = reachable) }
                }
            )
        } else {
            messageObservationJob?.cancel()
            allMessageObservationJob?.cancel()
            contactObservationJob?.cancel()
            scanTimeoutJob?.cancel()
            _uiState.update {
                it.copy(
                    isServiceBound = false,
                    isConnected = false,
                    isScanning = false,
                    reachablePeers = emptySet(),
                    discoveredDevices = emptyList()
                )
            }
        }
    }

    fun toggleDarkMode(enabled: Boolean) {
        prefs.edit { putBoolean("is_dark_mode", enabled) }
        _uiState.update { it.copy(isDarkMode = enabled) }
    }

    fun updateMyUsername(name: String) {
        val trimmed = name.trim()
        if (trimmed.isNotBlank()) {
            prefs.edit { putString("user_display_name", trimmed) }
            meshService?.setMyUsername(trimmed)
            _uiState.update { it.copy(myUsername = trimmed) }
        }
    }

    fun setTargetId(targetId: String) {
        _uiState.update { it.copy(currentTargetId = targetId) }
        observeMessages(targetId)
    }

    private fun observeMessages(targetId: String) {
        messageObservationJob?.cancel()
        messageObservationJob = viewModelScope.launch {
            val macMap = _uiState.value.macToNodeId
            val actualTargetId = macMap[targetId] ?: targetId
            val associatedMacs = macMap.filter { it.value == actualTargetId }.keys
            val allAliases = (listOf(actualTargetId, targetId) + associatedMacs).distinct()

            meshService?.getMessagesForConversation(allAliases)?.collect { msgs ->
                _messages.value = msgs
            }
        }
    }

    private fun observeAllMessages() {
        allMessageObservationJob?.cancel()
        allMessageObservationJob = viewModelScope.launch {
            meshService?.getAllMessages()?.collect { msgs ->
                _allMessages.value = msgs
            }
        }
    }

    private fun observeContacts() {
        contactObservationJob?.cancel()
        contactObservationJob = viewModelScope.launch {
            meshService?.getAllContacts()?.collect { contactList ->
                _uiState.update { it.copy(contacts = contactList) }
            }
        }
    }

    fun saveContact(nodeId: String, displayName: String) {
        if (nodeId.isNotBlank() && displayName.isNotBlank()) {
            meshService?.saveContact(nodeId, displayName)
        }
    }

    fun deleteConversation(targetId: String) {
        val macMap = _uiState.value.macToNodeId
        val actualTargetId = macMap[targetId] ?: targetId
        val associatedMacs = macMap.filter { it.value == actualTargetId }.keys
        val allAliases = (listOf(actualTargetId, targetId) + associatedMacs).distinct()

        meshService?.deleteConversation(allAliases)
        meshService?.deleteContact(actualTargetId)

        if (_uiState.value.currentTargetId in allAliases) {
            _uiState.update { it.copy(currentTargetId = "BROADCAST") }
        }
    }

    fun startScanning() {
        _uiState.update { it.copy(isScanning = true, discoveredDevices = emptyList()) }
        meshService?.startScanning()
        meshService?.broadcastIdentity()

        scanTimeoutJob?.cancel()
        scanTimeoutJob = viewModelScope.launch {
            delay(12.seconds)
            _uiState.update { it.copy(isScanning = false) }
        }
    }

    fun stopScanning() {
        scanTimeoutJob?.cancel()
        _uiState.update { it.copy(isScanning = false) }
        meshService?.stopScanning()
    }

    fun connectToDevice(device: BluetoothDevice) {
        meshService?.connectToDevice(device)
    }

    fun sendMessage(message: String) {
        val currentTarget = _uiState.value.currentTargetId
        val resolvedTarget = _uiState.value.macToNodeId[currentTarget] ?: currentTarget
        meshService?.sendMessage(message, resolvedTarget)
    }

    fun isTargetConnected(targetId: String): Boolean {
        return meshService?.isNodeConnected(targetId) ?: false
    }
}
