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

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class BleCaptureFrame(
    val address: String,
    val deviceName: String?,
    val rssi: Int,
    val manufacturerId: Int,
    val rawHex: String,
    val parsedSummary: String,
    val timestampMs: Long = System.currentTimeMillis()
)

data class GattCharacteristicInfo(
    val serviceUuid: String,
    val uuid: String,
    val properties: List<String>,
    val canRead: Boolean,
    val canWrite: Boolean,
    val canNotify: Boolean
)

data class GattServiceInfo(
    val uuid: String,
    val characteristics: List<GattCharacteristicInfo>
)

data class NearbyBleDevice(
    val address: String,
    val name: String?,
    val rssi: Int,
    val connectable: Boolean,
    val serviceUuids: List<String>,
    val manufacturerIds: List<Int>,
    val lastSeenMs: Long = System.currentTimeMillis()
)

data class ProtocolLogEntry(
    val timestampMs: Long = System.currentTimeMillis(),
    val direction: String,
    val source: String,
    val message: String
)

object ProtocolDebugBus {
    private const val MAX_BLE_FRAMES = 60
    private const val MAX_LOGS = 200

    private val _bleFrames = MutableStateFlow<List<BleCaptureFrame>>(emptyList())
    val bleFrames: StateFlow<List<BleCaptureFrame>> = _bleFrames.asStateFlow()

    private val _sdpUuids = MutableStateFlow<List<String>>(emptyList())
    val sdpUuids: StateFlow<List<String>> = _sdpUuids.asStateFlow()

    private val _gattServices = MutableStateFlow<List<GattServiceInfo>>(emptyList())
    val gattServices: StateFlow<List<GattServiceInfo>> = _gattServices.asStateFlow()

    private val _nearbyBleDevices = MutableStateFlow<List<NearbyBleDevice>>(emptyList())
    val nearbyBleDevices: StateFlow<List<NearbyBleDevice>> = _nearbyBleDevices.asStateFlow()

    private val _logs = MutableStateFlow<List<ProtocolLogEntry>>(emptyList())
    val logs: StateFlow<List<ProtocolLogEntry>> = _logs.asStateFlow()

    private val _capturePaused = MutableStateFlow(false)
    val capturePaused: StateFlow<Boolean> = _capturePaused.asStateFlow()

    fun setCapturePaused(paused: Boolean) {
        _capturePaused.value = paused
    }

    fun recordBleFrame(frame: BleCaptureFrame) {
        if (_capturePaused.value) return
        _bleFrames.update { current ->
            val withoutSame = current.filterNot {
                it.address == frame.address && it.rawHex == frame.rawHex
            }
            (listOf(frame) + withoutSame).take(MAX_BLE_FRAMES)
        }
    }

    fun updateSdpUuids(uuids: List<String>) {
        _sdpUuids.value = uuids.distinct()
    }

    fun updateGattServices(services: List<GattServiceInfo>) {
        _gattServices.value = services
    }

    fun recordNearbyBleDevice(device: NearbyBleDevice) {
        _nearbyBleDevices.update { current ->
            val filtered = current.filterNot { it.address == device.address }
            (listOf(device) + filtered)
                .sortedByDescending { it.rssi }
                .take(40)
        }
    }

    fun clearNearbyBleDevices() {
        _nearbyBleDevices.value = emptyList()
    }

    fun log(direction: String, source: String, message: String) {
        _logs.update { current ->
            (listOf(ProtocolLogEntry(direction = direction, source = source, message = message)) + current)
                .take(MAX_LOGS)
        }
    }

