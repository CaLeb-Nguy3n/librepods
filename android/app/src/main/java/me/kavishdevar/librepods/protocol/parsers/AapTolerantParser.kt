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

package me.kavishdevar.librepods.protocol.parsers

import me.kavishdevar.librepods.protocol.AncMode

/**
 * Tolerant Apple Accessory Protocol (AAP) packet parser and builder for high-end
 * AirPods clone/rep chips that emulate AAP with non-standard packet lengths,
 * truncated metadata, or missing optional opcodes.
 *
 * Pure Kotlin (no Android framework dependencies) for JVM unit testing.
 */
object AapTolerantParser {

    val HEADER = byteArrayOf(0x04, 0x00, 0x04, 0x00)

    const val OPCODE_BATTERY: Byte = 0x04
    const val OPCODE_EAR_DETECTION: Byte = 0x06
    const val OPCODE_CONTROL_COMMAND: Byte = 0x09
    const val OPCODE_REQUEST_NOTIFICATIONS: Byte = 0x0F
    const val OPCODE_INFORMATION: Byte = 0x1D
    const val OPCODE_SET_FEATURE_FLAGS: Byte = 0x4D

    const val CTRL_LISTENING_MODE: Byte = 0x0D
    const val CTRL_EAR_DETECTION_CONFIG: Byte = 0x0A
    const val CTRL_CONVERSATION_DETECT: Byte = 0x28

    sealed class ParsedAapEvent {
        data class BatteryUpdate(
            val leftLevel: Int?,
            val leftCharging: Boolean,
            val rightLevel: Int?,
            val rightCharging: Boolean,
            val caseLevel: Int?,
            val caseCharging: Boolean
        ) : ParsedAapEvent()

        data class EarDetectionUpdate(
            val leftInEar: Boolean,
            val rightInEar: Boolean
        ) : ParsedAapEvent()

        data class ControlCommandUpdate(
            val identifier: Byte,
            val value: ByteArray,
            val ancMode: AncMode?
        ) : ParsedAapEvent() {
            override fun equals(other: Any?): Boolean {
                if (this === other) return true
                if (other !is ControlCommandUpdate) return false
                return identifier == other.identifier &&
                    value.contentEquals(other.value) &&
                    ancMode == other.ancMode
            }

            override fun hashCode(): Int {
                var result = identifier.toInt()
                result = 31 * result + value.contentHashCode()
                result = 31 * result + (ancMode?.hashCode() ?: 0)
                return result
            }
        }

        data class DeviceInfoUpdate(
            val name: String?,
            val modelNumber: String?,
            val manufacturer: String?,
            val serialNumber: String?,
            val firmwareVersion: String?
        ) : ParsedAapEvent()

        data class IgnoredPacket(
            val opcode: Byte,
            val reason: String
        ) : ParsedAapEvent()
    }

    /**
     * Finds the start offset of the `04 00 04 00` AAP header (allowing up to 4 leading bytes
     * of transport framing on non-standard rep stacks).
     */
    fun findHeaderOffset(packet: ByteArray): Int {
        val maxSearch = minOf(4, packet.size - 4)
        for (i in 0..maxSearch) {
            if (packet[i] == 0x04.toByte() &&
                packet[i + 1] == 0x00.toByte() &&
                packet[i + 2] == 0x04.toByte() &&
                packet[i + 3] == 0x00.toByte()
            ) {
                return i
            }
        }
        return -1
    }

    fun parsePacket(raw: ByteArray): ParsedAapEvent? {
        if (raw.size < 6) return null
        val headerOffset = findHeaderOffset(raw)
        if (headerOffset < 0) return null

        val packet = if (headerOffset == 0) raw else raw.copyOfRange(headerOffset, raw.size)
        if (packet.size < 6) return null

        return when (val opcode = packet[4]) {
            OPCODE_BATTERY -> parseBatteryTolerant(packet)
            OPCODE_EAR_DETECTION -> parseEarDetectionTolerant(packet)
            OPCODE_CONTROL_COMMAND -> parseControlCommandTolerant(packet)
            OPCODE_INFORMATION -> parseDeviceInfoTolerant(packet)
            else -> ParsedAapEvent.IgnoredPacket(opcode, "Unsupported or optional opcode 0x%02X".format(opcode))
        }
    }

