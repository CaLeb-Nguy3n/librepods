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

package me.kavishdevar.librepods.protocol

import android.bluetooth.BluetoothDevice
import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

class ProtocolManager(
    private val context: Context,
    private val sharedPreferences: SharedPreferences,
    backends: List<EarbudBackend>
) {
    companion object {
        private const val TAG = "ProtocolManager"
        const val PREF_PROTOCOL_MODE = "protocol_mode"
        private const val PROBE_TIMEOUT_MS = 2500L
        private const val CONNECT_TIMEOUT_MS = 10_000L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connectionMutex = Mutex()

    private val orderedBackends: List<EarbudBackend> = backends

    private val _protocolMode = MutableStateFlow(
        ProtocolMode.fromPrefValue(sharedPreferences.getString(PREF_PROTOCOL_MODE, ProtocolMode.AUTO.prefValue))
    )
    val protocolMode: StateFlow<ProtocolMode> = _protocolMode.asStateFlow()

    private val _activeBackend = MutableStateFlow<EarbudBackend?>(null)
    val activeBackend: StateFlow<EarbudBackend?> = _activeBackend.asStateFlow()

    private val _activeState = MutableStateFlow(EarbudState())
    val activeState: StateFlow<EarbudState> = _activeState.asStateFlow()

    private val _lastFallbackReason = MutableStateFlow<String?>(null)
    val lastFallbackReason: StateFlow<String?> = _lastFallbackReason.asStateFlow()

    private var activeStateCollectorJob: Job? = null
    private var passiveCollectorJob: Job? = null
    private var lastTargetDevice: BluetoothDevice? = null

    fun getAvailableBackends(): List<EarbudBackend> = orderedBackends

    fun getBackendById(id: String): EarbudBackend? = orderedBackends.find { it.id == id }

    fun startPassiveFallback() {
        val bleBackend = getBackendById(BackendIds.BLE_CONTINUITY) ?: return
        scope.launch {
            try {
                bleBackend.startPassiveMonitoring()
                if (passiveCollectorJob == null) {
                    passiveCollectorJob = launch {
                        bleBackend.state.collect { bleState ->
                            val currentBackend = _activeBackend.value
                            val currentMode = _protocolMode.value
                            val shouldMirrorPassive =
                                (currentBackend == null || currentBackend.id == BackendIds.BLE_CONTINUITY) &&
                                    (currentMode == ProtocolMode.AUTO || currentMode == ProtocolMode.BLE_CONTINUITY)
                            if (shouldMirrorPassive && bleState.isConnected) {
                                if (_activeBackend.value?.id != bleBackend.id) {
                                    _activeBackend.value = bleBackend
                                }
                                _activeState.value = bleState
                            } else if (currentBackend?.id == BackendIds.BLE_CONTINUITY && !bleState.isConnected) {
                                _activeState.value = bleState
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed starting passive BLE monitoring: ${e.message}")
            }
        }
    }

    fun setProtocolMode(mode: ProtocolMode) {
        sharedPreferences.edit { putString(PREF_PROTOCOL_MODE, mode.prefValue) }
        _protocolMode.value = mode
        ProtocolDebugBus.log("INFO", TAG, "Protocol mode changed to ${mode.displayName}")
        val target = lastTargetDevice
        if (target != null) {
            scope.launch {
                connect(target)
            }
        } else if (mode == ProtocolMode.BLE_CONTINUITY || mode == ProtocolMode.AUTO) {
            startPassiveFallback()
        }
    }

    /**
     * Connects to [device] using either the manually overridden backend or Auto-Detect + Fallback.
     */
    suspend fun connect(device: BluetoothDevice): Result<EarbudBackend> = connectionMutex.withLock {
        lastTargetDevice = device
        val mode = _protocolMode.value
        val deviceName = BluetoothPermissionHelper.safeDeviceName(context, device) ?: device.address

        ProtocolDebugBus.log("INFO", TAG, "Connecting to $deviceName (${device.address}) in mode=${mode.displayName}")

        // If already connected via the same preferred backend to this exact device, reuse it.
        val existing = _activeBackend.value
        if (existing != null &&
            existing.state.value.isConnected &&
            existing.state.value.deviceAddress == device.address &&
            (mode == ProtocolMode.AUTO || mode.prefValue == existing.id)
        ) {
            return@withLock Result.success(existing)
        }

        // Disconnect previous non-passive backend before switching
        if (existing != null && existing.id != BackendIds.BLE_CONTINUITY) {
            try {
                existing.disconnect()
            } catch (e: Exception) {
                Log.w(TAG, "Error disconnecting previous backend ${existing.id}: ${e.message}")
            }
        }

        val candidates: List<EarbudBackend> = if (mode == ProtocolMode.AUTO) {
            orderedBackends
        } else {
            val forced = getBackendById(mode.prefValue)
            if (forced != null) listOf(forced) else orderedBackends
        }

        val failureReasons = mutableListOf<String>()

        for (backend in candidates) {
            // In AUTO mode, probe before attempting connection so unsupported protocols are skipped fast
            if (mode == ProtocolMode.AUTO) {
                val probeResult = withTimeoutOrNull(PROBE_TIMEOUT_MS) {
                    try {
                        backend.probe(device)
                    } catch (e: Exception) {
                        ProbeResult.Unsupported("Probe error: ${e.message}")
                    }
                } ?: ProbeResult.Unsupported("Probe timed out")

                if (probeResult is ProbeResult.Unsupported) {
                    val reason = "${backend.displayName}: ${probeResult.reason}"
                    failureReasons.add(reason)
                    ProtocolDebugBus.log("INFO", TAG, "Skipped $reason")
                    continue
                } else if (probeResult is ProbeResult.Supported) {
                    ProtocolDebugBus.log(
                        "INFO",
                        TAG,
                        "Probe matched ${backend.displayName} (confidence=${probeResult.confidence}): ${probeResult.reason}"
                    )
                }
            }

            _activeState.value = _activeState.value.copy(
                connectionStatus = ConnectionStatus.CONNECTING,
                protocolName = backend.displayName,
                backendId = backend.id,
                deviceName = deviceName,
                deviceAddress = device.address
            )

            val connectResult = withTimeoutOrNull(CONNECT_TIMEOUT_MS) {
                try {
                    backend.connect(device)
                } catch (e: Exception) {
                    Result.failure(e)
                }
            } ?: Result.failure(IllegalStateException("Handshake timeout (${CONNECT_TIMEOUT_MS}ms)"))

            if (connectResult.isSuccess) {
                activateBackend(backend)
                if (failureReasons.isNotEmpty()) {
                    _lastFallbackReason.value = failureReasons.joinToString(" -> ")
                } else {
                    _lastFallbackReason.value = null
                }
                ProtocolDebugBus.log("INFO", TAG, "Active backend set to ${backend.displayName}")
                return@withLock Result.success(backend)
            } else {
                val errMsg = connectResult.exceptionOrNull()?.message ?: "Unknown error"
                val reason = "${backend.displayName} failed: $errMsg"
                failureReasons.add(reason)
                ProtocolDebugBus.log("WARN", TAG, reason)
                try {
                    backend.disconnect()
                } catch (_: Exception) {
                }
            }
        }

        _lastFallbackReason.value = failureReasons.joinToString(" | ").ifBlank { "No compatible backend found" }
        _activeBackend.value = null
        _activeState.value = EarbudState(
            connectionStatus = ConnectionStatus.DISCONNECTED,
            deviceName = deviceName,
            deviceAddress = device.address
        )
        Result.failure(IllegalStateException(_lastFallbackReason.value ?: "Connection failed"))
    }

    fun activateBackendExternally(backend: EarbudBackend) {
        activateBackend(backend)
    }

    private fun activateBackend(backend: EarbudBackend) {
        activeStateCollectorJob?.cancel()
        _activeBackend.value = backend
        _activeState.value = backend.state.value
        activeStateCollectorJob = scope.launch {
            backend.state.collect { newState ->
                if (_activeBackend.value?.id == backend.id) {
                    _activeState.value = newState
                }
            }
        }
    }

    suspend fun setAncMode(mode: AncMode): Result<Unit> {
        val backend = _activeBackend.value
            ?: return Result.failure(IllegalStateException("No active earbud backend"))
        if (mode == AncMode.NOISE_CANCELLATION &&
            DeviceCapability.ANC_CONTROL !in backend.state.value.capabilities
        ) {
            return Result.failure(UnsupportedOperationException("ANC not supported by ${backend.displayName}"))
        }
        if (mode == AncMode.TRANSPARENCY &&
            DeviceCapability.TRANSPARENCY_CONTROL !in backend.state.value.capabilities &&
            DeviceCapability.ANC_CONTROL !in backend.state.value.capabilities
        ) {
            return Result.failure(UnsupportedOperationException("Transparency not supported by ${backend.displayName}"))
        }
        return backend.setAncMode(mode)
    }

    suspend fun sendRawCommand(payload: ByteArray): Result<ByteArray> {
        val backend = _activeBackend.value
            ?: return Result.failure(IllegalStateException("No active earbud backend"))
        return backend.sendRawCommand(payload)
    }

    suspend fun disconnect() = connectionMutex.withLock {
        activeStateCollectorJob?.cancel()
        activeStateCollectorJob = null
        val backend = _activeBackend.value
        if (backend != null) {
            try {
                backend.disconnect()
            } catch (e: Exception) {
                Log.w(TAG, "Error disconnecting ${backend.id}: ${e.message}")
            }
        }
        _activeBackend.value = null
        _activeState.value = EarbudState(connectionStatus = ConnectionStatus.DISCONNECTED)
    }

    fun shutdown() {
        scope.launch {
            for (backend in orderedBackends) {
                try {
                    backend.stopPassiveMonitoring()
                    backend.disconnect()
                } catch (_: Exception) {
                }
            }
            scope.cancel()
        }
    }
}
