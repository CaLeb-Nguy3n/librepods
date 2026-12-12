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

import android.bluetooth.BluetoothDevice
import android.content.Context
import android.os.ParcelUuid
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import me.kavishdevar.librepods.data.Battery
import me.kavishdevar.librepods.data.BatteryComponent
import me.kavishdevar.librepods.data.BatteryStatus
import me.kavishdevar.librepods.protocol.AncMode
import me.kavishdevar.librepods.protocol.BackendIds
import me.kavishdevar.librepods.protocol.BluetoothPermissionHelper
import me.kavishdevar.librepods.protocol.ConnectionStatus
import me.kavishdevar.librepods.protocol.DeviceCapability
import me.kavishdevar.librepods.protocol.EarbudBackend
import me.kavishdevar.librepods.protocol.EarbudState
import me.kavishdevar.librepods.protocol.ProbeResult
import me.kavishdevar.librepods.protocol.ProtocolDebugBus
import java.io.IOException

interface NativeAapHost {
    fun isNativeL2capCapable(): Boolean
    fun isNativeSocketConnected(): Boolean
    fun connectNativeL2cap(device: BluetoothDevice, manual: Boolean): Boolean
    fun disconnectNativeL2cap()
    fun sendNativeAncMode(aapValue: Int): Boolean
    fun sendNativeRawPacket(payload: ByteArray): Boolean
}

