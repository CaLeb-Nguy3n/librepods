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
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.kavishdevar.librepods.protocol.AncMode
import me.kavishdevar.librepods.protocol.BackendIds
import me.kavishdevar.librepods.protocol.BluetoothPermissionHelper
import me.kavishdevar.librepods.protocol.ConnectionStatus
import me.kavishdevar.librepods.protocol.DeviceCapability
import me.kavishdevar.librepods.protocol.EarbudBackend
import me.kavishdevar.librepods.protocol.EarbudState
import me.kavishdevar.librepods.protocol.GattCharacteristicInfo
import me.kavishdevar.librepods.protocol.GattServiceInfo
import me.kavishdevar.librepods.protocol.GenericGattProfile
import me.kavishdevar.librepods.protocol.GenericGattProfileStore
import me.kavishdevar.librepods.protocol.ProbeResult
import me.kavishdevar.librepods.protocol.ProtocolDebugBus
import java.io.IOException
import java.util.UUID

/**
 * JSON-profile driven BLE GATT driver for Huilian, Jerry (JL), Bluetrum, and custom
 * AirPods clone/rep earbuds. Discovers GATT services/characteristics, maps profile commands,
 * and also reads standard BLE Battery Service (0x180F / 0x2A19) if available.
 */
class GenericGattBackend(
    private val context: Context,
    private val sharedPreferences: SharedPreferences
) : EarbudBackend {

    companion object {
        private const val TAG = "GenericGattBackend"
        private val STANDARD_BATTERY_SERVICE_UUID: UUID =
            UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
        private val STANDARD_BATTERY_LEVEL_CHAR_UUID: UUID =
            UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")
        private val CCCD_UUID: UUID =
            UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        private const val CONNECT_DISCOVER_TIMEOUT_MS = 5000L
        private const val RAW_REPLY_TIMEOUT_MS = 2000L

        fun describeProperties(props: Int): List<String> = buildList {
            if ((props and BluetoothGattCharacteristic.PROPERTY_READ) != 0) add("READ")
            if ((props and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) add("WRITE")
            if ((props and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) add("WRITE_NO_RSP")
            if ((props and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0) add("NOTIFY")
            if ((props and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0) add("INDICATE")
        }
    }

    override val id: String = BackendIds.GENERIC_GATT
    override val displayName: String = "Generic GATT"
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

    private var bluetoothGatt: BluetoothGatt? = null
    private var activeProfile: GenericGattProfile? = null
    private var writeCharacteristic: BluetoothGattCharacteristic? = null
    private var notifyCharacteristic: BluetoothGattCharacteristic? = null
    private var pendingNotifyReply: CompletableDeferred<ByteArray>? = null

    override suspend fun probe(device: BluetoothDevice): ProbeResult = withContext(Dispatchers.IO) {
        if (!BluetoothPermissionHelper.hasConnectPermission(context)) {
            return@withContext ProbeResult.Unsupported("BLUETOOTH_CONNECT permission not granted")
        }
        val profiles = GenericGattProfileStore.loadAllProfiles(context, sharedPreferences)
        ProbeResult.Supported(
            confidence = 45,
            reason = "BLE GATT discovery (${profiles.size} profile(s) loaded)"
        )
    }

    @SuppressLint("MissingPermission")
    override suspend fun connect(device: BluetoothDevice): Result<Unit> = withContext(Dispatchers.IO) {
        if (!BluetoothPermissionHelper.hasConnectPermission(context)) {
            return@withContext Result.failure(SecurityException("BLUETOOTH_CONNECT permission required"))
        }

        disconnect()
        val profiles = GenericGattProfileStore.loadAllProfiles(context, sharedPreferences)
        val deviceName = BluetoothPermissionHelper.safeDeviceName(context, device) ?: "BLE Earbuds"

        _state.update {
            it.copy(
                connectionStatus = ConnectionStatus.CONNECTING,
                protocolName = displayName,
                backendId = id,
                deviceName = deviceName,
                deviceAddress = device.address
            )
        }

        val discovered = CompletableDeferred<Boolean>()

        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    ProtocolDebugBus.log("INFO", displayName, "GATT connected to $deviceName; discovering services...")
                    try {
                        gatt.discoverServices()
                    } catch (e: SecurityException) {
                        discovered.complete(false)
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    discovered.complete(false)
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
                    discovered.complete(false)
                    return
                }

                // Publish full GATT service tree to ProtocolDebugBus for inspection
                val serviceInfos = gatt.services.map { svc ->
                    GattServiceInfo(
                        uuid = svc.uuid.toString(),
                        characteristics = svc.characteristics.map { ch ->
                            val props = ch.properties
                            GattCharacteristicInfo(
                                serviceUuid = svc.uuid.toString(),
                                uuid = ch.uuid.toString(),
                                properties = describeProperties(props),
                                canRead = (props and BluetoothGattCharacteristic.PROPERTY_READ) != 0,
                                canWrite = (props and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0,
                                canNotify = (props and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE)) != 0
                            )
                        }
                    )
                }
                ProtocolDebugBus.updateGattServices(serviceInfos)
                ProtocolDebugBus.log("INFO", displayName, "Discovered ${serviceInfos.size} GATT service(s)")

                // Match against loaded JSON profiles
                val matched = profiles.firstOrNull { profile ->
                    val svc = gatt.getService(profile.serviceUuid)
                    svc?.getCharacteristic(profile.writeCharUuid) != null
                }

                val stdBatteryChar = gatt.getService(STANDARD_BATTERY_SERVICE_UUID)
                    ?.getCharacteristic(STANDARD_BATTERY_LEVEL_CHAR_UUID)

                if (matched == null && stdBatteryChar == null) {
                    ProtocolDebugBus.log("WARN", displayName, "No matching JSON profile or BLE Battery Service found")
                    discovered.complete(false)
                    return
                }

                activeProfile = matched
                val caps = mutableSetOf<DeviceCapability>()

                if (matched != null) {
                    val svc = gatt.getService(matched.serviceUuid)
                    writeCharacteristic = svc?.getCharacteristic(matched.writeCharUuid)
                    notifyCharacteristic = matched.notifyCharUuid?.let { svc?.getCharacteristic(it) }
                    if (!matched.ancOnHex.isNullOrBlank() || !matched.ancOffHex.isNullOrBlank()) {
                        caps.add(DeviceCapability.ANC_CONTROL)
                    }
                    if (!matched.transparencyHex.isNullOrBlank()) {
                        caps.add(DeviceCapability.TRANSPARENCY_CONTROL)
                    }
                    if (!matched.readBatteryHex.isNullOrBlank()) {
                        caps.add(DeviceCapability.BATTERY_READ)
                    }
                    notifyCharacteristic?.let { enableNotifications(gatt, it) }
                }

                if (stdBatteryChar != null) {
                    caps.add(DeviceCapability.BATTERY_READ)
                    try {
                        gatt.readCharacteristic(stdBatteryChar)
                    } catch (_: SecurityException) {
                    }
                }

                _state.update { current ->
                    current.copy(
                        connectionStatus = ConnectionStatus.CONNECTED,
                        protocolName = matched?.profileName ?: displayName,
                        backendId = id,
                        deviceName = deviceName,
                        deviceAddress = device.address,
                        chipName = matched?.chipVendor ?: "BLE GATT Device",
                        capabilities = caps
                    )
                }

                discovered.complete(true)
            }

            override fun onCharacteristicRead(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray,
                status: Int
            ) {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    handleCharacteristicData(characteristic.uuid, value)
                }
            }

            @Suppress("DEPRECATION")
            override fun onCharacteristicRead(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int
            ) {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    characteristic.value?.let { handleCharacteristicData(characteristic.uuid, it) }
                }
            }

            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray
            ) {
                handleCharacteristicData(characteristic.uuid, value)
            }

            @Suppress("DEPRECATION")
            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic
            ) {
                characteristic.value?.let { handleCharacteristicData(characteristic.uuid, it) }
            }
        }

        return@withContext try {
            bluetoothGatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            val ok = withTimeoutOrNull(CONNECT_DISCOVER_TIMEOUT_MS) { discovered.await() } ?: false
            if (!ok) {
                disconnect()
                Result.failure(IOException("GATT service discovery failed or no profile matched"))
            } else {
                // Trigger profile battery query if configured
                activeProfile?.readBatteryHex?.let { hex ->
                    ProtocolDebugBus.parseHexString(hex)?.let { bytes ->
                        writeToActiveCharacteristic(bytes)
                    }
                }
                Result.success(Unit)
            }
        } catch (e: SecurityException) {
            disconnect()
            Result.failure(e)
        } catch (e: Exception) {
            disconnect()
            Result.failure(e)
        }
    }

    @SuppressLint("MissingPermission")
    private fun enableNotifications(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
        try {
            gatt.setCharacteristicNotification(characteristic, true)
            val cccd = characteristic.getDescriptor(CCCD_UUID) ?: return
            val value = if ((characteristic.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0) {
                BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            } else {
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeDescriptor(cccd, value)
            } else {
                @Suppress("DEPRECATION")
                cccd.value = value
                @Suppress("DEPRECATION")
                gatt.writeDescriptor(cccd)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed enabling GATT notification: ${e.message}")
        }
    }

    private fun handleCharacteristicData(charUuid: UUID, data: ByteArray) {
        ProtocolDebugBus.log("RX", "$displayName ($charUuid)", ProtocolDebugBus.formatBytesHex(data))
        pendingNotifyReply?.complete(data)

        if (charUuid == STANDARD_BATTERY_LEVEL_CHAR_UUID && data.isNotEmpty()) {
            val pct = (data[0].toInt() and 0xFF).coerceIn(0, 100)
            _state.update {
                it.copy(
                    leftBattery = pct,
                    rightBattery = pct,
                    capabilities = it.capabilities + DeviceCapability.BATTERY_READ
                )
            }
        }
    }

    override suspend fun setAncMode(mode: AncMode): Result<Unit> = withContext(Dispatchers.IO) {
        val profile = activeProfile
            ?: return@withContext Result.failure(UnsupportedOperationException("No GATT JSON profile active"))
        val hexCommand = when (mode) {
            AncMode.OFF -> profile.ancOffHex
            AncMode.NOISE_CANCELLATION -> profile.ancOnHex
            AncMode.TRANSPARENCY -> profile.transparencyHex
            AncMode.ADAPTIVE -> profile.ancOnHex
        } ?: return@withContext Result.failure(UnsupportedOperationException("ANC mode $mode not mapped in ${profile.profileName}"))

        val bytes = ProtocolDebugBus.parseHexString(hexCommand)
            ?: return@withContext Result.failure(IllegalArgumentException("Invalid hex command: $hexCommand"))

        val written = writeToActiveCharacteristic(bytes)
        if (written) {
            _state.update { it.copy(ancMode = mode) }
            Result.success(Unit)
        } else {
            Result.failure(IOException("Failed writing ANC command to GATT characteristic"))
        }
    }

    override suspend fun sendRawCommand(payload: ByteArray): Result<ByteArray> = withContext(Dispatchers.IO) {
        val reply = CompletableDeferred<ByteArray>()
        pendingNotifyReply = reply
        val ok = writeToActiveCharacteristic(payload)
        if (!ok) {
            pendingNotifyReply = null
            return@withContext Result.failure(IOException("Failed writing raw command to GATT characteristic"))
        }
        val received = withTimeoutOrNull(RAW_REPLY_TIMEOUT_MS) { reply.await() } ?: ByteArray(0)
        pendingNotifyReply = null
        Result.success(received)
    }

    @SuppressLint("MissingPermission")
    private fun writeToActiveCharacteristic(payload: ByteArray): Boolean {
        val gatt = bluetoothGatt ?: return false
        val char = writeCharacteristic ?: return false
        return try {
            ProtocolDebugBus.log("TX", "$displayName (${char.uuid})", ProtocolDebugBus.formatBytesHex(payload))
            val writeType = if ((char.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            } else {
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeCharacteristic(char, payload, writeType) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                char.writeType = writeType
                @Suppress("DEPRECATION")
                char.value = payload
                @Suppress("DEPRECATION")
                gatt.writeCharacteristic(char)
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "SecurityException writing GATT characteristic: ${e.message}")
            false
        } catch (e: Exception) {
            Log.e(TAG, "Error writing GATT characteristic: ${e.message}")
            false
        }
    }

    @SuppressLint("MissingPermission")
    override suspend fun disconnect() = withContext(Dispatchers.IO) {
        pendingNotifyReply?.cancel()
        pendingNotifyReply = null
        try {
            bluetoothGatt?.disconnect()
            bluetoothGatt?.close()
        } catch (_: Exception) {
        }
        bluetoothGatt = null
        activeProfile = null
        writeCharacteristic = null
        notifyCharacteristic = null
        _state.update {
            EarbudState(
                protocolName = displayName,
                backendId = id,
                connectionStatus = ConnectionStatus.DISCONNECTED,
                capabilities = emptySet()
            )
        }
    }
}
