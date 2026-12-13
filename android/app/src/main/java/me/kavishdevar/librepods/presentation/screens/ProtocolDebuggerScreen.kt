/*
    LibrePods - AirPods liberated from Apple’s ecosystem
    Copyright (C) 2025 LibrePods contributors

    This program is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    any later version.

    This program is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with this program.  If not, see <https://www.gnu.org/licenses/>.
*/

package me.kavishdevar.librepods.presentation.screens

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.kavishdevar.librepods.BuildConfig
import me.kavishdevar.librepods.R
import me.kavishdevar.librepods.presentation.theme.DesignSystem
import me.kavishdevar.librepods.presentation.theme.LocalDesignSystem
import me.kavishdevar.librepods.presentation.theme.LocalLiquidGlassEnabled
import me.kavishdevar.librepods.presentation.theme.liquidGlassSurface
import me.kavishdevar.librepods.protocol.BluetoothPermissionHelper
import me.kavishdevar.librepods.protocol.EarbudState
import me.kavishdevar.librepods.protocol.GattCharacteristicInfo
import me.kavishdevar.librepods.protocol.GattServiceInfo
import me.kavishdevar.librepods.protocol.GenericGattProfileStore
import me.kavishdevar.librepods.protocol.NearbyBleDevice
import me.kavishdevar.librepods.protocol.ProtocolDebugBus
import me.kavishdevar.librepods.protocol.backends.GenericGattBackend
import me.kavishdevar.librepods.services.ServiceManager
import me.kavishdevar.librepods.utils.XposedState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private val DEBUGGER_CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("MissingPermission")
@Composable
fun ProtocolDebuggerScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()
    val sharedPrefs = remember { context.getSharedPreferences("settings", Context.MODE_PRIVATE) }

    val service = ServiceManager.getService()
    val fallbackStateFlow = remember { MutableStateFlow(EarbudState()) }
    val activeStateFlow = service?.protocolManager?.activeState ?: fallbackStateFlow
    val activeState by activeStateFlow.collectAsState()
    val bleFrames by ProtocolDebugBus.bleFrames.collectAsState()
    val sdpUuids by ProtocolDebugBus.sdpUuids.collectAsState()
    val gattServices by ProtocolDebugBus.gattServices.collectAsState()
    val nearbyBleDevices by ProtocolDebugBus.nearbyBleDevices.collectAsState()
    val logs by ProtocolDebugBus.logs.collectAsState()
    val capturePaused by ProtocolDebugBus.capturePaused.collectAsState()

    val btAdapter = remember {
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
    }
    var bondedDevices by remember {
        mutableStateOf(BluetoothPermissionHelper.safeBondedDevices(context, btAdapter).toList())
    }
    var selectedDevice by remember {
        mutableStateOf<BluetoothDevice?>(
            service?.device ?: bondedDevices.firstOrNull {
                val n = BluetoothPermissionHelper.safeDeviceName(context, it).orEmpty()
                n.contains("pod", ignoreCase = true) || n.contains("bud", ignoreCase = true)
            } ?: bondedDevices.firstOrNull()
        )
    }

    var debugGatt by remember { mutableStateOf<BluetoothGatt?>(null) }
    var isScanningGatt by remember { mutableStateOf(false) }
    var isScanningAllBle by remember { mutableStateOf(false) }
    var activeBleScanCallback by remember { mutableStateOf<ScanCallback?>(null) }
    var selectedGattChar by remember { mutableStateOf<GattCharacteristicInfo?>(null) }
    var hexInput by remember { mutableStateOf("05 5A 03 00 D6 0C 00") }
    var showJsonDialog by remember { mutableStateOf(false) }
    var jsonProfileDraft by remember {
        mutableStateOf(
            sharedPrefs.getString(
                GenericGattProfileStore.PREF_CUSTOM_PROFILE_JSON,
                """
                {
                  "profileName": "Custom Rep Profile",
                  "chipVendor": "Huilian / JL / Bluetrum",
                  "serviceUuid": "0000ae00-0000-1000-8000-00805f9b34fb",
                  "writeCharUuid": "0000ae01-0000-1000-8000-00805f9b34fb",
                  "notifyCharUuid": "0000ae02-0000-1000-8000-00805f9b34fb",
                  "commands": {
                    "ancOn": "AA 01 01",
                    "ancOff": "AA 01 00",
                    "transparency": "AA 01 02",
                    "readBattery": "AA 02 00"
                  }
                }
                """.trimIndent()
            ) ?: ""
        )
    }

    LaunchedEffect(Unit) {
        service?.protocolManager?.startPassiveFallback()
    }

    DisposableEffect(Unit) {
        onDispose {
            try {
                activeBleScanCallback?.let { cb ->
                    btAdapter?.bluetoothLeScanner?.stopScan(cb)
                }
            } catch (_: Exception) {
            }
            activeBleScanCallback = null
            try {
                debugGatt?.disconnect()
                debugGatt?.close()
            } catch (_: Exception) {
            }
            debugGatt = null
        }
    }

    fun startAllBleDiscovery() {
        if (!BluetoothPermissionHelper.hasScanPermission(context)) {
            Toast.makeText(context, "BLUETOOTH_SCAN permission required", Toast.LENGTH_SHORT).show()
            return
        }
        val scanner = btAdapter?.bluetoothLeScanner
        if (scanner == null) {
            Toast.makeText(context, "BLE scanner unavailable", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            activeBleScanCallback?.let { scanner.stopScan(it) }
        } catch (_: Exception) {
        }

        ProtocolDebugBus.clearNearbyBleDevices()
        isScanningAllBle = true
        ProtocolDebugBus.log("INFO", "BLE-Scan", "Scanning all nearby BLE devices for 5s...")

        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val rec = result.scanRecord
                val addr = result.device?.address ?: return
                val name = rec?.deviceName ?: BluetoothPermissionHelper.safeDeviceName(context, result.device)
                val svcs = rec?.serviceUuids?.map { it.uuid.toString() }.orEmpty()
                val mfgIds = mutableListOf<Int>()
                val sparse = rec?.manufacturerSpecificData
                if (sparse != null) {
                    for (i in 0 until sparse.size()) {
                        mfgIds.add(sparse.keyAt(i))
                    }
                }
                ProtocolDebugBus.recordNearbyBleDevice(
                    NearbyBleDevice(
                        address = addr,
                        name = name,
                        rssi = result.rssi,
                        connectable = result.isConnectable,
                        serviceUuids = svcs,
                        manufacturerIds = mfgIds
                    )
                )
            }

            override fun onScanFailed(errorCode: Int) {
                isScanningAllBle = false
                ProtocolDebugBus.log("ERR", "BLE-Scan", "All-BLE scan failed (code=$errorCode)")
            }
        }
        activeBleScanCallback = cb

        try {
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build()
            scanner.startScan(null, settings, cb)
            scope.launch {
                delay(5000L)
                try {
                    scanner.stopScan(cb)
                } catch (_: Exception) {
                }
                if (activeBleScanCallback === cb) {
                    activeBleScanCallback = null
                }
                isScanningAllBle = false
                ProtocolDebugBus.log(
                    "INFO",
                    "BLE-Scan",
                    "Finished 5s BLE scan (${ProtocolDebugBus.nearbyBleDevices.value.size} device(s) found)"
                )
            }
        } catch (e: Exception) {
            isScanningAllBle = false
            ProtocolDebugBus.log("ERR", "BLE-Scan", "Failed starting BLE scan: ${e.message}")
        }
    }

    fun inspectGattForDevice(device: BluetoothDevice, transport: Int = BluetoothDevice.TRANSPORT_LE, allowAutoRetry: Boolean = true) {
        if (!BluetoothPermissionHelper.hasConnectPermission(context)) {
            Toast.makeText(context, "BLUETOOTH_CONNECT permission required", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            debugGatt?.disconnect()
            debugGatt?.close()
        } catch (_: Exception) {
        }
        isScanningGatt = true
        val transportLabel = if (transport == BluetoothDevice.TRANSPORT_LE) "LE" else "AUTO"
        ProtocolDebugBus.log("INFO", "GATT-Debug", "Connecting GATT ($transportLabel) to ${device.address}...")

        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    ProtocolDebugBus.log("INFO", "GATT-Debug", "Connected ($transportLabel) to ${device.address}; discovering services...")
                    try {
                        gatt.discoverServices()
                    } catch (e: SecurityException) {
                        isScanningGatt = false
                        ProtocolDebugBus.log("ERR", "GATT-Debug", "SecurityException: ${e.message}")
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    ProtocolDebugBus.log("INFO", "GATT-Debug", "Disconnected ($transportLabel) from ${device.address} (status=$status)")
                    if (allowAutoRetry && transport == BluetoothDevice.TRANSPORT_LE && (status == 147 || status == 133)) {
                        try {
                            gatt.close()
                        } catch (_: Exception) {
                        }
                        ProtocolDebugBus.log("INFO", "GATT-Debug", "Retrying GATT with TRANSPORT_AUTO...")
                        inspectGattForDevice(device, transport = BluetoothDevice.TRANSPORT_AUTO, allowAutoRetry = false)
                    } else {
                        isScanningGatt = false
                    }
                }
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                isScanningGatt = false
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    ProtocolDebugBus.log("ERR", "GATT-Debug", "Service discovery failed (status=$status)")
                    return
                }
                val infos = gatt.services.map { svc ->
                    GattServiceInfo(
                        uuid = svc.uuid.toString(),
                        characteristics = svc.characteristics.map { ch ->
                            val props = ch.properties
                            GattCharacteristicInfo(
                                serviceUuid = svc.uuid.toString(),
                                uuid = ch.uuid.toString(),
                                properties = GenericGattBackend.describeProperties(props),
                                canRead = (props and BluetoothGattCharacteristic.PROPERTY_READ) != 0,
                                canWrite = (props and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0,
                                canNotify = (props and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE)) != 0
                            )
                        }
                    )
                }
                ProtocolDebugBus.updateGattServices(infos)
                ProtocolDebugBus.log("INFO", "GATT-Debug", "Discovered ${infos.size} GATT service(s) on ${device.address}")
            }

            override fun onCharacteristicRead(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray,
                status: Int
            ) {
                ProtocolDebugBus.log(
                    "READ",
                    characteristic.uuid.toString().take(8),
                    "status=$status HEX=${ProtocolDebugBus.formatBytesHex(value)}"
                )
            }

            @Suppress("DEPRECATION")
            override fun onCharacteristicRead(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int
            ) {
                val value = characteristic.value ?: ByteArray(0)
                ProtocolDebugBus.log(
                    "READ",
                    characteristic.uuid.toString().take(8),
                    "status=$status HEX=${ProtocolDebugBus.formatBytesHex(value)}"
                )
            }

            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray
            ) {
                ProtocolDebugBus.log(
                    "NOTIFY",
                    characteristic.uuid.toString().take(8),
                    "HEX=${ProtocolDebugBus.formatBytesHex(value)}"
                )
            }

            @Suppress("DEPRECATION")
            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic
            ) {
                val value = characteristic.value ?: ByteArray(0)
                ProtocolDebugBus.log(
                    "NOTIFY",
                    characteristic.uuid.toString().take(8),
                    "HEX=${ProtocolDebugBus.formatBytesHex(value)}"
                )
            }

            override fun onCharacteristicWrite(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int
            ) {
                ProtocolDebugBus.log(
                    "WRITE-ACK",
                    characteristic.uuid.toString().take(8),
                    "status=$status"
                )
            }
        }

        try {
            debugGatt = device.connectGatt(context, false, callback, transport)
        } catch (e: SecurityException) {
            isScanningGatt = false
            Toast.makeText(context, "Bluetooth permission denied: ${e.message}", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            isScanningGatt = false
            Toast.makeText(context, "GATT connect error: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    fun scanSelectedDeviceSdpAndGatt() {
        val device = selectedDevice
        if (device == null) {
            Toast.makeText(context, "Select a bonded Bluetooth device first", Toast.LENGTH_SHORT).show()
            return
        }
        if (!BluetoothPermissionHelper.hasConnectPermission(context)) {
            Toast.makeText(context, "BLUETOOTH_CONNECT permission required", Toast.LENGTH_SHORT).show()
            return
        }

        // 1. Classic SDP UUIDs
        BluetoothPermissionHelper.safeFetchUuidsWithSdp(context, device)
        val discoveredSdp = BluetoothPermissionHelper.safeDeviceUuids(context, device).map { it.uuid.toString() }
        ProtocolDebugBus.updateSdpUuids(discoveredSdp)
        ProtocolDebugBus.log(
            "INFO",
            "Debugger",
            "Scanned ${discoveredSdp.size} Classic SDP UUID(s) on ${device.address}"
        )

        // 2. BLE GATT Services & Characteristics (with TRANSPORT_AUTO fallback)
        inspectGattForDevice(device, transport = BluetoothDevice.TRANSPORT_LE, allowAutoRetry = true)
    }

    fun readGattCharacteristic(info: GattCharacteristicInfo) {
        val gatt = debugGatt ?: return
        if (!BluetoothPermissionHelper.hasConnectPermission(context)) return
        try {
            val ch = gatt.getService(UUID.fromString(info.serviceUuid))
                ?.getCharacteristic(UUID.fromString(info.uuid)) ?: return
            gatt.readCharacteristic(ch)
            ProtocolDebugBus.log("INFO", "GATT-Debug", "Requested READ on ${info.uuid}")
        } catch (e: Exception) {
            ProtocolDebugBus.log("ERR", "GATT-Debug", "Read failed: ${e.message}")
        }
    }

    fun enableGattNotify(info: GattCharacteristicInfo) {
        val gatt = debugGatt ?: return
        if (!BluetoothPermissionHelper.hasConnectPermission(context)) return
        try {
            val ch = gatt.getService(UUID.fromString(info.serviceUuid))
                ?.getCharacteristic(UUID.fromString(info.uuid)) ?: return
            gatt.setCharacteristicNotification(ch, true)
            val cccd = ch.getDescriptor(DEBUGGER_CCCD_UUID)
            if (cccd != null) {
                val enableVal = if ((ch.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0) {
                    BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                } else {
                    BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    gatt.writeDescriptor(cccd, enableVal)
                } else {
                    @Suppress("DEPRECATION")
                    cccd.value = enableVal
                    @Suppress("DEPRECATION")
                    gatt.writeDescriptor(cccd)
                }
            }
            ProtocolDebugBus.log("INFO", "GATT-Debug", "Enabled NOTIFY on ${info.uuid}")
        } catch (e: Exception) {
            ProtocolDebugBus.log("ERR", "GATT-Debug", "Notify subscribe failed: ${e.message}")
        }
    }

    fun sendRawHex() {
        val bytes = ProtocolDebugBus.parseHexString(hexInput)
        if (bytes == null) {
            Toast.makeText(context, "Invalid hex string (even number of hex digits required)", Toast.LENGTH_SHORT).show()
            return
        }
        val targetChar = selectedGattChar
        val gatt = debugGatt
        if (targetChar != null && gatt != null) {
            if (!BluetoothPermissionHelper.hasConnectPermission(context)) {
                Toast.makeText(context, "BLUETOOTH_CONNECT permission required", Toast.LENGTH_SHORT).show()
                return
            }
            try {
                val ch = gatt.getService(UUID.fromString(targetChar.serviceUuid))
                    ?.getCharacteristic(UUID.fromString(targetChar.uuid))
                if (ch == null) {
                    Toast.makeText(context, "Characteristic not found; rescan GATT", Toast.LENGTH_SHORT).show()
                    return
                }
                val writeType = if ((ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
                    BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                } else {
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                }
                ProtocolDebugBus.log("TX", "GATT:${targetChar.uuid.take(8)}", ProtocolDebugBus.formatBytesHex(bytes))
                val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    gatt.writeCharacteristic(ch, bytes, writeType) == BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    ch.writeType = writeType
                    @Suppress("DEPRECATION")
                    ch.value = bytes
                    @Suppress("DEPRECATION")
                    gatt.writeCharacteristic(ch)
                }
                if (!ok) {
                    ProtocolDebugBus.log("ERR", "GATT-Debug", "writeCharacteristic returned false")
                }
            } catch (e: Exception) {
                ProtocolDebugBus.log("ERR", "GATT-Debug", "Write error: ${e.message}")
            }
        } else {
            val pm = service?.protocolManager
            if (pm == null) {
                Toast.makeText(context, "Service not running or no GATT target selected", Toast.LENGTH_SHORT).show()
                return
            }
            scope.launch(Dispatchers.IO) {
                val res = pm.sendRawCommand(bytes)
                withContext(Dispatchers.Main) {
                    res.onSuccess { reply ->
                        if (reply.isNotEmpty()) {
                            ProtocolDebugBus.log("RX", "ActiveBackend", ProtocolDebugBus.formatBytesHex(reply))
                        }
                    }.onFailure { err ->
                        ProtocolDebugBus.log("ERR", "ActiveBackend", "Send failed: ${err.message}")
                        Toast.makeText(context, "Send failed: ${err.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    fun copyFullDebugLog() {
        val phoneDetails = buildString {
            appendLine("Phone: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.PRODUCT})")
            appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}, Build ${Build.ID})")
            appendLine("App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) [${BuildConfig.FLAVOR}/${BuildConfig.BUILD_TYPE}]")
            appendLine("Xposed: available=${XposedState.isAvailable}, btScope=${XposedState.bluetoothScopeEnabled}")
        }.trim()

        val report = ProtocolDebugBus.buildFullDebugReport(
            deviceInfo = phoneDetails,
            activeState = activeState,
            targetDeviceName = BluetoothPermissionHelper.safeDeviceName(context, selectedDevice),
            targetDeviceAddress = selectedDevice?.address
        )
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("LibrePods Protocol Debug Log", report))
        Toast.makeText(context, context.getString(R.string.debug_log_copied), Toast.LENGTH_SHORT).show()
    }

    val m3eEnabled = LocalDesignSystem.current == DesignSystem.Material
    val liquidGlass = LocalLiquidGlassEnabled.current
    val cardModifier = if (liquidGlass) {
        Modifier
            .fillMaxWidth()
            .liquidGlassSurface(cornerRadius = 22.dp, blurRadius = 22.dp)
    } else {
        Modifier.fillMaxWidth()
    }
    val cardColors = CardDefaults.cardColors(
        containerColor = if (liquidGlass) Color.Transparent else MaterialTheme.colorScheme.surface
    )
    val topPadding = if (m3eEnabled) 16.dp else WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 84.dp
    val bottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + if (liquidGlass) 104.dp else 24.dp
    val timeFormatter = remember { SimpleDateFormat("HH:mm:ss.SSS", Locale.US) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .verticalScroll(scrollState)
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Spacer(modifier = Modifier.height(topPadding))

        // Top action bar: Copy Full Debug Log + Custom GATT JSON
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = { copyFullDebugLog() },
                modifier = Modifier.weight(1f)
            ) {
                Text(stringResource(R.string.copy_full_debug_log))
            }
            OutlinedButton(
                onClick = { showJsonDialog = true }
            ) {
                Text("GATT JSON")
            }
        }

        // Active Protocol Summary Card
        Card(
            modifier = cardModifier,
            colors = cardColors
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Active Backend: ${activeState.protocolName.ifBlank { "Idle / Disconnected" }}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Status: ${activeState.connectionStatus} | Chip: ${activeState.chipName ?: "Unknown"}",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    text = "Battery: L=${activeState.leftBattery ?: "-"}% R=${activeState.rightBattery ?: "-"}% Case=${activeState.caseBattery ?: "-"}% | ANC=${activeState.ancMode}",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    text = "Capabilities: ${activeState.capabilities.joinToString(", ") { it.name }.ifBlank { "None" }}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Section 1: Live BLE 0x004C Monitor
        Card(
            modifier = cardModifier,
            colors = cardColors
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Live BLE 0x004C Frames (${bleFrames.size})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        TextButton(onClick = { ProtocolDebugBus.setCapturePaused(!capturePaused) }) {
                            Text(if (capturePaused) "Resume" else "Pause", maxLines = 1, softWrap = false)
                        }
                        TextButton(onClick = { ProtocolDebugBus.clearBleFrames() }) {
                            Text("Clear", maxLines = 1, softWrap = false)
                        }
                    }
                }
                if (bleFrames.isEmpty()) {
                    Text(
                        text = "Listening for Apple Manufacturer Data (0x004C)... Open your earbud case nearby.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    bleFrames.take(8).forEachIndexed { idx, frame ->
                        if (idx > 0) HorizontalDivider()
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "${frame.deviceName ?: "Unknown"} [${frame.address}]  ${frame.rssi} dBm",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = frame.rawHex,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.primary
                            )
                            if (frame.parsedSummary.isNotBlank()) {
                                Text(
                                    text = frame.parsedSummary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }

        // Section 2: Device Inspector (Classic SDP + BLE GATT)
        Card(
            modifier = cardModifier,
            colors = cardColors
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "SDP & BLE GATT Inspector",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = {
                        bondedDevices = BluetoothPermissionHelper.safeBondedDevices(context, btAdapter).toList()
                    }) {
                        Text("Refresh", maxLines = 1, softWrap = false)
                    }
                }

                if (bondedDevices.isEmpty()) {
                    Text(
                        text = "No paired Bluetooth devices found (check BLUETOOTH_CONNECT permission).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        bondedDevices.forEach { dev ->
                            val label = BluetoothPermissionHelper.safeDeviceName(context, dev) ?: dev.address
                            FilterChip(
                                selected = selectedDevice?.address == dev.address,
                                onClick = { selectedDevice = dev },
                                label = { Text(label) }
                            )
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { scanSelectedDeviceSdpAndGatt() },
                        enabled = selectedDevice != null && !isScanningGatt,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = if (isScanningGatt) "Scanning..." else "Scan SDP/GATT",
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            val target = selectedDevice ?: return@OutlinedButton
                            scope.launch(Dispatchers.IO) {
                                service?.protocolManager?.connect(target)
                            }
                        },
                        enabled = selectedDevice != null && service != null
                    ) {
                        Text("Reconnect", maxLines = 1, softWrap = false)
                    }
                }

                OutlinedButton(
                    onClick = { startAllBleDiscovery() },
                    enabled = !isScanningAllBle,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (isScanningAllBle) "Scanning All Nearby BLE (5s)..." else "Scan All Nearby BLE Devices (Find Hidden GATT)",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (nearbyBleDevices.isNotEmpty()) {
                    HorizontalDivider()
                    Text(
                        text = "Nearby BLE Devices (${nearbyBleDevices.size}) — tap to probe GATT:",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    nearbyBleDevices.take(10).forEach { dev ->
                        val mfg = dev.manufacturerIds.joinToString(",") { "0x%04X".format(it) }
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    val remote = try {
                                        btAdapter?.getRemoteDevice(dev.address)
                                    } catch (_: Exception) {
                                        null
                                    }
                                    if (remote != null) {
                                        inspectGattForDevice(remote, transport = BluetoothDevice.TRANSPORT_LE, allowAutoRetry = true)
                                    }
                                }
                        ) {
                            Column(modifier = Modifier.padding(8.dp)) {
                                Text(
                                    text = "${dev.name ?: "Unnamed"} [${dev.address}]  ${dev.rssi} dBm",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "Connectable=${dev.connectable}" +
                                        (if (mfg.isNotEmpty()) " | Mfg=$mfg" else "") +
                                        (if (dev.serviceUuids.isNotEmpty()) " | Svcs=${dev.serviceUuids.joinToString(",")}" else ""),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                if (sdpUuids.isNotEmpty()) {
                    Text(
                        text = "Classic SDP UUIDs (${sdpUuids.size}):",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    sdpUuids.forEach { uuid ->
                        Text(
                            text = "• $uuid",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp
                        )
                    }
                }

                if (gattServices.isNotEmpty()) {
                    HorizontalDivider()
                    Text(
                        text = "BLE GATT Services (${gattServices.size}) — tap a characteristic to target:",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    gattServices.forEach { svc ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "SVC: ${svc.uuid}",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                svc.characteristics.forEach { ch ->
                                    val isSelected = selectedGattChar?.uuid == ch.uuid &&
                                        selectedGattChar?.serviceUuid == ch.serviceUuid
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(
                                                if (isSelected) MaterialTheme.colorScheme.primaryContainer
                                                else MaterialTheme.colorScheme.surface,
                                                RoundedCornerShape(8.dp)
                                            )
                                            .clickable { selectedGattChar = ch }
                                            .padding(horizontal = 8.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = ch.uuid,
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 10.sp
                                            )
                                            Text(
                                                text = ch.properties.joinToString(" | ").ifBlank { "NONE" },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                        if (ch.canRead) {
                                            TextButton(onClick = { readGattCharacteristic(ch) }) {
                                                Text("Read", fontSize = 11.sp)
                                            }
                                        }
                                        if (ch.canNotify) {
                                            TextButton(onClick = { enableGattNotify(ch) }) {
                                                Text("Notify", fontSize = 11.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Section 3: Hex Command Tester & TX/RX Log
        Card(
            modifier = cardModifier,
            colors = cardColors
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Raw Hex Command Tester",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (selectedGattChar != null) {
                            "Target: GATT ${selectedGattChar!!.uuid.take(8)}..."
                        } else {
                            "Target: Active Backend (${activeState.protocolName.ifBlank { "None" }})"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (selectedGattChar != null) {
                        TextButton(onClick = { selectedGattChar = null }) {
                            Text("Use Backend")
                        }
                    }
                }

                // Quick preset hex packets
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(onClick = { hexInput = "05 5A 03 00 D6 0C 00" }) {
                        Text("RACE Batt", fontSize = 11.sp)
                    }
                    OutlinedButton(onClick = { hexInput = "05 5A 02 00 08 1E" }) {
                        Text("RACE FW", fontSize = 11.sp)
                    }
                    OutlinedButton(onClick = { hexInput = "05 5A 05 00 00 12 0A 01 01" }) {
                        Text("RACE ANC", fontSize = 11.sp)
                    }
                    OutlinedButton(onClick = { hexInput = "00 00 04 00 01 00 02 00 00 00 00 00 00 00 00 00" }) {
                        Text("AAP Hello", fontSize = 11.sp)
                    }
                }

                OutlinedTextField(
                    value = hexInput,
                    onValueChange = { hexInput = it },
                    label = { Text("Hex Payload (e.g. 05 5A 03 00 D6 0C 00)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { sendRawHex() },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Send Hex Command")
                    }
                    OutlinedButton(onClick = { ProtocolDebugBus.clearLogs() }) {
                        Text("Clear Log")
                    }
                }

                HorizontalDivider()

                Text(
                    text = "TX / RX & Event Log (${logs.size})",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(10.dp))
                        .padding(8.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (logs.isEmpty()) {
                            Text(
                                text = "(no protocol traffic logged yet)",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            logs.take(30).forEach { entry ->
                                Text(
                                    text = "${timeFormatter.format(Date(entry.timestampMs))} [${entry.direction}] (${entry.source}) ${entry.message}",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(bottomPadding))
    }

    if (showJsonDialog) {
        AlertDialog(
            onDismissRequest = { showJsonDialog = false },
            title = { Text("Custom Generic GATT Profile (JSON)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Define serviceUuid, writeCharUuid, notifyCharUuid, and hex commands (ancOn, ancOff, transparency, readBattery).",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = jsonProfileDraft,
                        onValueChange = { jsonProfileDraft = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp),
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val res = GenericGattProfileStore.saveCustomProfileJson(sharedPrefs, jsonProfileDraft)
                        res.onSuccess { profile ->
                            Toast.makeText(context, "Saved profile: ${profile.profileName}", Toast.LENGTH_SHORT).show()
                            showJsonDialog = false
                        }.onFailure { err ->
                            Toast.makeText(context, "Invalid JSON: ${err.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = {
                            GenericGattProfileStore.clearCustomProfile(sharedPrefs)
                            Toast.makeText(context, "Cleared custom profile", Toast.LENGTH_SHORT).show()
                            showJsonDialog = false
                        }
                    ) {
                        Text("Reset")
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    TextButton(onClick = { showJsonDialog = false }) {
                        Text("Cancel")
                    }
                }
            }
        )
    }
}
