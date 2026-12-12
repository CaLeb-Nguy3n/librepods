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
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.ParcelUuid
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
import me.kavishdevar.librepods.bluetooth.createBluetoothSocket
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
import me.kavishdevar.librepods.protocol.parsers.AapTolerantParser
import java.io.IOException
import java.util.UUID

/**
 * Tolerant Apple AAP backend for high-end AirPods clone/rep chipsets that emulate
 * Apple's L2CAP or RFCOMM AAP protocol with relaxed framing or partial feature support.
 *
 * Automatically degrades individual capabilities when specific commands time out or fail,
 * rather than dropping the entire connection.
 */
class AppleAapTolerantBackend(
    private val context: Context
) : EarbudBackend {

    companion object {
        private const val TAG = "AppleAapTolerant"
        private val APPLE_AAP_UUID: UUID = UUID.fromString("74ec2172-0bad-4d01-8f77-997b2be0722a")
        private const val APPLE_AAP_PSM = 4097
        private const val SOCKET_CONNECT_TIMEOUT_MS = 3000L
        private const val HANDSHAKE_WAIT_MS = 2500L
        private const val COMMAND_ACK_TIMEOUT_MS = 1800L

        private val BASE_CAPABILITIES: Set<DeviceCapability> = setOf(
            DeviceCapability.BATTERY_READ,
            DeviceCapability.EAR_DETECTION,
            DeviceCapability.ANC_CONTROL,
            DeviceCapability.TRANSPARENCY_CONTROL,
            DeviceCapability.FIRMWARE_INFO
        )
    }

    override val id: String = BackendIds.APPLE_AAP_TOLERANT
    override val displayName: String = "AAP Tolerant"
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
    private var socket: BluetoothSocket? = null
    private var readerJob: Job? = null
    private var handshakeSignal: CompletableDeferred<Boolean>? = null
    private var pendingAncAck: CompletableDeferred<AncMode>? = null
    private var pendingRawResponse: CompletableDeferred<ByteArray>? = null
    private var adaptiveSupported: Boolean = true

    override suspend fun probe(device: BluetoothDevice): ProbeResult = withContext(Dispatchers.IO) {
        if (!BluetoothPermissionHelper.hasConnectPermission(context)) {
            return@withContext ProbeResult.Unsupported("BLUETOOTH_CONNECT permission not granted")
        }
        val uuids = BluetoothPermissionHelper.safeDeviceUuids(context, device)
        val hasAppleUuid = uuids.any { it.uuid == APPLE_AAP_UUID }
        val name = BluetoothPermissionHelper.safeDeviceName(context, device).orEmpty()

        when {
            hasAppleUuid -> ProbeResult.Supported(confidence = 85, reason = "Apple AAP UUID detected (tolerant mode)")
            name.contains("airpod", ignoreCase = true) ->
                ProbeResult.Supported(confidence = 60, reason = "Device name matches AirPods")
            else -> ProbeResult.Unsupported("No Apple AAP signature found")
        }
    }

    @SuppressLint("MissingPermission")
    override suspend fun connect(device: BluetoothDevice): Result<Unit> = withContext(Dispatchers.IO) {
        if (!BluetoothPermissionHelper.hasConnectPermission(context)) {
            return@withContext Result.failure(SecurityException("BLUETOOTH_CONNECT permission required"))
        }

        disconnect()
        adaptiveSupported = true

        val deviceName = BluetoothPermissionHelper.safeDeviceName(context, device) ?: "AirPods Clone"
        _state.update {
            it.copy(
                connectionStatus = ConnectionStatus.CONNECTING,
                protocolName = displayName,
                backendId = id,
                deviceName = deviceName,
                deviceAddress = device.address
            )
        }

        val openedSocket = openBestSocket(device)
            ?: return@withContext Result.failure(
                IOException("Could not open L2CAP or RFCOMM AAP socket to $deviceName")
            )

        socket = openedSocket
        val signal = CompletableDeferred<Boolean>()
        handshakeSignal = signal

        startReaderLoop(openedSocket)

        try {
            writeBytes(AapTolerantParser.buildHandshakePacket())
            delay(120)
            writeBytes(AapTolerantParser.buildFeatureFlagsPacket())
            delay(120)
            writeBytes(AapTolerantParser.buildNotificationRequestPacket())
        } catch (e: IOException) {
            Log.w(TAG, "Handshake write failed: ${e.message}")
            disconnect()
            return@withContext Result.failure(e)
        }

        val gotAapResponse = withTimeoutOrNull(HANDSHAKE_WAIT_MS) { signal.await() } ?: false
        handshakeSignal = null

        if (!gotAapResponse) {
            ProtocolDebugBus.log("WARN", displayName, "No AAP response within ${HANDSHAKE_WAIT_MS}ms; closing socket")
            disconnect()
            return@withContext Result.failure(IOException("No AAP handshake response from $deviceName"))
        }

        _state.update { current ->
            current.copy(
                connectionStatus = ConnectionStatus.CONNECTED,
                protocolName = displayName,
                backendId = id,
                deviceName = current.deviceName ?: deviceName,
                deviceAddress = device.address,
                chipName = current.chipName ?: "AAP Compatible Clone",
                capabilities = BASE_CAPABILITIES
            )
        }
        ProtocolDebugBus.log("INFO", displayName, "Connected to $deviceName via tolerant AAP")
        Result.success(Unit)
    }

    @SuppressLint("MissingPermission")
    private suspend fun openBestSocket(device: BluetoothDevice): BluetoothSocket? {
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

        // 1. Try L2CAP PSM 4097 with hard cancellable timeout
        if (adapter != null) {
            try {
                ProtocolDebugBus.log("INFO", displayName, "Trying L2CAP PSM 4097...")
                val l2cap = createBluetoothSocket(adapter, device, ParcelUuid(APPLE_AAP_UUID), APPLE_AAP_PSM)
                val res = connectSocketWithTimeout(l2cap, SOCKET_CONNECT_TIMEOUT_MS)
                if (res.isSuccess && l2cap.isConnected) {
                    ProtocolDebugBus.log("INFO", displayName, "Opened L2CAP PSM 4097 socket")
                    return l2cap
                } else {
                    val reason = res.exceptionOrNull()?.message ?: "not connected"
                    ProtocolDebugBus.log("WARN", displayName, "L2CAP PSM 4097 failed: $reason")
                }
            } catch (e: Exception) {
                Log.d(TAG, "L2CAP PSM 4097 unavailable (${e.message}), trying RFCOMM")
                ProtocolDebugBus.log("WARN", displayName, "L2CAP create failed: ${e.message}")
            }
        }

        // 2. Fallback to standard RFCOMM socket on Apple AAP UUID with hard cancellable timeout
        val rfcommAttempts = listOf(
            "Insecure RFCOMM (74ec2172)" to { device.createInsecureRfcommSocketToServiceRecord(APPLE_AAP_UUID) },
            "Secure RFCOMM (74ec2172)" to { device.createRfcommSocketToServiceRecord(APPLE_AAP_UUID) }
        )
        for ((label, creator) in rfcommAttempts) {
            try {
                ProtocolDebugBus.log("INFO", displayName, "Trying $label...")
                val candidate = creator()
                val res = connectSocketWithTimeout(candidate, SOCKET_CONNECT_TIMEOUT_MS)
                if (res.isSuccess && candidate.isConnected) {
                    ProtocolDebugBus.log("INFO", displayName, "Opened $label socket")
                    return candidate
                } else {
                    val reason = res.exceptionOrNull()?.message ?: "not connected"
                    ProtocolDebugBus.log("WARN", displayName, "$label failed: $reason")
                }
            } catch (e: SecurityException) {
                Log.w(TAG, "SecurityException opening RFCOMM AAP socket: ${e.message}")
                ProtocolDebugBus.log("ERR", displayName, "SecurityException: ${e.message}")
                return null
            } catch (e: Exception) {
                Log.d(TAG, "$label failed: ${e.message}")
                ProtocolDebugBus.log("WARN", displayName, "$label error: ${e.message}")
            }
        }
        return null
    }

    private fun startReaderLoop(activeSocket: BluetoothSocket) {
        readerJob?.cancel()
        readerJob = scope.launch {
            val buffer = ByteArray(1024)
            try {
                val input = activeSocket.inputStream
                while (isActive && activeSocket.isConnected) {
                    val bytesRead = input.read(buffer)
                    if (bytesRead <= 0) break
                    val data = buffer.copyOfRange(0, bytesRead)
                    ProtocolDebugBus.log("RX", displayName, ProtocolDebugBus.formatBytesHex(data))
                    pendingRawResponse?.complete(data)
                    handleIncomingPacket(data)
                }
            } catch (e: IOException) {
                Log.d(TAG, "Tolerant AAP reader closed: ${e.message}")
            } catch (e: Exception) {
                Log.w(TAG, "Unexpected error in tolerant AAP reader: ${e.message}")
            } finally {
                if (socket === activeSocket) {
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

    private fun handleIncomingPacket(data: ByteArray) {
        val event = AapTolerantParser.parsePacket(data) ?: return
        handshakeSignal?.complete(true)

        when (event) {
            is AapTolerantParser.ParsedAapEvent.BatteryUpdate -> {
                _state.update { current ->
                    current.copy(
                        leftBattery = event.leftLevel ?: current.leftBattery,
                        leftCharging = event.leftCharging,
                        rightBattery = event.rightLevel ?: current.rightBattery,
                        rightCharging = event.rightCharging,
                        caseBattery = event.caseLevel ?: current.caseBattery,
                        caseCharging = event.caseCharging,
                        capabilities = current.capabilities + DeviceCapability.BATTERY_READ
                    )
                }
            }
            is AapTolerantParser.ParsedAapEvent.EarDetectionUpdate -> {
                _state.update { current ->
                    current.copy(
                        leftInEar = event.leftInEar,
                        rightInEar = event.rightInEar,
                        capabilities = current.capabilities + DeviceCapability.EAR_DETECTION
                    )
                }
            }
            is AapTolerantParser.ParsedAapEvent.ControlCommandUpdate -> {
                event.ancMode?.let { mode ->
                    pendingAncAck?.complete(mode)
                    _state.update { current ->
                        current.copy(
                            ancMode = mode,
                            capabilities = current.capabilities +
                                DeviceCapability.ANC_CONTROL +
                                DeviceCapability.TRANSPARENCY_CONTROL
                        )
                    }
                }
            }
            is AapTolerantParser.ParsedAapEvent.DeviceInfoUpdate -> {
                _state.update { current ->
                    current.copy(
                        deviceName = event.name?.takeIf { it.isNotBlank() } ?: current.deviceName,
                        chipName = event.modelNumber?.takeIf { it.isNotBlank() } ?: current.chipName,
                        firmwareVersion = event.firmwareVersion?.takeIf { it.isNotBlank() } ?: current.firmwareVersion,
                        capabilities = current.capabilities + DeviceCapability.FIRMWARE_INFO
                    )
                }
            }
            is AapTolerantParser.ParsedAapEvent.IgnoredPacket -> {
                // Deliberately ignored in tolerant mode without dropping connection
                Log.d(TAG, "Ignoring optional/unsupported AAP packet: ${event.reason}")
            }
        }
    }

    override suspend fun setAncMode(mode: AncMode): Result<Unit> = withContext(Dispatchers.IO) {
        val activeSocket = socket
        if (activeSocket == null || !activeSocket.isConnected) {
            return@withContext Result.failure(IllegalStateException("AAP Tolerant socket not connected"))
        }

        if (mode == AncMode.ADAPTIVE && !adaptiveSupported) {
            return@withContext Result.failure(UnsupportedOperationException("Adaptive mode unsupported on this device"))
        }

        val packet = AapTolerantParser.buildAncCommandPacket(mode)
        val ack = CompletableDeferred<AncMode>()
        pendingAncAck = ack

        return@withContext try {
            writeBytes(packet)
            val confirmed = withTimeoutOrNull(COMMAND_ACK_TIMEOUT_MS) { ack.await() }
            pendingAncAck = null

            if (confirmed != null) {
                _state.update { it.copy(ancMode = confirmed) }
                Result.success(Unit)
            } else {
                // Graceful per-feature degradation instead of dropping connection
                if (mode == AncMode.ADAPTIVE) {
                    adaptiveSupported = false
                    ProtocolDebugBus.log("WARN", displayName, "Adaptive ANC timed out; disabling Adaptive only")
                    Result.failure(UnsupportedOperationException("Adaptive ANC not supported by device"))
                } else {
                    // Many rep chips apply ANC without echoing back a confirmation packet
                    _state.update { it.copy(ancMode = mode) }
                    ProtocolDebugBus.log("INFO", displayName, "ANC command sent without echo (accepted optimistically)")
                    Result.success(Unit)
                }
            }
        } catch (e: IOException) {
            pendingAncAck = null
            degradeCapability(
                if (mode == AncMode.TRANSPARENCY) DeviceCapability.TRANSPARENCY_CONTROL
                else DeviceCapability.ANC_CONTROL
            )
            Result.failure(e)
        }
    }

    override suspend fun sendRawCommand(payload: ByteArray): Result<ByteArray> = withContext(Dispatchers.IO) {
        val activeSocket = socket
        if (activeSocket == null || !activeSocket.isConnected) {
            return@withContext Result.failure(IllegalStateException("AAP Tolerant socket not connected"))
        }
        val response = CompletableDeferred<ByteArray>()
        pendingRawResponse = response
        return@withContext try {
            writeBytes(payload)
            val reply = withTimeoutOrNull(COMMAND_ACK_TIMEOUT_MS) { response.await() } ?: ByteArray(0)
            pendingRawResponse = null
            Result.success(reply)
        } catch (e: IOException) {
            pendingRawResponse = null
            Result.failure(e)
        }
    }

    override suspend fun disconnect() = withContext(Dispatchers.IO) {
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
        readerJob?.cancel()
        readerJob = null
        handshakeSignal?.cancel()
        handshakeSignal = null
        pendingAncAck?.cancel()
        pendingAncAck = null
        pendingRawResponse?.cancel()
        pendingRawResponse = null
        _state.update {
            EarbudState(
                protocolName = displayName,
                backendId = id,
                connectionStatus = ConnectionStatus.DISCONNECTED,
                capabilities = emptySet()
            )
        }
    }

    private fun degradeCapability(capability: DeviceCapability) {
        _state.update { current ->
            current.copy(capabilities = current.capabilities - capability)
        }
        ProtocolDebugBus.log("WARN", displayName, "Degraded unsupported capability: $capability")
    }

    @Throws(IOException::class)
    private fun writeBytes(payload: ByteArray) {
        val out = socket?.outputStream ?: throw IOException("Socket output stream unavailable")
        ProtocolDebugBus.log("TX", displayName, ProtocolDebugBus.formatBytesHex(payload))
        out.write(payload)
        out.flush()
    }
}
