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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AapTolerantParserTest {

    @Test
    fun parseVariableLengthBatteryPackets() {
        // Non-standard 2-component battery packet (17 bytes instead of strict 22 bytes)
        val twoBudsPacket = byteArrayOf(
            0x04, 0x00, 0x04, 0x00,
            0x04, 0x00, // BATTERY opcode
            0x02,       // count = 2
            0x04, 0x01, 75, 0x02, 0x01, // LEFT: 75%, NOT_CHARGING
            0x02, 0x01, 82, 0x01, 0x01  // RIGHT: 82%, CHARGING
        )

        val event = AapTolerantParser.parsePacket(twoBudsPacket)
        assertTrue(event is AapTolerantParser.ParsedAapEvent.BatteryUpdate)
        val battery = event as AapTolerantParser.ParsedAapEvent.BatteryUpdate

        assertEquals(75, battery.leftLevel)
        assertFalse(battery.leftCharging)
        assertEquals(82, battery.rightLevel)
        assertTrue(battery.rightCharging)
        assertNull(battery.caseLevel)
    }

    @Test
    fun parseShiftedHeaderAndShortControlCommand() {
        // 2 leading transport bytes + AAP header + short 1-byte ANC value (TRANSPARENCY = 3)
        val shiftedAncPacket = byteArrayOf(
            0x01, 0x02, // leading framing bytes
            0x04, 0x00, 0x04, 0x00,
            0x09, 0x00, // CONTROL_COMMAND
            0x0D,       // LISTENING_MODE
            0x03        // TRANSPARENCY (without trailing 3 zero bytes)
        )

        val event = AapTolerantParser.parsePacket(shiftedAncPacket)
        assertTrue(event is AapTolerantParser.ParsedAapEvent.ControlCommandUpdate)
        val ctrl = event as AapTolerantParser.ParsedAapEvent.ControlCommandUpdate

        assertEquals(AapTolerantParser.CTRL_LISTENING_MODE, ctrl.identifier)
        assertEquals(AncMode.TRANSPARENCY, ctrl.ancMode)
    }

    @Test
    fun parseEarDetectionPacket() {
        val packet = byteArrayOf(
            0x04, 0x00, 0x04, 0x00,
            0x06, 0x00,
            0x00, // left in ear
            0x01  // right out of ear
        )

        val event = AapTolerantParser.parsePacket(packet)
        assertTrue(event is AapTolerantParser.ParsedAapEvent.EarDetectionUpdate)
        val ear = event as AapTolerantParser.ParsedAapEvent.EarDetectionUpdate

        assertTrue(ear.leftInEar)
        assertFalse(ear.rightInEar)
    }

    @Test
    fun parseTruncatedDeviceInfoPacketSafely() {
        // Clone sends only device name and model number, omitting serials and firmware versions
        val truncatedInfo = byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x1D, 0x00, 0x01, 0x00) +
            "AirPods Pro Clone".encodeToByteArray() + byteArrayOf(0x00) +
            "A3048".encodeToByteArray() + byteArrayOf(0x00)

        val event = AapTolerantParser.parsePacket(truncatedInfo)
        assertNotNull(event)
        assertTrue(event is AapTolerantParser.ParsedAapEvent.DeviceInfoUpdate)
        val info = event as AapTolerantParser.ParsedAapEvent.DeviceInfoUpdate

        assertEquals("AirPods Pro Clone", info.name)
        assertEquals("A3048", info.modelNumber)
        assertNull(info.serialNumber)
    }

    @Test
    fun unsupportedOpcodeReturnsIgnoredPacket() {
        val unknown = byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x7E, 0x00, 0x01, 0x02)
        val event = AapTolerantParser.parsePacket(unknown)
        assertTrue(event is AapTolerantParser.ParsedAapEvent.IgnoredPacket)
    }

    @Test
    fun buildAncCommandPacketMatchesAapFrame() {
        val packet = AapTolerantParser.buildAncCommandPacket(AncMode.NOISE_CANCELLATION)
        val parsed = AapTolerantParser.parsePacket(packet)
        assertTrue(parsed is AapTolerantParser.ParsedAapEvent.ControlCommandUpdate)
        assertEquals(
            AncMode.NOISE_CANCELLATION,
            (parsed as AapTolerantParser.ParsedAapEvent.ControlCommandUpdate).ancMode
        )
    }
}
