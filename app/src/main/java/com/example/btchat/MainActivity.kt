package com.example.btchat

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.navigation.NavController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.btchat.ui.theme.BTChatTheme
import com.example.btchat.ui.theme.DarkTopBarBackground
import com.example.btchat.ui.theme.DateBadgeBackground
import com.example.btchat.ui.theme.LightTopBarBackground
import com.example.btchat.ui.theme.MeshConnectedGreen
import com.example.btchat.ui.theme.MeshErrorRed
import com.example.btchat.ui.theme.MeshSearchingYellow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {

    // SERVICE BINDING AND PERMISSION STATE SECTION
    private val viewModel: MeshViewModel by viewModels()
    private val showPermissionWarningDialog = mutableStateOf(false)
    private val showBluetoothEnableDialog = mutableStateOf(false)

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(className: ComponentName, service: IBinder) {
            val binder = service as MeshService.LocalBinder
            viewModel.setService(binder.getService())
        }

        override fun onServiceDisconnected(arg0: ComponentName) {
            viewModel.setService(null)
        }
    }

    private val enableBluetoothLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK || isBluetoothEnabled()) {
            showBluetoothEnableDialog.value = false
            startAndBindMeshService()
        } else {
            showBluetoothEnableDialog.value = true
        }
    }

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (areCorePermissionsGranted()) {
            showPermissionWarningDialog.value = false
            checkAndEnableBluetooth()
        } else {
            showPermissionWarningDialog.value = true
        }
    }

    // ACTIVITY LIFECYCLE SECTION
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val uiState by viewModel.uiState.collectAsState()
            val showPermDialog by showPermissionWarningDialog
            val showBtDialog by showBluetoothEnableDialog

            BTChatTheme(darkTheme = uiState.isDarkMode) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    BtChatNavigationApp(viewModel)

                    if (showPermDialog) {
                        AlertDialog(
                            onDismissRequest = {},
                            shape = RoundedCornerShape(20.dp),
                            title = {
                                Text(
                                    text = "Izin Akses Diperlukan",
                                    fontWeight = FontWeight.Bold
                                )
                            },
                            text = {
                                Text(
                                    text = "BTChat membutuhkan izin Lokasi dan Bluetooth agar dapat memindai perangkat sekitar dan membentuk jaringan BLE Mesh. Silakan berikan izin untuk melanjutkan."
                                )
                            },
                            confirmButton = {
                                Button(
                                    onClick = {
                                        showPermissionWarningDialog.value = false
                                        requestBluetoothPermissions()
                                    }
                                ) {
                                    Text("Minta Ulang Izin")
                                }
                            },
                            dismissButton = {
                                TextButton(
                                    onClick = {
                                        val intent = Intent(
                                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            Uri.fromParts("package", packageName, null)
                                        )
                                        startActivity(intent)
                                    }
                                ) {
                                    Text("Buka Pengaturan")
                                }
                            }
                        )
                    }

                    if (showBtDialog) {
                        AlertDialog(
                            onDismissRequest = {},
                            shape = RoundedCornerShape(20.dp),
                            title = {
                                Text(
                                    text = "Bluetooth Tidak Aktif",
                                    fontWeight = FontWeight.Bold
                                )
                            },
                            text = {
                                Text(
                                    text = "Fitur Bluetooth wajib diaktifkan agar perangkat dapat terhubung ke jaringan multi-hop BLE. Aktifkan Bluetooth sekarang?"
                                )
                            },
                            confirmButton = {
                                Button(
                                    onClick = {
                                        showBluetoothEnableDialog.value = false
                                        checkAndEnableBluetooth()
                                    }
                                ) {
                                    Text("Aktifkan Bluetooth")
                                }
                            }
                        )
                    }
                }
            }
        }

        if (savedInstanceState == null) {
            requestBluetoothPermissions()
        } else if (areCorePermissionsGranted() && isBluetoothEnabled()) {
            startAndBindMeshService()
        }
    }

    override fun onResume() {
        super.onResume()
        if (showPermissionWarningDialog.value && areCorePermissionsGranted()) {
            showPermissionWarningDialog.value = false
            checkAndEnableBluetooth()
        } else if (showBluetoothEnableDialog.value && areCorePermissionsGranted() && isBluetoothEnabled()) {
            showBluetoothEnableDialog.value = false
            startAndBindMeshService()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unbindService(connection)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    // PERMISSION AND BLUETOOTH INITIALIZATION SECTION
    private fun getCorePermissions(): List<String> {
        val core = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            core.add(Manifest.permission.BLUETOOTH_SCAN)
            core.add(Manifest.permission.BLUETOOTH_CONNECT)
            core.add(Manifest.permission.BLUETOOTH_ADVERTISE)
        }
        return core
    }

    private fun areCorePermissionsGranted(): Boolean {
        return getCorePermissions().all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun isBluetoothEnabled(): Boolean {
        val bluetoothManager = getSystemService(BluetoothManager::class.java)
        return bluetoothManager?.adapter?.isEnabled == true
    }

    private fun requestBluetoothPermissions() {
        val permissionsToRequest = getCorePermissions().toMutableList()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissionsToRequest.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        val missingPermissions = permissionsToRequest.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missingPermissions.isEmpty() || areCorePermissionsGranted()) {
            checkAndEnableBluetooth()
        } else {
            requestPermissionLauncher.launch(missingPermissions.toTypedArray())
        }
    }

    private fun checkAndEnableBluetooth() {
        if (!isBluetoothEnabled()) {
            val enableBtIntent = Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
            enableBluetoothLauncher.launch(enableBtIntent)
        } else {
            startAndBindMeshService()
        }
    }

    private fun startAndBindMeshService() {
        val serviceIntent = Intent(this, MeshService::class.java)
        startForegroundService(serviceIntent)
        bindService(serviceIntent, connection, BIND_AUTO_CREATE)
    }
}

