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

import me.kavishdevar.librepods.data.Battery
import me.kavishdevar.librepods.data.BatteryComponent
import me.kavishdevar.librepods.data.BatteryStatus

enum class DeviceCapability {
    BATTERY_READ,
    EAR_DETECTION,
    ANC_CONTROL,
    TRANSPARENCY_CONTROL,
    EQ_CONTROL,
    RENAME,
    SPATIAL_AUDIO,
    FIRMWARE_INFO
}

enum class AncMode {
    OFF,
    NOISE_CANCELLATION,
    TRANSPARENCY,
    ADAPTIVE;

    fun toAapValue(): Int = when (this) {
        OFF -> 1
        NOISE_CANCELLATION -> 2
        TRANSPARENCY -> 3
        ADAPTIVE -> 4
    }

    companion object {
        fun fromAapValue(value: Int): AncMode = when (value) {
            1 -> OFF
            2 -> NOISE_CANCELLATION
            3 -> TRANSPARENCY
            4 -> ADAPTIVE
            else -> OFF
        }
    }
}

enum class ConnectionStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    FALLBACK_ACTIVE
}

data class EarbudState(
    val leftBattery: Int? = null,
    val rightBattery: Int? = null,
    val caseBattery: Int? = null,
    val leftCharging: Boolean = false,
    val rightCharging: Boolean = false,
    val caseCharging: Boolean = false,
    val lidOpen: Boolean = false,
    val leftInEar: Boolean = false,
    val rightInEar: Boolean = false,
    val ancMode: AncMode = AncMode.OFF,
    val connectionStatus: ConnectionStatus = ConnectionStatus.DISCONNECTED,
    val protocolName: String = "",
    val backendId: String = "",
    val deviceName: String? = null,
    val deviceAddress: String? = null,
    val chipName: String? = null,
    val firmwareVersion: String? = null,
    val capabilities: Set<DeviceCapability> = emptySet()
) {
    val isConnected: Boolean
        get() = connectionStatus == ConnectionStatus.CONNECTED ||
            connectionStatus == ConnectionStatus.FALLBACK_ACTIVE

    fun toLegacyBatteryList(): List<Battery> {
        val left = Battery(
            component = BatteryComponent.LEFT,
            level = leftBattery?.coerceIn(0, 100) ?: 0,
            status = when {
                leftBattery == null -> BatteryStatus.DISCONNECTED
                leftCharging -> BatteryStatus.CHARGING
                else -> BatteryStatus.NOT_CHARGING
            }
        )
        val right = Battery(
            component = BatteryComponent.RIGHT,
            level = rightBattery?.coerceIn(0, 100) ?: 0,
            status = when {
                rightBattery == null -> BatteryStatus.DISCONNECTED
                rightCharging -> BatteryStatus.CHARGING
                else -> BatteryStatus.NOT_CHARGING
            }
        )
        val caseBatt = Battery(
            component = BatteryComponent.CASE,
            level = caseBattery?.coerceIn(0, 100) ?: 0,
            status = when {
                caseBattery == null -> BatteryStatus.DISCONNECTED
                caseCharging -> BatteryStatus.CHARGING
                else -> BatteryStatus.NOT_CHARGING
            }
        )
        return listOf(left, right, caseBatt)
    }
}

sealed class ProbeResult {
    data class Supported(val confidence: Int, val reason: String = "") : ProbeResult()
    data class Unsupported(val reason: String = "") : ProbeResult()
}

enum class ProtocolMode(val prefValue: String, val displayName: String, val description: String) {
    AUTO(
        prefValue = "auto",
        displayName = "Auto (Smart Fallback)",
        description = "Automatically picks the best protocol and falls back safely"
    ),
    APPLE_AAP_STRICT(
        prefValue = "apple_aap_strict",
        displayName = "AAP Native",
        description = "Original Apple L2CAP/AAP protocol for genuine AirPods"
    ),
    APPLE_AAP_TOLERANT(
        prefValue = "apple_aap_tolerant",
        displayName = "AAP Tolerant",
        description = "Lenient AAP protocol for high-end AirPods clones"
    ),
    AIROHA_RACE(
        prefValue = "airoha_race",
        displayName = "Airoha RACE",
        description = "RACE protocol over SPP/GATT for Airoha 1562/1563/1571 chips"
    ),
    GENERIC_GATT(
        prefValue = "generic_gatt",
        displayName = "Generic GATT",
        description = "JSON-profile BLE GATT driver for Huilian / JL / Bluetrum"
    ),
    BLE_CONTINUITY(
        prefValue = "ble_continuity",
        displayName = "BLE Continuity",
        description = "Universal non-root BLE broadcast monitor (0x004C)"
    );

    companion object {
        fun fromPrefValue(value: String?): ProtocolMode =
            entries.find { it.prefValue == value } ?: AUTO
    }
}

object BackendIds {
    const val APPLE_AAP_STRICT = "apple_aap_strict"
    const val APPLE_AAP_TOLERANT = "apple_aap_tolerant"
    const val AIROHA_RACE = "airoha_race"
    const val GENERIC_GATT = "generic_gatt"
    const val BLE_CONTINUITY = "ble_continuity"
}
