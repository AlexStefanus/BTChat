package com.example.btchat

import android.bluetooth.BluetoothDevice
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.btchat.data.ContactEntity
import com.example.btchat.data.MessageEntity
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// UI STATE MODEL SECTION
data class MeshUiState(
    val isServiceBound: Boolean = false,
    val isConnected: Boolean = false,
    val discoveredDevices: List<BluetoothDevice> = emptyList(),
    val currentTargetId: String = "BROADCAST",
    val activePeers: Map<String, String> = emptyMap(),
    val macToNodeId: Map<String, String> = emptyMap(),
    val contacts: List<ContactEntity> = emptyList()
)

class MeshViewModel : ViewModel() {

    // STATE VARIABLES SECTION
    private val _uiState = MutableStateFlow(MeshUiState())
    val uiState: StateFlow<MeshUiState> = _uiState.asStateFlow()

    private val _messages = MutableStateFlow<List<MessageEntity>>(emptyList())
    val messages: StateFlow<List<MessageEntity>> = _messages.asStateFlow()

    private val _allMessages = MutableStateFlow<List<MessageEntity>>(emptyList())
    val allMessages: StateFlow<List<MessageEntity>> = _allMessages.asStateFlow()

    private var meshService: MeshService? = null
    private var messageObservationJob: Job? = null
    private var allMessageObservationJob: Job? = null
    private var contactObservationJob: Job? = null

    // SERVICE BINDING SECTION
    fun setService(service: MeshService?) {
        meshService = service
        _uiState.update { it.copy(isServiceBound = service != null) }

        if (service != null) {
            observeMessages(_uiState.value.currentTargetId)
            observeAllMessages()
            observeContacts()

            service.setCallbacks(
                onDeviceFound = { device ->
                    val currentList = _uiState.value.discoveredDevices
                    if (currentList.none { it.address == device.address }) {
                        _uiState.update { it.copy(discoveredDevices = currentList + device) }
                    }
                },
                onConnectionStateChanged = { connected, _ ->
                    _uiState.update { it.copy(isConnected = connected) }
                },
                onPeerIdentified = { peerId, peerName, macAddress ->
                    val currentPeers = _uiState.value.activePeers.toMutableMap()
                    currentPeers[peerId] = peerName

                    val currentMacMap = _uiState.value.macToNodeId.toMutableMap()
                    currentMacMap[macAddress] = peerId

                    _uiState.update { it.copy(activePeers = currentPeers, macToNodeId = currentMacMap) }

                    if (_uiState.value.currentTargetId == macAddress) {
                        observeMessages(macAddress)
                    }
                }
            )
        } else {
            messageObservationJob?.cancel()
            allMessageObservationJob?.cancel()
            contactObservationJob?.cancel()
            _uiState.update {
                it.copy(
                    isConnected = false,
                    discoveredDevices = emptyList(),
                    activePeers = emptyMap(),
                    macToNodeId = emptyMap()
                )
            }
        }
    }

    // MESSAGE OBSERVATION SECTION
    fun setTargetId(targetId: String) {
        _uiState.update { it.copy(currentTargetId = targetId) }
        observeMessages(targetId)
    }

    private fun observeMessages(targetId: String) {
        messageObservationJob?.cancel()
        messageObservationJob = viewModelScope.launch {
            val actualTargetId = _uiState.value.macToNodeId[targetId] ?: targetId
            meshService?.getMessagesForConversation(actualTargetId)?.collect { msgs ->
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

    // CONTACT OBSERVATION SECTION
    private fun observeContacts() {
        contactObservationJob?.cancel()
        contactObservationJob = viewModelScope.launch {
            meshService?.getAllContacts()?.collect { contactList ->
                _uiState.update { it.copy(contacts = contactList) }
            }
        }
    }

    // CONTACT OPERATIONS SECTION
    fun saveContact(nodeId: String, displayName: String) {
        if (nodeId.isNotBlank() && displayName.isNotBlank()) {
            meshService?.saveContact(nodeId, displayName)
        }
    }

    // MESH OPERATIONS SECTION
    fun startScanning() {
        meshService?.startScanning()
    }

    fun connectToDevice(device: BluetoothDevice) {
        meshService?.connectToDevice(device)
    }

    fun sendMessage(message: String) {
        val currentTarget = _uiState.value.currentTargetId
        val resolvedTarget = _uiState.value.macToNodeId[currentTarget] ?: currentTarget
        meshService?.sendMessage(message, resolvedTarget)
    }

    fun updateMyUsername(name: String) {
        if(name.isNotBlank()) {
            meshService?.setMyUsername(name)
        }
    }
}