// NAVIGATION AND HELPER FUNCTIONS SECTION
@Composable
fun BtChatNavigationApp(viewModel: MeshViewModel) {
    val navController = rememberNavController()

    NavHost(navController = navController, startDestination = "home") {
        composable("home") {
            HomeScreen(viewModel = viewModel, navController = navController)
        }
        composable("chat/{targetId}") { backStackEntry ->
            val targetId = backStackEntry.arguments?.getString("targetId") ?: return@composable
            ChatScreen(viewModel = viewModel, targetId = targetId, navController = navController)
        }
        composable("settings") {
            SettingsScreen(viewModel = viewModel, navController = navController)
        }
    }
}

fun formatTimestamp(timestamp: Long): String {
    if (timestamp <= 0L) return ""
    val now = System.currentTimeMillis()
    val diffDays = (now - timestamp) / (1000 * 60 * 60 * 24)

    return when {
        diffDays == 0L -> SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timestamp))
        diffDays == 1L -> "Kemarin"
        diffDays < 7L -> SimpleDateFormat("EEE", Locale.getDefault()).format(Date(timestamp))
        else -> SimpleDateFormat("dd/MM", Locale.getDefault()).format(Date(timestamp))
    }
}

@SuppressLint("MissingPermission")
fun getDeviceNameSafely(device: BluetoothDevice): String? {
    return try {
        device.name
    } catch (_: SecurityException) {
        null
    }
}

@Composable
fun rememberDeviceReadinessState(): Pair<Boolean, String> {
    val context = LocalContext.current
    val bluetoothManager = remember { context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager }
    val locationManager = remember { context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager }

    fun checkStatus(): Pair<Boolean, String> {
        val isBtEnabled = bluetoothManager?.adapter?.isEnabled == true
        val isLocEnabled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            locationManager?.isLocationEnabled == true
        } else {
            locationManager?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true ||
                    locationManager?.isProviderEnabled(LocationManager.NETWORK_PROVIDER) == true
        }

        return when {
            !isBtEnabled && !isLocEnabled -> false to "Bluetooth & Lokasi Belum Diaktifkan"
            !isBtEnabled -> false to "Bluetooth Belum Diaktifkan"
            !isLocEnabled -> false to "Lokasi Belum Diaktifkan"
            else -> true to "Terhubung"
        }
    }

    var status by remember { mutableStateOf(checkStatus()) }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                status = checkStatus()
            }
        }
        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(LocationManager.PROVIDERS_CHANGED_ACTION)
        }
        context.registerReceiver(receiver, filter)
        onDispose {
            try {
                context.unregisterReceiver(receiver)
            } catch (_: Exception) {
            }
        }
    }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                status = checkStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    return status
}

