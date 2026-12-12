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
 * Pure Kotlin codec for Airoha RACE (Remote Access Control Engine) protocol
 * used by Airoha / Tiger (Hổ Vằn) AB1562, AB1563, AB1571 series chips.
 *
 * Frame layout:
 *  [0]     HEAD    = 0x05
 *  [1]     TYPE    = 0x5A (CMD w/ resp), 0x5C (CMD no resp), 0x5B (RESP), 0x5D (IND)
 *  [2..3]  LENGTH  = uint16 Little-Endian (= 2 + payload.size)
 *  [4..5]  CMD_ID  = uint16 Little-Endian
 *  [6..]   PAYLOAD = (LENGTH - 2) bytes
 */
object RacePacketCodec {

    const val HEADER_BYTE: Byte = 0x05

    const val TYPE_CMD_EXPECT_RESPONSE: Byte = 0x5A
    const val TYPE_RESPONSE: Byte = 0x5B
    const val TYPE_CMD_NO_RESPONSE: Byte = 0x5C
    const val TYPE_INDICATION: Byte = 0x5D

    // Common Airoha RACE Command IDs
    const val CMD_GET_BATTERY: Int = 0x0CD6
    const val CMD_GET_DUAL_BATTERY: Int = 0x0CD7
    const val CMD_ANC_CONTROL: Int = 0x1200
    const val CMD_GET_SDK_INFO: Int = 0x1C00
    const val CMD_GET_BUILD_VERSION: Int = 0x1E08

    // Sub-commands for ANC_CONTROL (0x1200)
    const val ANC_EVENT_ON: Byte = 0x0A
    const val ANC_EVENT_OFF: Byte = 0x0B
    const val ANC_EVENT_GET_STATUS: Byte = 0x0C

    // ANC filter/mode identifiers used in Airoha DSP
    const val ANC_FILTER_ANC: Byte = 0x01
    const val ANC_FILTER_TRANSPARENCY: Byte = 0x09