    /**
     * Tolerates battery packets with 1, 2, or 3 battery entries (e.g. 12, 17, or 22+ bytes)
     * instead of rejecting anything != 22 bytes.
     */
    fun parseBatteryTolerant(packet: ByteArray): ParsedAapEvent.BatteryUpdate? {
        if (packet.size < 12) return null
        val declaredCount = packet[6].toInt() and 0xFF
        val availableEntries = (packet.size - 7) / 5
        val count = if (declaredCount in 1..4) minOf(declaredCount, availableEntries) else availableEntries
        if (count <= 0) return null

        var leftLevel: Int? = null
        var leftCharging = false
        var rightLevel: Int? = null
        var rightCharging = false
        var caseLevel: Int? = null
        var caseCharging = false

        for (i in 0 until count) {
            val base = 7 + i * 5
            if (base + 3 >= packet.size) break
            val component = packet[base].toInt() and 0xFF
            val rawLevel = packet[base + 2].toInt() and 0xFF
            val status = packet[base + 3].toInt() and 0xFF

            val disconnected = status == 4 || rawLevel == 0xFF || rawLevel > 100
            val level = if (disconnected) null else rawLevel.coerceIn(0, 100)
            val charging = !disconnected && (status == 1 || status == 5)

            when (component) {
                4 -> { // LEFT
                    leftLevel = level
                    leftCharging = charging
                }
                2 -> { // RIGHT
                    rightLevel = level
                    rightCharging = charging
                }
                8 -> { // CASE
                    caseLevel = level
                    caseCharging = charging
                }
            }
        }

        return ParsedAapEvent.BatteryUpdate(
            leftLevel = leftLevel,
            leftCharging = leftCharging,
            rightLevel = rightLevel,
            rightCharging = rightCharging,
            caseLevel = caseLevel,
            caseCharging = caseCharging
        )
    }

    fun parseEarDetectionTolerant(packet: ByteArray): ParsedAapEvent.EarDetectionUpdate? {
        if (packet.size < 8) return null
        val leftInEar = packet[6] == 0x00.toByte()
        val rightInEar = packet[7] == 0x00.toByte()
        return ParsedAapEvent.EarDetectionUpdate(
            leftInEar = leftInEar,
            rightInEar = rightInEar
        )
    }

    fun parseControlCommandTolerant(packet: ByteArray): ParsedAapEvent.ControlCommandUpdate? {
        // Header(4) + Opcode(1) + 0x00(1) + Identifier(1) + at least 1 value byte = 8 bytes minimum
        if (packet.size < 8) return null
        val identifier = packet[6]
        val valueEnd = minOf(packet.size, 11)
        val rawValue = packet.copyOfRange(7, valueEnd)
        val trimmed = rawValue.dropLastWhile { it == 0x00.toByte() }.toByteArray()
        val value = if (trimmed.isEmpty()) byteArrayOf(rawValue[0]) else trimmed
        val ancMode = if (identifier == CTRL_LISTENING_MODE) {
            val modeCode = value[0].toInt() and 0xFF
            if (modeCode in 1..4) AncMode.fromAapValue(modeCode) else null
        } else {
            null
        }
        return ParsedAapEvent.ControlCommandUpdate(
            identifier = identifier,
            value = value,
            ancMode = ancMode
        )
    }

    /**
     * Safely parses null-terminated ASCII/UTF-8 strings from an AAP Information packet,
     * tolerating truncated metadata or missing serial/firmware fields.
     */
    fun parseDeviceInfoTolerant(packet: ByteArray): ParsedAapEvent.DeviceInfoUpdate? {
        if (packet.size <= 6) return null
        val payload = packet.copyOfRange(6, packet.size)
        val strings = mutableListOf<String>()

        var index = 0
        // Skip initial non-text prefix bytes until first 0x00 if present
        while (index < payload.size && payload[index] != 0x00.toByte()) {
            index++
        }
        while (index < payload.size) {
            while (index < payload.size && payload[index] == 0x00.toByte()) index++
            if (index >= payload.size) break
            val start = index
            while (index < payload.size && payload[index] != 0x00.toByte()) index++
            val candidate = payload.copyOfRange(start, index).decodeToString().trim()
            if (candidate.isNotEmpty() && candidate.all { it.code in 0x20..0x7E }) {
                strings.add(candidate)
            }
        }

        // Standard Apple info packets often have a short 1-2 byte header token before the device name
        val cleanStrings = if (strings.size >= 2 && strings[0].length <= 2 && strings[1].length >= 3) {
            strings.drop(1)
        } else {
            strings
        }

        if (cleanStrings.isEmpty()) return null

        return ParsedAapEvent.DeviceInfoUpdate(
            name = cleanStrings.getOrNull(0),
            modelNumber = cleanStrings.getOrNull(1),
            manufacturer = cleanStrings.getOrNull(2),
            serialNumber = cleanStrings.getOrNull(3),
            firmwareVersion = cleanStrings.getOrNull(10)
                ?: cleanStrings.getOrNull(4)
                ?: cleanStrings.getOrNull(5)
        )
    }

    fun buildHandshakePacket(): ByteArray = byteArrayOf(
        0x00, 0x00, 0x04, 0x00,
        0x01, 0x00, 0x02, 0x00,
        0x00, 0x00, 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00
    )

    fun buildNotificationRequestPacket(): ByteArray =
        HEADER + byteArrayOf(OPCODE_REQUEST_NOTIFICATIONS, 0x00, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())

    fun buildFeatureFlagsPacket(): ByteArray =
        HEADER + byteArrayOf(OPCODE_SET_FEATURE_FLAGS, 0x00, 0xD7.toByte(), 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00)

    fun buildAncCommandPacket(mode: AncMode): ByteArray =
        HEADER + byteArrayOf(
            OPCODE_CONTROL_COMMAND,
            0x00,
            CTRL_LISTENING_MODE,
            mode.toAapValue().toByte(),
            0x00,
            0x00,
            0x00
        )
}
