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

/**
 * Pure Kotlin parser for Apple BLE Continuity Proximity Pairing advertisements
 * (Manufacturer ID 0x004C, Type 0x07), plus exact 1%-resolution battery decoding
 * for JL/Bluetrum AirPods clone frames (`07 13 01` and `07 0F 00`) whose real
 * left/right/case battery bytes live at offsets 12, 13, 14 (bit 7 = charging,
 * bits 0..6 = 0..100%, 0xFF = disconnected/closed).
 */
object BleContinuityParser {

    const val APPLE_MANUFACTURER_ID: Int = 0x004C
    const val PROXIMITY_PAIRING_TYPE: Int = 0x07

    data class ContinuityStatus(
        val modelId: Int,
        val modelName: String,
        val paired: Boolean,
        val leftBattery: Int?,
        val rightBattery: Int?,
        val caseBattery: Int?,
        val leftCharging: Boolean,
        val rightCharging: Boolean,
        val caseCharging: Boolean,
        val leftInEar: Boolean,
        val rightInEar: Boolean,
        val lidOpen: Boolean,
        val colorName: String,
        val connectionState: String,
        val isExactBattery: Boolean = false,
        val chipHint: String? = null
    )

    private val modelNames = mapOf(
        0x0E20 to "AirPods Pro",
        0x1420 to "AirPods Pro 2",
        0x2420 to "AirPods Pro 2 (USB-C)",
        0x2720 to "AirPods Pro 3",
        0x0220 to "AirPods 1",
        0x0F20 to "AirPods 2",
        0x1320 to "AirPods 3",
        0x1920 to "AirPods 4",
        0x1B20 to "AirPods 4 (ANC)",
        0x0A20 to "AirPods Max",
        0x1F20 to "AirPods Max (USB-C)"
    )

    private val colorNames = mapOf(
        0x00 to "White",
        0x01 to "Black",
        0x02 to "Red",
        0x03 to "Blue",
        0x04 to "Pink",
        0x05 to "Gray",
        0x06 to "Silver",
        0x07 to "Gold",
        0x08 to "Rose Gold",
        0x09 to "Space Gray",
        0x0A to "Dark Blue",
        0x0B to "Light Blue",
        0x0C to "Yellow"
    )

    private val connectionStates = mapOf(
        0x00 to "Disconnected",
        0x04 to "Idle",
        0x05 to "Music",
        0x06 to "Call",
        0x07 to "Ringing",
        0x09 to "Hanging Up",
        0xFF to "Unknown"
    )

    /**
     * Parses raw Apple manufacturer-specific payload (bytes following company ID 0x004C).
     * Returns null if this is not a supported Proximity Pairing (0x07) status frame.
     */
    fun parse(data: ByteArray): ContinuityStatus? {
        if (data.size < 8) return null

        val messageType = data[0].toInt() and 0xFF
        if (messageType != PROXIMITY_PAIRING_TYPE) return null

        val lengthByte = data[1].toInt() and 0xFF
        val pairedByte = data[2].toInt() and 0xFF
        val modelId = ((data[3].toInt() and 0xFF) shl 8) or (data[4].toInt() and 0xFF)
        val modelName = modelNames[modelId]
            ?: "AirPods Clone (0x${modelId.toString(16).uppercase().padStart(4, '0')})"

        // Detect JL / Bluetrum exact 1% battery clone frames:
        //  - 07 13 01 <model> <dummy apple bytes> 00 10 00 [L] [R] [Case] 00 00 00 00 00 00
        //  - 07 0F 00 <model> <6-byte MAC> F5 [L] [R] [Case] 0A 00
        val isCloneExactFormat =
            data.size >= 15 &&
                ((lengthByte == 0x13 && pairedByte == 0x01) ||
                    (lengthByte == 0x0F && pairedByte == 0x00)) &&
                isValidExactBatteryTriple(data[12], data[13], data[14])

        if (isCloneExactFormat) {
            return parseCloneExactBatteryFrame(
                data = data,
                modelId = modelId,
                modelName = modelName
            )
        }

        // Standard Apple Proximity Pairing status frames always have pairedByte = 0x01 (or 0x03 on some clones).
        // Ignore unpaired setup beacons (0x00) that do not carry exact battery bytes.
        if (pairedByte != 0x01 && pairedByte != 0x03) return null

        val status = data[5].toInt() and 0xFF
        val podsBattery = data[6].toInt() and 0xFF
        val flagsCase = data[7].toInt() and 0xFF
        val lid = if (data.size > 8) data[8].toInt() and 0xFF else 0x00
        val colorByte = if (data.size > 9) data[9].toInt() and 0xFF else 0x00
        val connByte = if (data.size > 10) data[10].toInt() and 0xFF else 0xFF

        val primaryLeft = ((status shr 5) and 0x01) == 1
        val thisInCase = ((status shr 6) and 0x01) == 1
        val xorFactor = primaryLeft xor thisInCase

        val leftInEar = if (xorFactor) (status and 0x08) != 0 else (status and 0x02) != 0
        val rightInEar = if (xorFactor) (status and 0x02) != 0 else (status and 0x08) != 0

        val isFlipped = !primaryLeft

        val leftNibble = if (isFlipped) (podsBattery shr 4) and 0x0F else podsBattery and 0x0F
        val rightNibble = if (isFlipped) podsBattery and 0x0F else (podsBattery shr 4) and 0x0F
        val caseNibble = flagsCase and 0x0F
        val chargeFlags = (flagsCase shr 4) and 0x0F

        val leftCharging = if (isFlipped) (chargeFlags and 0x02) != 0 else (chargeFlags and 0x01) != 0
        val rightCharging = if (isFlipped) (chargeFlags and 0x01) != 0 else (chargeFlags and 0x02) != 0
        val caseCharging = (chargeFlags and 0x04) != 0

        val lidOpen = if (data.size > 8) {
            ((lid shr 3) and 0x01) == 0
        } else {
            false
        }

        return ContinuityStatus(
            modelId = modelId,
            modelName = modelName,
            paired = true,
            leftBattery = decodeBatteryNibble(leftNibble),
            rightBattery = decodeBatteryNibble(rightNibble),
            caseBattery = decodeBatteryNibble(caseNibble),
            leftCharging = leftCharging,
            rightCharging = rightCharging,
            caseCharging = caseCharging,
            leftInEar = leftInEar,
            rightInEar = rightInEar,
            lidOpen = lidOpen,
            colorName = colorNames[colorByte] ?: "Unknown",
            connectionState = connectionStates[connByte] ?: "Unknown"
        )
    }