// HOME AND DEVICE SCANNER SCREEN SECTION
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(viewModel: MeshViewModel, navController: NavController) {
    val uiState by viewModel.uiState.collectAsState()
    val allMessages by viewModel.allMessages.collectAsState()
    var showScanDialog by rememberSaveable { mutableStateOf(false) }

    val (isDeviceReady, statusText) = rememberDeviceReadinessState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "BTChat",
                            fontWeight = FontWeight.Bold,
                            fontSize = 22.sp
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val dotColor = if (isDeviceReady) MeshConnectedGreen else MeshErrorRed

                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(dotColor)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isDeviceReady) MaterialTheme.colorScheme.onSurfaceVariant else MeshErrorRed
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { navController.navigate("settings") }) {
                        Icon(
                            Icons.Default.Settings,
                            contentDescription = "Pengaturan Nama & Tema",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    IconButton(onClick = {
                        viewModel.startScanning()
                        showScanDialog = true
                    }) {
                        Icon(
                            Icons.Default.Search,
                            contentDescription = "Pindai Perangkat Sekitar",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = if (uiState.isDarkMode) DarkTopBarBackground else LightTopBarBackground,
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                )
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            val contacts = uiState.contacts
            val activePeers = uiState.activePeers
            val macMap = uiState.macToNodeId

            val chatSet = mutableSetOf<String>()
            contacts.forEach { chatSet.add(it.nodeId) }
            allMessages.forEach { msg ->
                val peer = if (msg.isFromMe) msg.targetId else msg.senderId
                if (peer != "BROADCAST") {
                    val resolved = macMap[peer] ?: peer
                    chatSet.add(resolved)
                }
            }
            if (uiState.currentTargetId != "BROADCAST" && uiState.currentTargetId.isNotBlank()) {
                val resolvedCurrent = macMap[uiState.currentTargetId] ?: uiState.currentTargetId
                chatSet.add(resolvedCurrent)
            }

            val sortedChatList = chatSet.toList().sortedByDescending { peerId ->
                val associatedMacs = macMap.filter { it.value == peerId }.keys
                val allAliases = (listOf(peerId) + associatedMacs).distinct()
                allMessages.lastOrNull {
                    (it.isFromMe && it.targetId in allAliases) || (!it.isFromMe && it.senderId in allAliases)
                }?.timestamp ?: 0L
            }

            if (sortedChatList.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Belum Ada Percakapan",
                        fontWeight = FontWeight.Medium,
                        fontSize = 16.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(sortedChatList) { peerId ->
                        val contactName = contacts.find { it.nodeId == peerId }?.displayName
                        val peerName = activePeers[peerId] ?: (if (peerId.length <= 8) "Node $peerId" else peerId)
                        val displayName = contactName ?: peerName

                        val associatedMacs = macMap.filter { it.value == peerId }.keys
                        val allAliases = (listOf(peerId) + associatedMacs).distinct()

                        val lastMessage = allMessages.lastOrNull {
                            (it.isFromMe && it.targetId in allAliases) || (!it.isFromMe && it.senderId in allAliases)
                        }

                        val snippetText = if (lastMessage != null) {
                            val prefix = if (lastMessage.isFromMe) "✓ " else ""
                            "$prefix${lastMessage.payload}"
                        } else {
                            ""
                        }

                        val timeString = if (lastMessage != null) formatTimestamp(lastMessage.timestamp) else ""

                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 4.dp)
                                .clickable { navController.navigate("chat/$peerId") },
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surface
                            ),
                            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            Icons.Default.Person,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(28.dp)
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.width(14.dp))

                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = displayName,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 16.sp,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (timeString.isNotEmpty()) {
                                            Text(
                                                text = timeString,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    if (snippetText.isNotEmpty()) {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = snippetText,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showScanDialog) {
        AlertDialog(
            onDismissRequest = {
                viewModel.stopScanning()
                showScanDialog = false
            },
            shape = RoundedCornerShape(24.dp),
            containerColor = MaterialTheme.colorScheme.surface,
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Perangkat Sekitar",
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    IconButton(onClick = { viewModel.startScanning() }) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = "Pindai Ulang",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            },
            text = {
                Column {
                    if (uiState.isScanning) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "Memindai sinyal BLE sekitar...",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    val macMap = uiState.macToNodeId
                    val directNodeIds = mutableSetOf<String>()

                    data class PeerItem(
                        val id: String,
                        val title: String,
                        val subtitle: String,
                        val device: BluetoothDevice? = null,
                        val isDirect: Boolean = true
                    )

                    val peerItems = mutableListOf<PeerItem>()

                    val uniqueDevices = uiState.discoveredDevices.distinctBy { device ->
                        macMap[device.address] ?: device.address
                    }
                    uniqueDevices.forEach { device ->
                        val peerNodeId = macMap[device.address]
                        if (peerNodeId != null) directNodeIds.add(peerNodeId)
                        val contact = uiState.contacts.find { it.nodeId == peerNodeId }
                        val activeName = peerNodeId?.let { uiState.activePeers[it] }
                        val rawDeviceName = getDeviceNameSafely(device)
                        val titleText = contact?.displayName ?: activeName ?: (rawDeviceName ?: if (peerNodeId != null) "Node $peerNodeId" else "Perangkat Sekitar")
                        val subtitleText = if (peerNodeId != null) "Koneksi Langsung • $peerNodeId" else device.address
                        val targetChatId = peerNodeId ?: device.address
                        peerItems.add(PeerItem(id = targetChatId, title = titleText, subtitle = subtitleText, device = device, isDirect = true))
                    }

                    uiState.reachablePeers.forEach { peerId ->
                        if (peerId != uiState.myNodeId && !directNodeIds.contains(peerId)) {
                            val contact = uiState.contacts.find { it.nodeId == peerId }
                            val peerName = uiState.activePeers[peerId] ?: "Node $peerId"
                            val titleText = contact?.displayName ?: peerName
                            val subtitleText = "Koneksi Mesh $peerId"
                            peerItems.add(PeerItem(id = peerId, title = titleText, subtitle = subtitleText, device = null, isDirect = false))
                        }
                    }

                    if (peerItems.isEmpty()) {
                        Text(
                            text = if (uiState.isScanning) "Mendeteksi sinyal BLE dari perangkat di sekitar" else "Tidak ada perangkat yang ditemukan. Pastikan Bluetooth perangkat lain aktif.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 12.dp)
                        )
                    } else {
                        LazyColumn(modifier = Modifier.padding(top = 4.dp)) {
                            items(peerItems) { peer ->
                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp)
                                        .clickable {
                                            if (peer.device != null) {
                                                viewModel.connectToDevice(peer.device)
                                            }
                                            viewModel.stopScanning()
                                            showScanDialog = false
                                            navController.navigate("chat/${peer.id}")
                                        },
                                    shape = RoundedCornerShape(12.dp),
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                                    )
                                ) {
                                    Column(modifier = Modifier.padding(14.dp)) {
                                        Text(
                                            text = peer.title,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = peer.subtitle,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.stopScanning()
                        showScanDialog = false
                    }
                ) {
                    Text(
                        text = "Tutup",
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        )
    }
}

// SETTINGS SCREEN SECTION
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(viewModel: MeshViewModel, navController: NavController) {
    val uiState by viewModel.uiState.collectAsState()
    var nameInput by rememberSaveable { mutableStateOf(uiState.myUsername) }
    var isError by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current

    LaunchedEffect(uiState.myUsername) {
        if (nameInput.isBlank() || nameInput == "Alexander" || nameInput.startsWith("User_")) {
            nameInput = uiState.myUsername
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Pengaturan", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = { navController.navigateUp() }) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Kembali",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = if (uiState.isDarkMode) DarkTopBarBackground else LightTopBarBackground,
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                )
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    text = "Nama Anda",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 6.dp)
                )

                OutlinedTextField(
                    value = nameInput,
                    onValueChange = {
                        if (it.length <= 25) {
                            nameInput = it
                            if (it.isNotBlank()) isError = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    isError = isError,
                    supportingText = {
                        if (isError) {
                            Text("Nama identitas tidak boleh kosong!", color = MaterialTheme.colorScheme.error)
                        } else {
                            Text("${nameInput.length}/25 karakter", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    },
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(24.dp))

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "Mode Gelap (Dark Mode)",
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = if (uiState.isDarkMode) "Tema gelap modern aktif" else "Tema terang aktif",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = uiState.isDarkMode,
                            onCheckedChange = { viewModel.toggleDarkMode(it) }
                        )
                    }
                }
            }

            Button(
                onClick = {
                    if (nameInput.isBlank()) {
                        isError = true
                    } else {
                        viewModel.updateMyUsername(nameInput)
                        Toast.makeText(context, "Nama berhasil disimpan", Toast.LENGTH_SHORT).show()
                        navController.navigateUp()
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(26.dp)
            ) {
                Text(
                    text = "Simpan",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

// CHAT CONVERSATION SCREEN SECTION
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(viewModel: MeshViewModel, targetId: String, navController: NavController) {
    val uiState by viewModel.uiState.collectAsState()
    val messages by viewModel.messages.collectAsState()
    var messageInput by rememberSaveable { mutableStateOf("") }
    var showSaveContactDialog by rememberSaveable { mutableStateOf(false) }
    var showDeleteConfirmDialog by rememberSaveable { mutableStateOf(false) }
    var contactNameInput by rememberSaveable { mutableStateOf("") }
    var selectedMessageForInfoId by rememberSaveable { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()

    val selectedMessageForInfo = remember(messages, selectedMessageForInfoId) {
        selectedMessageForInfoId?.let { id -> messages.find { it.messageId == id } }
    }

    val resolvedNodeId = uiState.macToNodeId[targetId] ?: targetId
    val contactName = uiState.contacts.find { it.nodeId == resolvedNodeId || it.nodeId == targetId }?.displayName
    val activeName = uiState.activePeers[resolvedNodeId] ?: uiState.activePeers[targetId]
    val displayName = contactName ?: activeName ?: (if (resolvedNodeId.length <= 8) "Node $resolvedNodeId" else resolvedNodeId)

    val (isDeviceReady, _) = rememberDeviceReadinessState()
    val isTargetConnected = isDeviceReady && uiState.isConnected && (
        targetId == "BROADCAST" ||
            uiState.reachablePeers.contains(resolvedNodeId) ||
            uiState.reachablePeers.contains(targetId) ||
            viewModel.isTargetConnected(targetId)
        )

    LaunchedEffect(targetId) {
        viewModel.setTargetId(targetId)
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.clickable {
                            val initialName = contactName ?: activeName ?: if (displayName.startsWith("Node ")) "" else displayName
                            contactNameInput = initialName
                            showSaveContactDialog = true
                        }
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.size(40.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Default.Person,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = displayName,
                                fontWeight = FontWeight.Bold,
                                fontSize = 17.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            if (contactName == null) {
                                Text(
                                    text = "Ketuk untuk menyimpan",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = if (isTargetConnected) "Terhubung via Bluetooth" else "Koneksi Terputus",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isTargetConnected) MaterialTheme.colorScheme.onSurfaceVariant else MeshErrorRed,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { navController.navigateUp() }) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Kembali",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                },
                actions = {
                    var showMenu by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { showMenu = true }) {
                            Icon(
                                Icons.Default.MoreVert,
                                contentDescription = "Menu Lainnya",
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        DropdownMenu(
                            expanded = showMenu,
                            onDismissRequest = { showMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("Hapus Obrolan") },
                                onClick = {
                                    showMenu = false
                                    showDeleteConfirmDialog = true
                                },
                                leadingIcon = {
                                    Icon(
                                        Icons.Default.Delete,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = if (uiState.isDarkMode) DarkTopBarBackground else LightTopBarBackground,
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                )
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                reverseLayout = false
            ) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = DateBadgeBackground
                        ) {
                            Text(
                                text = "Hari Ini",
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                items(messages) { msg ->
                    val isMine = msg.isFromMe
                    val alignment = if (isMine) Alignment.End else Alignment.Start
                    val bubbleColor = if (isMine) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    }
                    val bubbleTextColor = if (isMine) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        horizontalAlignment = alignment
                    ) {
                        Surface(
                            shape = RoundedCornerShape(
                                topStart = 16.dp,
                                topEnd = 16.dp,
                                bottomStart = if (isMine) 16.dp else 4.dp,
                                bottomEnd = if (isMine) 4.dp else 16.dp
                            ),
                            color = bubbleColor,
                            modifier = Modifier.clickable {
                                selectedMessageForInfoId = msg.messageId
                            }
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                                Text(
                                    text = msg.payload,
                                    fontSize = 15.sp,
                                    color = bubbleTextColor
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Row(
                                    modifier = Modifier.align(Alignment.End),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(msg.timestamp)),
                                        fontSize = 10.sp,
                                        color = bubbleTextColor.copy(alpha = 0.7f)
                                    )
                                    if (isMine) {
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Icon(
                                            Icons.Default.Check,
                                            contentDescription = "Terkirim",
                                            modifier = Modifier.size(12.dp),
                                            tint = bubbleTextColor.copy(alpha = 0.8f)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = messageInput,
                    onValueChange = { input ->
                        if (input.length <= 150) {
                            messageInput = input
                        }
                    },
                    modifier = Modifier.weight(1f),
                    placeholder = {
                        Text(
                            text = "Ketik pesan...",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    shape = RoundedCornerShape(26.dp),
                    singleLine = true,
                    supportingText = {
                        if (messageInput.isNotEmpty()) {
                            Text(
                                text = "${messageInput.length}/150",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (messageInput.length >= 140) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                )

                IconButton(
                    onClick = {
                        if (messageInput.isNotBlank()) {
                            viewModel.sendMessage(messageInput.trim())
                            messageInput = ""
                        }
                    },
                    modifier = Modifier
                        .padding(start = 6.dp)
                        .size(48.dp)
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Kirim Pesan",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        }
    }

    if (showSaveContactDialog) {
        AlertDialog(
            onDismissRequest = { showSaveContactDialog = false },
            shape = RoundedCornerShape(20.dp),
            title = { Text("Simpan Kontak", fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = contactNameInput,
                    onValueChange = { contactNameInput = it },
                    label = { Text("Nama Kontak") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val trimmed = contactNameInput.trim()
                        if (trimmed.isNotBlank()) {
                            val idToSave = uiState.macToNodeId[targetId] ?: targetId
                            viewModel.saveContact(idToSave, trimmed)
                        }
                        showSaveContactDialog = false
                    }
                ) {
                    Text("Simpan")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSaveContactDialog = false }) {
                    Text("Batal")
                }
            }
        )
    }

    if (showDeleteConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirmDialog = false },
            shape = RoundedCornerShape(20.dp),
            title = { Text("Hapus Obrolan?", fontWeight = FontWeight.Bold) },
            text = { Text("Riwayat percakapan dengan $displayName akan dihapus.") },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteConversation(targetId)
                        showDeleteConfirmDialog = false
                        navController.navigateUp()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Hapus")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirmDialog = false }) {
                    Text("Batal")
                }
            }
        )
    }

    selectedMessageForInfo?.let { message ->
        AlertDialog(
            onDismissRequest = { selectedMessageForInfoId = null },
            shape = RoundedCornerShape(20.dp),
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Detail Paket BLE Mesh", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                }
            },
            text = {
                val logDateFormat = SimpleDateFormat("dd/MM/yyyy HH:mm:ss.SSS", Locale.getDefault())
                Column {
                    Text(
                        text = "ID Pesan: ${message.messageId}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    if (message.isFromMe) {
                        val sentTimeMs = if (message.sentTimestamp > 0L) message.sentTimestamp else message.timestamp
                        Text(
                            text = "Waktu Dikirim: ${logDateFormat.format(Date(sentTimeMs))}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        val sentTimeMs = if (message.sentTimestamp > 0L) {
                            message.sentTimestamp
                        } else {
                            (message.timestamp - message.latency).coerceAtLeast(0L)
                        }
                        Text(
                            text = "Waktu Dikirim: ${logDateFormat.format(Date(sentTimeMs))}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Waktu Diterima: ${logDateFormat.format(Date(message.timestamp))}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Pengirim: ${if (message.isFromMe) "Perangkat Saya" else message.senderId}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Nilai TTL Awal = ${message.initialTtl}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (!message.isFromMe) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Nilai TTL Akhir = ${message.finalTtl}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (!message.isFromMe) {
                        Spacer(modifier = Modifier.height(4.dp))
                        val isCompliant = message.latency < 500
                        Text(
                            text = "Latensi Transmisi: ${message.latency} ms (${if (isCompliant) "Memenuhi Standar RFC 5826 <500ms" else "Tinggi"})",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isCompliant) MeshConnectedGreen else MeshSearchingYellow
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { selectedMessageForInfoId = null }) {
                    Text("Tutup", fontWeight = FontWeight.Bold)
                }
            }
        )
    }
}