class AppleAapStrictBackend(
    private val context: Context,
    private val host: NativeAapHost
) : EarbudBackend {

    companion object {
        private const val TAG = "AppleAapStrictBackend"
        val APPLE_AAP_UUID: ParcelUuid =
            ParcelUuid.fromString("74ec2172-0bad-4d01-8f77-997b2be0722a")

        val FULL_CAPABILITIES: Set<DeviceCapability> = setOf(
            DeviceCapability.BATTERY_READ,
            DeviceCapability.EAR_DETECTION,
            DeviceCapability.ANC_CONTROL,
            DeviceCapability.TRANSPARENCY_CONTROL,
            DeviceCapability.EQ_CONTROL,
            DeviceCapability.RENAME,
            DeviceCapability.SPATIAL_AUDIO,
            DeviceCapability.FIRMWARE_INFO
        )
    }

    override val id: String = BackendIds.APPLE_AAP_STRICT
    override val displayName: String = "AAP Native"
    override val capabilities: Set<DeviceCapability> = FULL_CAPABILITIES

    private val _state = MutableStateFlow(
        EarbudState(
            protocolName = displayName,
            backendId = id,
            capabilities = emptySet()
        )
    )
    override val state: StateFlow<EarbudState> = _state.asStateFlow()

    override suspend fun probe(device: BluetoothDevice): ProbeResult = withContext(Dispatchers.IO) {
        if (!BluetoothPermissionHelper.hasConnectPermission(context)) {
            return@withContext ProbeResult.Unsupported("BLUETOOTH_CONNECT permission not granted")
        }
        if (!host.isNativeL2capCapable()) {
            return@withContext ProbeResult.Unsupported("Native L2CAP hook/OS support unavailable")
        }
        val uuids = BluetoothPermissionHelper.safeDeviceUuids(context, device)
        val hasAppleUuid = uuids.any { it.uuid.toString().equals(APPLE_AAP_UUID.uuid.toString(), ignoreCase = true) }
        if (hasAppleUuid) {
            ProbeResult.Supported(confidence = 100, reason = "Apple AAP SDP UUID detected")
        } else {
            val name = BluetoothPermissionHelper.safeDeviceName(context, device).orEmpty()
            if (name.contains("airpod", ignoreCase = true)) {
                ProbeResult.Supported(confidence = 40, reason = "Device name matches AirPods")
            } else {
                ProbeResult.Unsupported("Apple AAP UUID not advertised")
            }
        }
    }

    override suspend fun connect(device: BluetoothDevice): Result<Unit> = withContext(Dispatchers.IO) {
        if (!BluetoothPermissionHelper.hasConnectPermission(context)) {
            return@withContext Result.failure(SecurityException("BLUETOOTH_CONNECT permission required"))
        }
        val deviceName = BluetoothPermissionHelper.safeDeviceName(context, device) ?: "AirPods"
        _state.update {
            it.copy(
                connectionStatus = ConnectionStatus.CONNECTING,
                deviceName = deviceName,
                deviceAddress = device.address,
                protocolName = displayName,
                backendId = id
            )
        }
        ProtocolDebugBus.log("INFO", displayName, "Connecting native L2CAP to $deviceName (${device.address})")
        return@withContext try {
            val connected = host.connectNativeL2cap(device, manual = false)
            if (connected && host.isNativeSocketConnected()) {
                _state.update {
                    it.copy(
                        connectionStatus = ConnectionStatus.CONNECTED,
                        deviceName = deviceName,
                        deviceAddress = device.address,
                        chipName = it.chipName ?: "Apple H-Series",
                        capabilities = FULL_CAPABILITIES
                    )
                }
                ProtocolDebugBus.log("INFO", displayName, "Connected via native L2CAP")
                Result.success(Unit)
            } else {
                _state.update {
                    it.copy(
                        connectionStatus = ConnectionStatus.DISCONNECTED,
                        capabilities = emptySet()
                    )
                }
                val error = IOException("Native L2CAP connection failed or timed out")
                ProtocolDebugBus.log("WARN", displayName, error.message ?: "Connection failed")
                Result.failure(error)
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "SecurityException connecting native L2CAP", e)
            _state.update { it.copy(connectionStatus = ConnectionStatus.DISCONNECTED, capabilities = emptySet()) }
            Result.failure(e)
        } catch (e: Exception) {
            Log.e(TAG, "Failed connecting native L2CAP", e)
            _state.update { it.copy(connectionStatus = ConnectionStatus.DISCONNECTED, capabilities = emptySet()) }
            ProtocolDebugBus.log("ERR", displayName, "Connect error: ${e.message}")
            Result.failure(e)
        }
    }

    override suspend fun disconnect() {
        withContext(Dispatchers.IO) {
            try {
                host.disconnectNativeL2cap()
            } catch (e: Exception) {
                Log.w(TAG, "Error disconnecting native L2CAP: ${e.message}")
            } finally {
                markDisconnected()
            }
        }
    }

    override suspend fun setAncMode(mode: AncMode): Result<Unit> = withContext(Dispatchers.IO) {
        if (!host.isNativeSocketConnected()) {
            return@withContext Result.failure(IllegalStateException("Native L2CAP socket not connected"))
        }
        val sent = host.sendNativeAncMode(mode.toAapValue())
        if (sent) {
            _state.update { it.copy(ancMode = mode) }
            ProtocolDebugBus.log("TX", displayName, "Set ANC mode -> $mode (AAP=${mode.toAapValue()})")
            Result.success(Unit)
        } else {
            Result.failure(IOException("Failed to send native ANC control command"))
        }
    }

    override suspend fun sendRawCommand(payload: ByteArray): Result<ByteArray> = withContext(Dispatchers.IO) {
        if (!host.isNativeSocketConnected()) {
            return@withContext Result.failure(IllegalStateException("Native L2CAP socket not connected"))
        }
        val hex = ProtocolDebugBus.formatBytesHex(payload)
        ProtocolDebugBus.log("TX", displayName, hex)
        val ok = host.sendNativeRawPacket(payload)
        if (ok) {
            Result.success(ByteArray(0))
        } else {
            Result.failure(IOException("Failed to write raw packet to native L2CAP socket"))
        }
    }

    fun markConnected(deviceName: String?, address: String?) {
        _state.update {
            it.copy(
                connectionStatus = ConnectionStatus.CONNECTED,
                protocolName = displayName,
                backendId = id,
                deviceName = deviceName ?: it.deviceName,
                deviceAddress = address ?: it.deviceAddress,
                chipName = it.chipName ?: "Apple H-Series",
                capabilities = FULL_CAPABILITIES
            )
        }
    }

    fun markDisconnected() {
        _state.update {
            EarbudState(
                protocolName = displayName,
                backendId = id,
                connectionStatus = ConnectionStatus.DISCONNECTED,
                capabilities = emptySet()
            )
        }
    }

    fun updateBatteryFromNative(batteryList: List<Battery>) {
        val left = batteryList.find { it.component == BatteryComponent.LEFT }
        val right = batteryList.find { it.component == BatteryComponent.RIGHT }
        val caseBatt = batteryList.find { it.component == BatteryComponent.CASE }
        _state.update { current ->
            current.copy(
                leftBattery = left?.takeIf { it.status != BatteryStatus.DISCONNECTED }?.level?.coerceIn(0, 100),
                rightBattery = right?.takeIf { it.status != BatteryStatus.DISCONNECTED }?.level?.coerceIn(0, 100),
                caseBattery = caseBatt?.takeIf { it.status != BatteryStatus.DISCONNECTED }?.level?.coerceIn(0, 100),
                leftCharging = left?.status == BatteryStatus.CHARGING || left?.status == BatteryStatus.OPTIMIZED_CHARGING,
                rightCharging = right?.status == BatteryStatus.CHARGING || right?.status == BatteryStatus.OPTIMIZED_CHARGING,
                caseCharging = caseBatt?.status == BatteryStatus.CHARGING || caseBatt?.status == BatteryStatus.OPTIMIZED_CHARGING,
                connectionStatus = if (host.isNativeSocketConnected()) ConnectionStatus.CONNECTED else current.connectionStatus,
                capabilities = if (host.isNativeSocketConnected()) FULL_CAPABILITIES else current.capabilities
            )
        }
    }

    fun updateEarDetectionFromNative(leftInEar: Boolean, rightInEar: Boolean) {
        _state.update {
            it.copy(
                leftInEar = leftInEar,
                rightInEar = rightInEar
            )
        }
    }

    fun updateAncFromNative(aapModeValue: Int) {
        _state.update {
            it.copy(ancMode = AncMode.fromAapValue(aapModeValue))
        }
    }

    fun updateDeviceInfoFromNative(name: String?, model: String?, firmware: String?) {
        _state.update {
            it.copy(
                deviceName = name?.takeIf { n -> n.isNotBlank() } ?: it.deviceName,
                chipName = model?.takeIf { m -> m.isNotBlank() } ?: it.chipName,
                firmwareVersion = firmware?.takeIf { f -> f.isNotBlank() } ?: it.firmwareVersion
            )
        }
    }
}