    fun clearBleFrames() {
        _bleFrames.value = emptyList()
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    fun formatBytesHex(bytes: ByteArray): String =
        bytes.joinToString(" ") { "%02X".format(it) }

    fun parseHexString(hex: String): ByteArray? {
        val cleaned = hex.replace(Regex("[^0-9A-Fa-f]"), "")
        if (cleaned.isEmpty() || cleaned.length % 2 != 0) return null
        return try {
            ByteArray(cleaned.length / 2) { index ->
                cleaned.substring(index * 2, index * 2 + 2).toInt(16).toByte()
            }
        } catch (_: Exception) {
            null
        }
    }

    fun buildFullDebugReport(
        deviceInfo: String,
        activeState: EarbudState,
        targetDeviceName: String?,
        targetDeviceAddress: String?
    ): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        return buildString {
            appendLine("=== LibrePods Multi-Protocol Debug Report ===")
            appendLine("Generated: ${sdf.format(Date())}")
            appendLine(deviceInfo)
            appendLine()
            appendLine("--- Active Protocol State ---")
            appendLine("Backend: ${activeState.protocolName} (${activeState.backendId})")
            appendLine("Status: ${activeState.connectionStatus}")
            appendLine("Device: ${activeState.deviceName ?: targetDeviceName ?: "Unknown"} [${activeState.deviceAddress ?: targetDeviceAddress ?: "N/A"}]")
            appendLine("Chip: ${activeState.chipName ?: "Unknown"} | Firmware: ${activeState.firmwareVersion ?: "Unknown"}")
            appendLine("Battery: L=${activeState.leftBattery}% (chg=${activeState.leftCharging}), R=${activeState.rightBattery}% (chg=${activeState.rightCharging}), Case=${activeState.caseBattery}% (chg=${activeState.caseCharging})")
            appendLine("In-Ear: L=${activeState.leftInEar}, R=${activeState.rightInEar} | LidOpen=${activeState.lidOpen}")
            appendLine("ANC Mode: ${activeState.ancMode}")
            appendLine("Capabilities: ${activeState.capabilities.joinToString(", ") { it.name }}")
            appendLine()
            appendLine("--- Bluetooth Classic SDP UUIDs (${_sdpUuids.value.size}) ---")
            if (_sdpUuids.value.isEmpty()) {
                appendLine("(none scanned)")
            } else {
                _sdpUuids.value.forEach { appendLine("  - $it") }
            }
            appendLine()
            appendLine("--- BLE GATT Services (${_gattServices.value.size}) ---")
            if (_gattServices.value.isEmpty()) {
                appendLine("(none scanned)")
            } else {
                _gattServices.value.forEach { svc ->
                    appendLine("  Service: ${svc.uuid}")
                    svc.characteristics.forEach { ch ->
                        appendLine("    Char: ${ch.uuid} [${ch.properties.joinToString("|")}]")
                    }
                }
            }
            appendLine()
            appendLine("--- Nearby BLE Devices (${_nearbyBleDevices.value.size}) ---")
            if (_nearbyBleDevices.value.isEmpty()) {
                appendLine("(none scanned)")
            } else {
                _nearbyBleDevices.value.take(20).forEach { dev ->
                    val mfg = dev.manufacturerIds.joinToString(",") { "0x%04X".format(it) }
                    val svcs = dev.serviceUuids.joinToString(",")
                    appendLine("  ${dev.address} (${dev.name ?: "?"}) RSSI=${dev.rssi}dBm conn=${dev.connectable} mfg=[$mfg] svcs=[$svcs]")
                }
            }
            appendLine()
            appendLine("--- Captured BLE 0x004C Frames (${_bleFrames.value.size}) ---")
            if (_bleFrames.value.isEmpty()) {
                appendLine("(none captured)")
            } else {
                _bleFrames.value.take(25).forEach { frame ->
                    appendLine("  [${sdf.format(Date(frame.timestampMs))}] ${frame.address} (${frame.deviceName ?: "?"}) RSSI=${frame.rssi}dBm")
                    appendLine("    HEX: ${frame.rawHex}")
                    if (frame.parsedSummary.isNotBlank()) {
                        appendLine("    PARSED: ${frame.parsedSummary}")
                    }
                }
            }
            appendLine()
            appendLine("--- Protocol TX/RX & Event Logs (${_logs.value.size}) ---")
            _logs.value.take(50).forEach { entry ->
                appendLine("  [${sdf.format(Date(entry.timestampMs))}] [${entry.direction}] (${entry.source}) ${entry.message}")
            }
        }
    }
}
