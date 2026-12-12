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

package me.kavishdevar.librepods.protocol.backends

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import android.util.Log
import android.view.KeyEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import me.kavishdevar.librepods.protocol.AncMode
import me.kavishdevar.librepods.protocol.BackendIds
import me.kavishdevar.librepods.protocol.BleCaptureFrame
import me.kavishdevar.librepods.protocol.BluetoothPermissionHelper
import me.kavishdevar.librepods.protocol.ConnectionStatus
import me.kavishdevar.librepods.protocol.DeviceCapability
import me.kavishdevar.librepods.protocol.EarbudBackend
import me.kavishdevar.librepods.protocol.EarbudState
import me.kavishdevar.librepods.protocol.ProbeResult
import me.kavishdevar.librepods.protocol.ProtocolDebugBus
import me.kavishdevar.librepods.protocol.parsers.BleContinuityParser
import me.kavishdevar.librepods.utils.MediaController

/**
 * Universal Non-Root BLE Continuity backend.
 * Scans Apple Manufacturer Specific Data (0x004C) Proximity Pairing broadcasts (Type 0x07)
 * without requiring Root, Xposed, L2CAP sockets, or IRK keys.
 */
class BleContinuityFallbackBackend(
    private val context: Context,
    private val sharedPreferences: SharedPreferences
) : EarbudBackend {

    companion object {
        private const val TAG = "BleContinuityBackend"
        private const val STALE_TIMEOUT_MS = 120_000L
        private const val STALE_CHECK_INTERVAL_MS = 10_000L
        private const val MIN_RSSI_DBM = -88
    }

    override val id: String = BackendIds.BLE_CONTINUITY
    override val displayName: String = "BLE Continuity"
    override val capabilities: Set<DeviceCapability> = setOf(
        DeviceCapability.BATTERY_READ,
        DeviceCapability.EAR_DETECTION
    )

    private val _state = MutableStateFlow(
        EarbudState(
            protocolName = displayName,
            backendId = id,
            capabilities = emptySet()
        )
    )
    override val state: StateFlow<EarbudState> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var scanner: BluetoothLeScanner? = null
    private var scanCallback: ScanCallback? = null
    private var staleCheckJob: Job? = null
    private var isScanning = false
    private var isScreenInteractive = true
    private var targetDeviceName: String? = null
    private var targetClassicAddress: String? = null
    private var lastFrameAtMs: Long = 0L
    private var lastTrackedBleAddress: String? = null
    private var lastTrackedRssi: Int = Int.MIN_VALUE
    private var prevLeftInEar: Boolean? = null
    private var prevRightInEar: Boolean? = null
    private var screenReceiverRegistered = false

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    isScreenInteractive = false
                    if (isScanning) {
                        restartScanWithPowerMode(lowPower = true)
                    }
                }
                Intent.ACTION_SCREEN_ON -> {
                    isScreenInteractive = true
                    if (isScanning) {
                        restartScanWithPowerMode(lowPower = false)
                    }
                }
            }
        }
    }

    override suspend fun probe(device: BluetoothDevice): ProbeResult {
        if (!BluetoothPermissionHelper.hasScanPermission(context)) {
            return ProbeResult.Unsupported("BLUETOOTH_SCAN / Location permission not granted")
        }
        return ProbeResult.Supported(
            confidence = 30,
            reason = "Universal Non-Root BLE Continuity fallback always available"
        )
    }

    override suspend fun connect(device: BluetoothDevice): Result<Unit> {
        if (!BluetoothPermissionHelper.hasScanPermission(context)) {
            return Result.failure(SecurityException("BLUETOOTH_SCAN permission required"))
        }
        targetClassicAddress = device.address
        targetDeviceName = BluetoothPermissionHelper.safeDeviceName(context, device) ?: "Earbuds"
        startScanningInternal()
        _state.update { current ->
            current.copy(
                connectionStatus = ConnectionStatus.FALLBACK_ACTIVE,
                protocolName = displayName,
                backendId = id,
                deviceName = targetDeviceName ?: current.deviceName,
                deviceAddress = targetClassicAddress ?: current.deviceAddress,
                capabilities = capabilities
            )
        }
        ProtocolDebugBus.log("INFO", displayName, "Fallback active for $targetDeviceName ($targetClassicAddress)")
        return Result.success(Unit)
    }

    override suspend fun startPassiveMonitoring() {
        if (!BluetoothPermissionHelper.hasScanPermission(context)) {
            Log.d(TAG, "Skipping passive BLE scan: missing scan permission")
            return
        }
        startScanningInternal()
    }

    override suspend fun stopPassiveMonitoring() {
        stopScanningInternal()
    }

    override suspend fun disconnect() {
        targetClassicAddress = null
        targetDeviceName = null
        prevLeftInEar = null
        prevRightInEar = null
        _state.update {
            EarbudState(
                protocolName = displayName,
                backendId = id,
                connectionStatus = ConnectionStatus.DISCONNECTED,
                capabilities = emptySet()
            )
        }
        // Switch back to low-power passive scan rather than killing monitoring if screen is on,
        // or stop cleanly if desired.
        if (isScanning) {
            restartScanWithPowerMode(lowPower = true)
        }
    }

    override suspend fun setAncMode(mode: AncMode): Result<Unit> {
        return Result.failure(
            UnsupportedOperationException("BLE Continuity is broadcast-only and cannot change ANC mode")
        )
    }

    override suspend fun sendRawCommand(payload: ByteArray): Result<ByteArray> {
        return Result.failure(
            UnsupportedOperationException("BLE Continuity is receive-only (no TX channel)")
        )
    }

    @SuppressLint("MissingPermission")
    private fun startScanningInternal() {
        if (isScanning) return
        if (!BluetoothPermissionHelper.hasScanPermission(context)) return

        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return
        val adapter = btManager.adapter ?: return
        if (!adapter.isEnabled) return

        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        isScreenInteractive = powerManager?.isInteractive ?: true

        registerScreenReceiver()
        beginBleScan(adapter, lowPower = !isScreenInteractive)
        startStaleMonitor()
    }

    @SuppressLint("MissingPermission")
    private fun beginBleScan(adapter: android.bluetooth.BluetoothAdapter, lowPower: Boolean) {
        try {
            val leScanner = adapter.bluetoothLeScanner ?: return
            scanner = leScanner

            val scanMode = if (lowPower) {
                ScanSettings.SCAN_MODE_LOW_POWER
            } else {
                ScanSettings.SCAN_MODE_BALANCED
            }

            val settings = ScanSettings.Builder()
                .setScanMode(scanMode)
                .setReportDelay(0L)
                .build()

            // Filter only by Apple Manufacturer ID (0x004C) without strict length mask so all Rep chips match
            val filter = ScanFilter.Builder()
                .setManufacturerData(BleContinuityParser.APPLE_MANUFACTURER_ID, ByteArray(0))
                .build()

            val callback = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    handleScanResult(result)
                }

                override fun onBatchScanResults(results: List<ScanResult>) {
                    results.forEach { handleScanResult(it) }
                }

                override fun onScanFailed(errorCode: Int) {
                    Log.e(TAG, "BLE scan failed with errorCode=$errorCode")
                    ProtocolDebugBus.log("ERR", displayName, "BLE scan failed (code=$errorCode)")
                    isScanning = false
                }
            }

            scanCallback = callback
            leScanner.startScan(listOf(filter), settings, callback)
            isScanning = true
            ProtocolDebugBus.log(
                "INFO",
                displayName,
                "BLE Continuity scan started (mode=${if (lowPower) "LOW_POWER" else "BALANCED"})"
            )
        } catch (e: SecurityException) {
            Log.e(TAG, "SecurityException starting BLE Continuity scan: ${e.message}")
            isScanning = false
        } catch (e: Exception) {
            Log.e(TAG, "Error starting BLE Continuity scan: ${e.message}")
            isScanning = false
        }
    }

    @SuppressLint("MissingPermission")
    private fun restartScanWithPowerMode(lowPower: Boolean) {
        if (!BluetoothPermissionHelper.hasScanPermission(context)) return
        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return
        val adapter = btManager.adapter ?: return
        if (!adapter.isEnabled) return

        try {
            scanCallback?.let { scanner?.stopScan(it) }
        } catch (_: Exception) {
        }
        scanCallback = null
        isScanning = false
        beginBleScan(adapter, lowPower = lowPower)
    }

    @SuppressLint("MissingPermission")
    private fun stopScanningInternal() {
        staleCheckJob?.cancel()
        staleCheckJob = null
        try {
            scanCallback?.let { scanner?.stopScan(it) }
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping BLE Continuity scan: ${e.message}")
        }
        scanCallback = null
        isScanning = false
        unregisterScreenReceiver()
    }

    private fun handleScanResult(result: ScanResult) {
        try {
            val scanRecord = result.scanRecord ?: return
            val data = scanRecord.getManufacturerSpecificData(BleContinuityParser.APPLE_MANUFACTURER_ID)
                ?: return
            val address = result.device?.address ?: return
            val rssi = result.rssi
            val advName = try {
                scanRecord.deviceName ?: BluetoothPermissionHelper.safeDeviceName(context, result.device)
            } catch (_: Exception) {
                null
            }

            val parsed = BleContinuityParser.parse(data)
            val hex = ProtocolDebugBus.formatBytesHex(data)
            val isUnpairedSetupBeacon = data.size >= 3 &&
                (data[0].toInt() and 0xFF) == BleContinuityParser.PROXIMITY_PAIRING_TYPE &&
                (data[2].toInt() and 0xFF) == 0x00
            val summary = when {
                parsed != null -> {
                    val modeTag = if (parsed.isExactBattery) "[1% Exact] " else ""
                    val lChg = if (parsed.leftCharging) "⚡" else ""
                    val rChg = if (parsed.rightCharging) "⚡" else ""
                    val cChg = if (parsed.caseCharging) "⚡" else ""
                    "$modeTag${parsed.modelName} | L:${parsed.leftBattery ?: "-"}%$lChg R:${parsed.rightBattery ?: "-"}%$rChg C:${parsed.caseBattery ?: "-"}%$cChg | Lid:${if (parsed.lidOpen) "Open" else "Closed"}"
                }
                isUnpairedSetupBeacon ->
                    "Pairing/Setup Beacon (no valid battery)"
                else ->
                    "Type=0x%02X len=%d".format(data.firstOrNull()?.toInt()?.and(0xFF) ?: 0, data.size)
            }

            ProtocolDebugBus.recordBleFrame(
                BleCaptureFrame(
                    address = address,
                    deviceName = advName ?: parsed?.modelName,
                    rssi = rssi,
                    manufacturerId = BleContinuityParser.APPLE_MANUFACTURER_ID,
                    rawHex = hex,
                    parsedSummary = summary
                )
            )

            if (parsed == null) return
            if (rssi < MIN_RSSI_DBM) return

            // Prefer strongest/closest AirPods advertisement or the same tracked RPA
            val now = System.currentTimeMillis()
            val trackedExpired = now - lastFrameAtMs > 6_000L
            if (!trackedExpired &&
                lastTrackedBleAddress != null &&
                lastTrackedBleAddress != address &&
                rssi < lastTrackedRssi + 6
            ) {
                return
            }

            lastTrackedBleAddress = address
            lastTrackedRssi = rssi
            lastFrameAtMs = now

            handleInEarMediaAutomation(parsed.leftInEar, parsed.rightInEar)

            _state.update { current ->
                current.copy(
                    leftBattery = parsed.leftBattery ?: current.leftBattery,
                    rightBattery = parsed.rightBattery ?: current.rightBattery,
                    caseBattery = parsed.caseBattery ?: current.caseBattery,
                    leftCharging = parsed.leftCharging,
                    rightCharging = parsed.rightCharging,
                    caseCharging = parsed.caseCharging,
                    lidOpen = parsed.lidOpen,
                    leftInEar = parsed.leftInEar,
                    rightInEar = parsed.rightInEar,
                    connectionStatus = ConnectionStatus.FALLBACK_ACTIVE,
                    protocolName = displayName,
                    backendId = id,
                    deviceName = targetDeviceName ?: advName ?: parsed.modelName,
                    deviceAddress = targetClassicAddress ?: address,
                    chipName = parsed.chipHint ?: current.chipName ?: "BLE Continuity (${parsed.modelName})",
                    capabilities = capabilities
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error handling BLE Continuity result: ${e.message}")
        }
    }

    private fun handleInEarMediaAutomation(leftInEar: Boolean, rightInEar: Boolean) {
        val earDetectionEnabled = sharedPreferences.getBoolean("automatic_ear_detection", true)
        val oldLeft = prevLeftInEar
        val oldRight = prevRightInEar
        prevLeftInEar = leftInEar
        prevRightInEar = rightInEar

        if (!earDetectionEnabled || oldLeft == null || oldRight == null) return

        val wasAnyInEar = oldLeft || oldRight
        val isAnyInEar = leftInEar || rightInEar
        val wasBothInEar = oldLeft && oldRight
        val isBothInEar = leftInEar && rightInEar

        try {
            when {
                wasAnyInEar && !isAnyInEar -> {
                    dispatchMediaPause()
                    ProtocolDebugBus.log("INFO", displayName, "Both buds removed -> Media Pause")
                }
                wasBothInEar && !isBothInEar -> {
                    dispatchMediaPause()
                    ProtocolDebugBus.log("INFO", displayName, "One bud removed -> Media Pause")
                }
                !wasAnyInEar && isAnyInEar -> {
                    dispatchMediaPlay()
                    ProtocolDebugBus.log("INFO", displayName, "Bud placed in ear -> Media Play")
                }
                !wasBothInEar && isBothInEar -> {
                    dispatchMediaPlay()
                    ProtocolDebugBus.log("INFO", displayName, "Both buds in ear -> Media Play")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error triggering media key event from BLE ear detection: ${e.message}")
        }
    }

    private fun dispatchMediaPause() {
        try {
            MediaController.sendPause(force = false)
        } catch (_: Exception) {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (am.isMusicActive) {
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
            }
        }
    }

    private fun dispatchMediaPlay() {
        try {
            MediaController.sendPlay(force = false)
        } catch (_: Exception) {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (!am.isMusicActive) {
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY))
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun isAudioDeviceConnectedOverClassic(): Boolean {
        if (!BluetoothPermissionHelper.hasConnectPermission(context)) return false
        return try {
            val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter = btManager?.adapter ?: return false
            adapter.getProfileConnectionState(android.bluetooth.BluetoothProfile.A2DP) ==
                android.bluetooth.BluetoothProfile.STATE_CONNECTED ||
                adapter.getProfileConnectionState(android.bluetooth.BluetoothProfile.HEADSET) ==
                android.bluetooth.BluetoothProfile.STATE_CONNECTED
        } catch (_: Exception) {
            false
        }
    }

    private fun startStaleMonitor() {
        staleCheckJob?.cancel()
        staleCheckJob = scope.launch {
            while (isActive) {
                delay(STALE_CHECK_INTERVAL_MS)
                val now = System.currentTimeMillis()
                if (lastFrameAtMs > 0L &&
                    now - lastFrameAtMs > STALE_TIMEOUT_MS &&
                    targetClassicAddress == null &&
                    !isAudioDeviceConnectedOverClassic()
                ) {
                    if (_state.value.isConnected) {
                        _state.update {
                            it.copy(
                                connectionStatus = ConnectionStatus.DISCONNECTED,
                                lidOpen = false
                            )
                        }
                    }
                }
            }
        }
    }

    private fun registerScreenReceiver() {
        if (screenReceiverRegistered) return
        try {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(screenStateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(screenStateReceiver, filter)
            }
            screenReceiverRegistered = true
        } catch (e: Exception) {
            Log.w(TAG, "Failed registering screen receiver: ${e.message}")
        }
    }

    private fun unregisterScreenReceiver() {
        if (!screenReceiverRegistered) return
        try {
            context.unregisterReceiver(screenStateReceiver)
        } catch (_: Exception) {
        }
        screenReceiverRegistered = false
    }
}
