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
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RacePacketCodecTest {

    @Test
    fun encodeAndDecodeRoundTrip() {
        val encoded = RacePacketCodec.encode(
            type = RacePacketCodec.TYPE_CMD_EXPECT_RESPONSE,
            commandId = RacePacketCodec.CMD_GET_BATTERY,
            payload = byteArrayOf(0x00)
        )

        // Expected: 05 5A 03 00 D6 0C 00
        assertArrayEquals(
            byteArrayOf(0x05, 0x5A, 0x03, 0x00, 0xD6.toByte(), 0x0C, 0x00),
            encoded
        )

        val decoded = RacePacketCodec.decode(encoded)
        assertNotNull(decoded)
        decoded!!

        assertEquals(RacePacketCodec.TYPE_CMD_EXPECT_RESPONSE, decoded.type)
        assertEquals(RacePacketCodec.CMD_GET_BATTERY, decoded.commandId)
        assertArrayEquals(byteArrayOf(0x00), decoded.payload)
    }

    @Test
    fun extractMultipleFramesWithLeadingNoiseAndTrailingPartialFrame() {
        val frame1 = RacePacketCodec.encode(
            RacePacketCodec.TYPE_RESPONSE,
            RacePacketCodec.CMD_GET_BATTERY,
            byteArrayOf(0x00, 0x00, 85)
        )
        val frame2 = RacePacketCodec.encode(
            RacePacketCodec.TYPE_RESPONSE,
            RacePacketCodec.CMD_GET_BATTERY,
            byteArrayOf(0x00, 0x01, 90)
        )
        val partialFrame3 = byteArrayOf(0x05, 0x5B, 0x05, 0x00, 0x00, 0x12) // needs 3 more bytes

        val stream = byteArrayOf(0xFF.toByte(), 0xAA.toByte()) + frame1 + frame2 + partialFrame3
        val (frames, leftover) = RacePacketCodec.extractFrames(stream)

        assertEquals(2, frames.size)
        assertArrayEquals(partialFrame3, leftover)

        val leftInfo = RacePacketCodec.parseBatteryResponse(frames[0])
        val rightInfo = RacePacketCodec.parseBatteryResponse(frames[1])
        assertEquals(85, leftInfo?.leftBattery)
        assertEquals(90, rightInfo?.rightBattery)
    }

    @Test
    fun parseDualBatteryAndRejectErrorStatus() {
        val dualPacket = RacePacketCodec.RacePacket(
            type = RacePacketCodec.TYPE_RESPONSE,
            commandId = RacePacketCodec.CMD_GET_DUAL_BATTERY,
            payload = byteArrayOf(0x00, 75, 80, 60)
        )
        val parsed = RacePacketCodec.parseBatteryResponse(dualPacket)
        assertNotNull(parsed)
        assertEquals(75, parsed?.leftBattery)
        assertEquals(80, parsed?.rightBattery)
        assertEquals(60, parsed?.caseBattery)

        val errorPacket = RacePacketCodec.RacePacket(
            type = RacePacketCodec.TYPE_RESPONSE,
            commandId = RacePacketCodec.CMD_GET_BATTERY,
            payload = byteArrayOf(0x01, 0x00, 50)
        )
        assertNull(RacePacketCodec.parseBatteryResponse(errorPacket))
    }

    @Test
    fun buildAndParseAncModes() {
        val ancPacket = RacePacketCodec.decode(RacePacketCodec.buildSetAncMode(AncMode.NOISE_CANCELLATION))
        assertNotNull(ancPacket)
        assertEquals(RacePacketCodec.CMD_ANC_CONTROL, ancPacket!!.commandId)

        val ancResp = RacePacketCodec.RacePacket(
            type = RacePacketCodec.TYPE_RESPONSE,
            commandId = RacePacketCodec.CMD_ANC_CONTROL,
            payload = byteArrayOf(0x00, RacePacketCodec.ANC_EVENT_ON, RacePacketCodec.ANC_FILTER_ANC)
        )
        assertEquals(AncMode.NOISE_CANCELLATION, RacePacketCodec.parseAncResponse(ancResp))

        val transResp = RacePacketCodec.RacePacket(
            type = RacePacketCodec.TYPE_RESPONSE,
            commandId = RacePacketCodec.CMD_ANC_CONTROL,
            payload = byteArrayOf(0x00, RacePacketCodec.ANC_EVENT_ON, RacePacketCodec.ANC_FILTER_TRANSPARENCY)
        )
        assertEquals(AncMode.TRANSPARENCY, RacePacketCodec.parseAncResponse(transResp))

        val offResp = RacePacketCodec.RacePacket(
            type = RacePacketCodec.TYPE_RESPONSE,
            commandId = RacePacketCodec.CMD_ANC_CONTROL,
            payload = byteArrayOf(0x00, RacePacketCodec.ANC_EVENT_OFF)
        )
        assertEquals(AncMode.OFF, RacePacketCodec.parseAncResponse(offResp))
    }

    @Test
    fun parseFirmwareInfoString() {
        val fwPacket = RacePacketCodec.RacePacket(
            type = RacePacketCodec.TYPE_RESPONSE,
            commandId = RacePacketCodec.CMD_GET_BUILD_VERSION,
            payload = byteArrayOf(0x00) + "AB1562AE_v2.4.1".encodeToByteArray() + byteArrayOf(0x00)
        )
        assertEquals("AB1562AE_v2.4.1", RacePacketCodec.parseFirmwareInfoString(fwPacket))
    }
}
