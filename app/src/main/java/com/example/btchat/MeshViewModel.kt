package com.example.btchat

import android.bluetooth.BluetoothDevice
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.btchat.data.MessageEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// UI STATE MODEL
data class MeshUiState(
    val isServiceBound: Boolean = false,
    val isConnected: Boolean = false,
    val discoveredDevices: List<BluetoothDevice> = emptyList()
)

class MeshViewModel : ViewModel() {

    // STATE VARIABLES
    private val _uiState = MutableStateFlow(MeshUiState())
    val uiState: StateFlow<MeshUiState> = _uiState.asStateFlow()

    private val _messages = MutableStateFlow<List<MessageEntity>>(emptyList())
    val messages: StateFlow<List<MessageEntity>> = _messages.asStateFlow()

    private var meshService: MeshService? = null

    // SERVICE BINDING LOGIC
    fun setService(service: MeshService?) {
        meshService = service
        _uiState.update { it.copy(isServiceBound = service != null) }

        if (service != null) {
            viewModelScope.launch {
                service.getAllMessages().collect { msgs ->
                    _messages.value = msgs
                }
            }

            service.setCallbacks(
                onDeviceFound = { device ->
                    val currentList = _uiState.value.discoveredDevices
                    if (currentList.none { it.address == device.address }) {
                        _uiState.update { it.copy(discoveredDevices = currentList + device) }
                    }
                },
                onConnectionStateChanged = { connected, _ ->
                    _uiState.update { it.copy(isConnected = connected) }
                }
            )
        } else {
            _uiState.update { it.copy(isConnected = false, discoveredDevices = emptyList()) }
        }
    }

    // MESH OPERATIONS
    fun startScanning() {
        meshService?.startScanning()
    }

    fun connectToDevice(device: BluetoothDevice) {
        meshService?.connectToDevice(device)
    }

    fun sendMessage(message: String) {
        meshService?.sendMessage(message)
    }
}