    private fun parseCloneExactBatteryFrame(
        data: ByteArray,
        modelId: Int,
        modelName: String
    ): ContinuityStatus {
        val (leftLevel, leftCharging) = decodeExactBatteryByte(data[12])
        val (rightLevel, rightCharging) = decodeExactBatteryByte(data[13])
        val (caseLevel, caseCharging) = decodeExactBatteryByte(data[14])

        // On these clones, byte 14 becomes 0xFF when the case is closed / not reporting,
        // and reports 0..100 when the case is open or actively communicating with buds.
        val lidOpen = caseLevel != null

        return ContinuityStatus(
            modelId = modelId,
            modelName = modelName,
            paired = true,
            leftBattery = leftLevel,
            rightBattery = rightLevel,
            caseBattery = caseLevel,
            leftCharging = leftCharging,
            rightCharging = rightCharging,
            caseCharging = caseCharging,
            leftInEar = false,
            rightInEar = false,
            lidOpen = lidOpen,
            colorName = "White",
            connectionState = if (!leftCharging || !rightCharging) "Active" else "In Case",
            isExactBattery = true,
            chipHint = "Rep 1% Exact ($modelName)"
        )
    }

    private fun isValidExactBatteryByte(byteVal: Byte): Boolean {
        val unsigned = byteVal.toInt() and 0xFF
        if (unsigned == 0xFF) return true
        val level = unsigned and 0x7F
        return level in 0..100
    }

    private fun isValidExactBatteryTriple(left: Byte, right: Byte, caseBatt: Byte): Boolean {
        if (!isValidExactBatteryByte(left) ||
            !isValidExactBatteryByte(right) ||
            !isValidExactBatteryByte(caseBatt)
        ) {
            return false
        }
        val leftLevel = (left.toInt() and 0xFF).takeIf { it != 0xFF }?.and(0x7F)
        val rightLevel = (right.toInt() and 0xFF).takeIf { it != 0xFF }?.and(0x7F)
        // Require at least one bud to report a valid non-zero battery percentage (1..100)
        return (leftLevel != null && leftLevel in 1..100) ||
            (rightLevel != null && rightLevel in 1..100)
    }

    internal fun decodeExactBatteryByte(byteVal: Byte): Pair<Int?, Boolean> {
        val unsigned = byteVal.toInt() and 0xFF
        if (unsigned == 0xFF) return Pair(null, false)
        val charging = (unsigned and 0x80) != 0
        val level = (unsigned and 0x7F).coerceIn(0, 100)
        return Pair(level, charging)
    }

    internal fun decodeBatteryNibble(nibble: Int): Int? = when (nibble and 0x0F) {
        in 0x0..0x9 -> (nibble and 0x0F) * 10
        in 0xA..0xE -> 100
        0xF -> null
        else -> null
    }
}
