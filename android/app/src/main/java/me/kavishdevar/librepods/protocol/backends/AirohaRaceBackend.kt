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
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.kavishdevar.librepods.protocol.AncMode
import me.kavishdevar.librepods.protocol.BackendIds
import me.kavishdevar.librepods.protocol.BluetoothPermissionHelper
import me.kavishdevar.librepods.protocol.ConnectionStatus
import me.kavishdevar.librepods.protocol.DeviceCapability
import me.kavishdevar.librepods.protocol.EarbudBackend
import me.kavishdevar.librepods.protocol.EarbudState
import me.kavishdevar.librepods.protocol.ProbeResult
import me.kavishdevar.librepods.protocol.ProtocolDebugBus
import me.kavishdevar.librepods.protocol.connectSocketWithTimeout
import me.kavishdevar.librepods.protocol.parsers.RacePacketCodec
import java.io.IOException
import java.util.UUID

/**
 * Backend for Airoha / Tiger (Hổ Vằn) 1562 / 1563 / 1571 earbuds using the
 * Airoha RACE (Remote Access Control Engine) protocol over Classic SPP/RFCOMM
 * or BLE GATT Airoha RACE Service.
 */
class AirohaRaceBackend(
    private val context: Context
) : EarbudBackend {

    companion object {
        private const val TAG = "AirohaRaceBackend"

        // Known Airoha RACE SPP UUIDs across 1562/1563/1571 firmware variants
        private val AIROHA_SPP_UUIDS: List<UUID> = listOf(
            UUID.fromString("00000000-0000-0000-0099-aabbccddeeff"),
            UUID.fromString("8901dfa8-5c7e-4d8f-9f0c-c2b70683f5f0"),
            UUID.fromString("00001101-0000-1000-8000-00805f9b34fb")
        )

        // Airoha RACE over BLE GATT service & characteristics ("PRIM..AirohaBLE" / "CHAR..AirohaBLE")
        private val AIROHA_GATT_SERVICE_UUID: UUID =
            UUID.fromString("5052494d-2dab-0341-6972-6f6861424c45")
        private val AIROHA_GATT_TX_UUID: UUID =
            UUID.fromString("43484152-2dab-3241-6972-6f6861424c45")
        private val AIROHA_GATT_RX_UUID: UUID =
            UUID.fromString("43484152-2dab-3141-6972-6f6861424c45")
        private val CCCD_UUID: UUID =
            UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        private const val SPP_CONNECT_TIMEOUT_MS = 2500L
        private const val HANDSHAKE_TIMEOUT_MS = 2500L
        private const val COMMAND_TIMEOUT_MS = 2000L
        private const val BATTERY_POLL_INTERVAL_MS = 30_000L

        private val AIROHA_CAPABILITIES: Set<DeviceCapability> = setOf(
            DeviceCapability.BATTERY_READ,
            DeviceCapability.ANC_CONTROL,
            DeviceCapability.TRANSPARENCY_CONTROL,
            DeviceCapability.FIRMWARE_INFO
        )
    }

    override val id: String = BackendIds.AIROHA_RACE
    override val displayName: String = "Airoha RACE"
    override val capabilities: Set<DeviceCapability>
        get() = _state.value.capabilities

    private val _state = MutableStateFlow(
        EarbudState(
            protocolName = displayName,
            backendId = id,
            capabilities = emptySet()
        )
    )
    override val state: StateFlow<EarbudState> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var sppSocket: BluetoothSocket? = null
    private var bluetoothGatt: BluetoothGatt? = null
    private var gattTxChar: BluetoothGattCharacteristic? = null
    private var readerJob: Job? = null
    private var batteryPollJob: Job? = null
    private var streamRemainder = ByteArray(0)
    private var raceHandshakeDeferred: CompletableDeferred<Boolean>? = null
    private var pendingRawDeferred: CompletableDeferred<ByteArray>? = null

    override suspend fun probe(device: BluetoothDevice): ProbeResult = withContext(Dispatchers.IO) {
        if (!BluetoothPermissionHelper.hasConnectPermission(context)) {
            return@withContext ProbeResult.Unsupported("BLUETOOTH_CONNECT permission not granted")
        }
        val uuids = BluetoothPermissionHelper.safeDeviceUuids(context, device).map { it.uuid }
        val hasAirohaSpp = uuids.any { it == AIROHA_SPP_UUIDS[0] || it == AIROHA_SPP_UUIDS[1] }
        val hasGenericSpp = uuids.any { it == AIROHA_SPP_UUIDS[2] }
        val name = BluetoothPermissionHelper.safeDeviceName(context, device).orEmpty()

        when {
            hasAirohaSpp -> ProbeResult.Supported(confidence = 95, reason = "Airoha RACE SPP UUID advertised")
            name.contains("airoha", ignoreCase = true) ||
                name.contains("1562", ignoreCase = true) ||
                name.contains("1563", ignoreCase = true) ||
                name.contains("1571", ignoreCase = true) ->
                ProbeResult.Supported(confidence = 90, reason = "Device name indicates Airoha chipset")
            hasGenericSpp || name.contains("airpod", ignoreCase = true) ->
                ProbeResult.Supported(confidence = 55, reason = "Candidate for Airoha RACE SPP/GATT probe")
            else -> ProbeResult.Unsupported("No Airoha RACE indicators")
        }
    }

    @SuppressLint("MissingPermission")
    override suspend fun connect(device: BluetoothDevice): Result<Unit> = withContext(Dispatchers.IO) {
        if (!BluetoothPermissionHelper.hasConnectPermission(context)) {
            return@withContext Result.failure(SecurityException("BLUETOOTH_CONNECT permission required"))
        }

        disconnect()
        val deviceName = BluetoothPermissionHelper.safeDeviceName(context, device) ?: "Airoha Earbuds"
        _state.update {
            it.copy(
                connectionStatus = ConnectionStatus.CONNECTING,
                protocolName = displayName,
                backendId = id,
                deviceName = deviceName,
                deviceAddress = device.address
            )
        }

        // 1. Try Bluetooth Classic SPP/RFCOMM first
        val sppConnected = connectOverSpp(device)
        // 2. Fallback to BLE GATT Airoha RACE service
        val gattConnected = if (!sppConnected) connectOverGatt(device) else false

        if (!sppConnected && !gattConnected) {
            disconnect()
            return@withContext Result.failure(IOException("Unable to open Airoha RACE SPP or BLE GATT channel"))
        }

        // Verify device actually speaks RACE protocol by querying firmware + battery
        val handshake = CompletableDeferred<Boolean>()
        raceHandshakeDeferred = handshake
        try {
            sendTransportBytes(RacePacketCodec.buildFirmwareInfoQuery())
            delay(150)
            sendTransportBytes(RacePacketCodec.buildBatteryQuery(0x00))
            delay(150)
            sendTransportBytes(RacePacketCodec.buildBatteryQuery(0x01))
            delay(150)
            sendTransportBytes(RacePacketCodec.buildAncStatusQuery())
        } catch (e: IOException) {
            disconnect()
            return@withContext Result.failure(e)
        }

        val validRace = withTimeoutOrNull(HANDSHAKE_TIMEOUT_MS) { handshake.await() } ?: false
        raceHandshakeDeferred = null

        if (!validRace) {
            ProtocolDebugBus.log("WARN", displayName, "Device did not answer RACE handshake")
            disconnect()
            return@withContext Result.failure(IOException("No Airoha RACE response received"))
        }

        _state.update { current ->
            current.copy(
                connectionStatus = ConnectionStatus.CONNECTED,
                protocolName = displayName,
                backendId = id,
                deviceName = deviceName,
                deviceAddress = device.address,
                chipName = current.chipName ?: "Airoha AB156x/157x",
                capabilities = AIROHA_CAPABILITIES
            )
        }

        startBatteryPolling()
        ProtocolDebugBus.log(
            "INFO",
            displayName,
            "Connected over ${if (sppConnected) "Classic SPP" else "BLE GATT"} to $deviceName"
        )
        Result.success(Unit)
    }

    @SuppressLint("MissingPermission")
    private suspend fun connectOverSpp(device: BluetoothDevice): Boolean {
        val advertised = BluetoothPermissionHelper.safeDeviceUuids(context, device).map { it.uuid }.toSet()
        // If SDP already returned UUIDs and none match Airoha SPP, skip straight to BLE GATT check
        val candidates = if (advertised.isNotEmpty()) {
            AIROHA_SPP_UUIDS.filter { it in advertised }
        } else {
            AIROHA_SPP_UUIDS
        }

        for (uuid in candidates) {
            try {
                ProtocolDebugBus.log("INFO", displayName, "Trying Airoha SPP ($uuid)...")
                val candidate = device.createInsecureRfcommSocketToServiceRecord(uuid)
                val res = connectSocketWithTimeout(candidate, SPP_CONNECT_TIMEOUT_MS)
                if (res.isSuccess && candidate.isConnected) {
                    sppSocket = candidate
                    startSppReaderLoop(candidate)
                    ProtocolDebugBus.log("INFO", displayName, "Opened SPP RFCOMM socket ($uuid)")
                    return true
                } else {
                    val reason = res.exceptionOrNull()?.message ?: "not connected"
                    ProtocolDebugBus.log("WARN", displayName, "Airoha SPP $uuid failed: $reason")
                }
            } catch (e: SecurityException) {
                Log.w(TAG, "SecurityException opening Airoha SPP socket: ${e.message}")
                return false
            } catch (e: Exception) {
                Log.d(TAG, "Airoha SPP $uuid failed: ${e.message}")
            }
        }
        return false
    }

    private fun startSppReaderLoop(activeSocket: BluetoothSocket) {
        readerJob?.cancel()
        streamRemainder = ByteArray(0)
        readerJob = scope.launch {
            val buffer = ByteArray(1024)
            try {
                val input = activeSocket.inputStream
                while (isActive && activeSocket.isConnected) {
                    val count = input.read(buffer)
                    if (count <= 0) break
                    val chunk = buffer.copyOfRange(0, count)
                    onIncomingBytes(chunk)
                }
            } catch (e: IOException) {
                Log.d(TAG, "Airoha SPP reader ended: ${e.message}")
            } finally {
                if (sppSocket === activeSocket) {
                    _state.update {
                        it.copy(
                            connectionStatus = ConnectionStatus.DISCONNECTED,
                            capabilities = emptySet()
                        )
                    }
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun connectOverGatt(device: BluetoothDevice): Boolean {
        val ready = CompletableDeferred<Boolean>()
        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    try {
                        gatt.discoverServices()
                    } catch (_: SecurityException) {
                        ready.complete(false)
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    ready.complete(false)
                    if (bluetoothGatt === gatt) {
                        _state.update {
                            it.copy(
                                connectionStatus = ConnectionStatus.DISCONNECTED,
                                capabilities = emptySet()
                            )
                        }
                    }
                }
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    ready.complete(false)
                    return
                }
                val service = gatt.getService(AIROHA_GATT_SERVICE_UUID)
                if (service == null) {
                    ready.complete(false)
                    return
                }
                val tx = service.getCharacteristic(AIROHA_GATT_TX_UUID)
                val rx = service.getCharacteristic(AIROHA_GATT_RX_UUID)
                if (tx == null || rx == null) {
                    ready.complete(false)
                    return
                }
                gattTxChar = tx
                try {
                    gatt.setCharacteristicNotification(rx, true)
                    val cccd = rx.getDescriptor(CCCD_UUID)
                    if (cccd != null) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            gatt.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                        } else {
                            @Suppress("DEPRECATION")
                            cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                            @Suppress("DEPRECATION")
                            gatt.writeDescriptor(cccd)
                        }
                    }
                    ready.complete(true)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed enabling Airoha GATT notifications: ${e.message}")
                    ready.complete(false)
                }
            }

            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray
            ) {
                onIncomingBytes(value)
            }

            @Suppress("DEPRECATION")
            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic
            ) {
                characteristic.value?.let { onIncomingBytes(it) }
            }
        }

        return try {
            bluetoothGatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            val ok = withTimeoutOrNull(3500L) { ready.await() } ?: false
            if (!ok) {
                bluetoothGatt?.close()
                bluetoothGatt = null
                gattTxChar = null
            }
            ok
        } catch (e: Exception) {
            Log.w(TAG, "Airoha GATT connect failed: ${e.message}")
            false
        }
    }

    private fun onIncomingBytes(chunk: ByteArray) {
        ProtocolDebugBus.log("RX", displayName, ProtocolDebugBus.formatBytesHex(chunk))
        pendingRawDeferred?.complete(chunk)

        val combined = streamRemainder + chunk
        val (frames, leftover) = RacePacketCodec.extractFrames(combined)
        streamRemainder = leftover

        for (frame in frames) {
            raceHandshakeDeferred?.complete(true)
            handleRaceFrame(frame)
        }
    }

    private fun handleRaceFrame(frame: RacePacketCodec.RacePacket) {
        when (frame.commandId) {
            RacePacketCodec.CMD_GET_BATTERY, RacePacketCodec.CMD_GET_DUAL_BATTERY -> {
                val battery = RacePacketCodec.parseBatteryResponse(frame) ?: return
                _state.update { current ->
                    current.copy(
                        leftBattery = battery.leftBattery ?: current.leftBattery,
                        rightBattery = battery.rightBattery ?: current.rightBattery,
                        caseBattery = battery.caseBattery ?: current.caseBattery
                    )
                }
            }
            RacePacketCodec.CMD_ANC_CONTROL -> {
                val ancMode = RacePacketCodec.parseAncResponse(frame) ?: return
                _state.update { it.copy(ancMode = ancMode) }
            }
            RacePacketCodec.CMD_GET_BUILD_VERSION, RacePacketCodec.CMD_GET_SDK_INFO -> {
                val info = RacePacketCodec.parseFirmwareInfoString(frame) ?: return
                val detectedChip = when {
                    info.contains("1571", ignoreCase = true) -> "Airoha AB1571"
                    info.contains("1563", ignoreCase = true) -> "Airoha AB1563"
                    info.contains("1562", ignoreCase = true) -> "Airoha AB1562"
                    else -> "Airoha ($info)"
                }
                _state.update {
                    it.copy(
                        chipName = detectedChip,
                        firmwareVersion = info
                    )
                }
            }
        }
    }

    private fun startBatteryPolling() {
        batteryPollJob?.cancel()
        batteryPollJob = scope.launch {
            while (isActive && _state.value.isConnected) {
                delay(BATTERY_POLL_INTERVAL_MS)
                try {
                    sendTransportBytes(RacePacketCodec.buildBatteryQuery(0x00))
                    delay(150)
                    sendTransportBytes(RacePacketCodec.buildBatteryQuery(0x01))
                    delay(150)
                    sendTransportBytes(RacePacketCodec.buildBatteryQuery(0x02))
                } catch (e: Exception) {
                    Log.d(TAG, "Airoha battery poll stopped: ${e.message}")
                    break
                }
            }
        }
    }

    override suspend fun setAncMode(mode: AncMode): Result<Unit> = withContext(Dispatchers.IO) {
        if (!_state.value.isConnected) {
            return@withContext Result.failure(IllegalStateException("Airoha RACE backend not connected"))
        }
        val effectiveMode = if (mode == AncMode.ADAPTIVE) AncMode.NOISE_CANCELLATION else mode
        return@withContext try {
            sendTransportBytes(RacePacketCodec.buildSetAncMode(effectiveMode))
            _state.update { it.copy(ancMode = effectiveMode) }
            Result.success(Unit)
        } catch (e: IOException) {
            Result.failure(e)
        }
    }

    override suspend fun sendRawCommand(payload: ByteArray): Result<ByteArray> = withContext(Dispatchers.IO) {
        if (sppSocket == null && bluetoothGatt == null) {
            return@withContext Result.failure(IllegalStateException("Airoha RACE transport not connected"))
        }
        val replyDeferred = CompletableDeferred<ByteArray>()
        pendingRawDeferred = replyDeferred
        return@withContext try {
            sendTransportBytes(payload)
            val response = withTimeoutOrNull(COMMAND_TIMEOUT_MS) { replyDeferred.await() } ?: ByteArray(0)
            pendingRawDeferred = null
            Result.success(response)
        } catch (e: IOException) {
            pendingRawDeferred = null
            Result.failure(e)
        }
    }

    @SuppressLint("MissingPermission")
    override suspend fun disconnect() = withContext(Dispatchers.IO) {
        batteryPollJob?.cancel()
        batteryPollJob = null
        readerJob?.cancel()
        readerJob = null
        raceHandshakeDeferred?.cancel()
        raceHandshakeDeferred = null
        pendingRawDeferred?.cancel()
        pendingRawDeferred = null
        streamRemainder = ByteArray(0)

        try {
            sppSocket?.close()
        } catch (_: Exception) {
        }
        sppSocket = null

        try {
            bluetoothGatt?.disconnect()
            bluetoothGatt?.close()
        } catch (_: Exception) {
        }
        bluetoothGatt = null
        gattTxChar = null

        _state.update {
            EarbudState(
                protocolName = displayName,
                backendId = id,
                connectionStatus = ConnectionStatus.DISCONNECTED,
                capabilities = emptySet()
            )
        }
    }

    @SuppressLint("MissingPermission")
    @Throws(IOException::class)
    private fun sendTransportBytes(payload: ByteArray) {
        ProtocolDebugBus.log("TX", displayName, ProtocolDebugBus.formatBytesHex(payload))
        val activeSpp = sppSocket
        if (activeSpp != null && activeSpp.isConnected) {
            activeSpp.outputStream.write(payload)
            activeSpp.outputStream.flush()
            return
        }
        val gatt = bluetoothGatt
        val tx = gattTxChar
        if (gatt != null && tx != null) {
            val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeCharacteristic(
                    tx,
                    payload,
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                ) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                tx.value = payload
                @Suppress("DEPRECATION")
                gatt.writeCharacteristic(tx)
            }
            if (!ok) throw IOException("BLE GATT writeCharacteristic failed for Airoha RACE")
            return
        }
        throw IOException("No active Airoha RACE transport")
    }
}