    data class RacePacket(
        val type: Byte,
        val commandId: Int,
        val payload: ByteArray
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is RacePacket) return false
            return type == other.type &&
                commandId == other.commandId &&
                payload.contentEquals(other.payload)
        }

        override fun hashCode(): Int {
            var result = type.toInt()
            result = 31 * result + commandId
            result = 31 * result + payload.contentHashCode()
            return result
        }
    }

    data class RaceBatteryInfo(
        val leftBattery: Int? = null,
        val rightBattery: Int? = null,
        val caseBattery: Int? = null
    )

    fun encode(type: Byte, commandId: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        val lengthField = 2 + payload.size
        require(lengthField in 2..0xFFFF) { "RACE payload too large: ${payload.size}" }
        val frame = ByteArray(6 + payload.size)
        frame[0] = HEADER_BYTE
        frame[1] = type
        frame[2] = (lengthField and 0xFF).toByte()
        frame[3] = ((lengthField shr 8) and 0xFF).toByte()
        frame[4] = (commandId and 0xFF).toByte()
        frame[5] = ((commandId shr 8) and 0xFF).toByte()
        if (payload.isNotEmpty()) {
            System.arraycopy(payload, 0, frame, 6, payload.size)
        }
        return frame
    }

    fun decode(bytes: ByteArray): RacePacket? {
        if (bytes.size < 6) return null
        if (bytes[0] != HEADER_BYTE) return null

        val type = bytes[1]
        val lengthField = (bytes[2].toInt() and 0xFF) or ((bytes[3].toInt() and 0xFF) shl 8)
        if (lengthField < 2) return null

        val totalLength = 4 + lengthField
        if (bytes.size < totalLength) return null

        val commandId = (bytes[4].toInt() and 0xFF) or ((bytes[5].toInt() and 0xFF) shl 8)
        val payloadLen = lengthField - 2
        val payload = if (payloadLen > 0) {
            bytes.copyOfRange(6, 6 + payloadLen)
        } else {
            ByteArray(0)
        }

        return RacePacket(
            type = type,
            commandId = commandId,
            payload = payload
        )
    }

    /**
     * Extracts all complete RACE packets from a streaming byte buffer and returns
     * `(decodedPackets, leftoverBytes)`.
     */
    fun extractFrames(buffer: ByteArray): Pair<List<RacePacket>, ByteArray> {
        val packets = mutableListOf<RacePacket>()
        var offset = 0

        while (offset < buffer.size) {
            if (buffer[offset] != HEADER_BYTE) {
                offset++
                continue
            }
            if (buffer.size - offset < 6) {
                break
            }
            val lengthField = (buffer[offset + 2].toInt() and 0xFF) or
                ((buffer[offset + 3].toInt() and 0xFF) shl 8)
            if (lengthField < 2 || lengthField > 4096) {
                offset++
                continue
            }
            val totalLength = 4 + lengthField
            if (buffer.size - offset < totalLength) {
                break
            }
            val slice = buffer.copyOfRange(offset, offset + totalLength)
            val decoded = decode(slice)
            if (decoded != null) {
                packets.add(decoded)
                offset += totalLength
            } else {
                offset++
            }
        }

        val leftover = if (offset < buffer.size) {
            buffer.copyOfRange(offset, buffer.size)
        } else {
            ByteArray(0)
        }
        return packets to leftover
    }

    fun buildBatteryQuery(agentOrPartner: Byte = 0x00): ByteArray =
        encode(TYPE_CMD_EXPECT_RESPONSE, CMD_GET_BATTERY, byteArrayOf(agentOrPartner))

    fun buildFirmwareInfoQuery(): ByteArray =
        encode(TYPE_CMD_EXPECT_RESPONSE, CMD_GET_BUILD_VERSION)

    fun buildSdkInfoQuery(): ByteArray =
        encode(TYPE_CMD_EXPECT_RESPONSE, CMD_GET_SDK_INFO)

    fun buildAncStatusQuery(): ByteArray =
        encode(TYPE_CMD_EXPECT_RESPONSE, CMD_ANC_CONTROL, byteArrayOf(ANC_EVENT_GET_STATUS))

    fun buildSetAncMode(mode: AncMode): ByteArray {
        val payload = when (mode) {
            AncMode.OFF -> byteArrayOf(ANC_EVENT_OFF, 0x00)
            AncMode.NOISE_CANCELLATION -> byteArrayOf(ANC_EVENT_ON, ANC_FILTER_ANC, 0x01)
            AncMode.TRANSPARENCY -> byteArrayOf(ANC_EVENT_ON, ANC_FILTER_TRANSPARENCY, 0x02)
            AncMode.ADAPTIVE -> byteArrayOf(ANC_EVENT_ON, ANC_FILTER_ANC, 0x01)
        }
        return encode(TYPE_CMD_EXPECT_RESPONSE, CMD_ANC_CONTROL, payload)
    }

    /**
     * Parses Airoha battery response payloads:
     * - Single-channel (CMD 0x0CD6): `[status, channel(0=agent/L,1=partner/R,2=case), level]`
     * - Dual-channel (CMD 0x0CD7): `[status, leftLevel, rightLevel, (optional caseLevel)]`
     */
    fun parseBatteryResponse(packet: RacePacket): RaceBatteryInfo? {
        if (packet.commandId != CMD_GET_BATTERY && packet.commandId != CMD_GET_DUAL_BATTERY) {
            return null
        }
        val p = packet.payload
        if (p.size < 2) return null

        // Status byte 0x00 = success
        if (p[0] != 0x00.toByte()) return null

        return if (packet.commandId == CMD_GET_DUAL_BATTERY && p.size >= 3) {
            val left = (p[1].toInt() and 0xFF).takeIf { it in 0..100 }
            val right = (p[2].toInt() and 0xFF).takeIf { it in 0..100 }
            val caseBatt = if (p.size >= 4) (p[3].toInt() and 0xFF).takeIf { it in 0..100 } else null
            RaceBatteryInfo(leftBattery = left, rightBattery = right, caseBattery = caseBatt)
        } else if (p.size >= 3) {
            val channel = p[1].toInt() and 0xFF
            val level = (p[2].toInt() and 0xFF).takeIf { it in 0..100 }
            when (channel) {
                0x00 -> RaceBatteryInfo(leftBattery = level)
                0x01 -> RaceBatteryInfo(rightBattery = level)
                0x02 -> RaceBatteryInfo(caseBattery = level)
                else -> RaceBatteryInfo(leftBattery = level)
            }
        } else {
            val level = (p[1].toInt() and 0xFF).takeIf { it in 0..100 }
            RaceBatteryInfo(leftBattery = level)
        }
    }

    fun parseAncResponse(packet: RacePacket): AncMode? {
        if (packet.commandId != CMD_ANC_CONTROL) return null
        val p = packet.payload
        if (p.size < 2) return null
        // Format: [status, event/state, (optional filterId)]
        if (p[0] != 0x00.toByte()) return null
        return when (p[1]) {
            ANC_EVENT_OFF, 0x00.toByte() -> AncMode.OFF
            ANC_EVENT_ON -> {
                val filter = p.getOrNull(2)
                if (filter == ANC_FILTER_TRANSPARENCY) AncMode.TRANSPARENCY else AncMode.NOISE_CANCELLATION
            }
            ANC_EVENT_GET_STATUS -> {
                val enabled = p.getOrNull(2)?.toInt() ?: 0
                val filter = p.getOrNull(3)
                when {
                    enabled == 0 -> AncMode.OFF
                    filter == ANC_FILTER_TRANSPARENCY -> AncMode.TRANSPARENCY
                    else -> AncMode.NOISE_CANCELLATION
                }
            }
            else -> null
        }
    }

    fun parseFirmwareInfoString(packet: RacePacket): String? {
        if (packet.commandId != CMD_GET_BUILD_VERSION && packet.commandId != CMD_GET_SDK_INFO) {
            return null
        }
        val text = packet.payload
            .filter { it.toInt() in 0x20..0x7E }
            .toByteArray()
            .decodeToString()
            .trim()
        return text.takeIf { it.isNotEmpty() }
    }
}
