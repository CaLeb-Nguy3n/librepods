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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BleContinuityParserTest {

    @Test
    fun parseStandardAirPodsPro2Advertisement() {
        // Type=0x07, Len=0x19, Paired=0x01, Model=0x1420 (AirPods Pro 2)
        // Status=0x2A -> bit5=1 (primaryLeft=true), bit6=0 (thisInCase=false) -> xorFactor=true
        //   leftInEar = (status & 0x08) != 0 -> true, rightInEar = (status & 0x02) != 0 -> true
        // podsBattery=0x87 -> isFlipped=false -> left=7 (70%), right=8 (80%)
        // flagsCase=0x5A -> flags=0x5 (leftCharging=true, rightCharging=false, caseCharging=true), case=0xA (100%)
        // lid=0x00 -> bit3=0 -> lidOpen=true
        // color=0x00 (White), conn=0x05 (Music)
        val payload = ByteArray(27).apply {
            this[0] = 0x07
            this[1] = 0x19
            this[2] = 0x01
            this[3] = 0x14
            this[4] = 0x20
            this[5] = 0x2A
            this[6] = 0x87.toByte()
            this[7] = 0x5A
            this[8] = 0x00
            this[9] = 0x00
            this[10] = 0x05
        }

        val status = BleContinuityParser.parse(payload)
        assertNotNull(status)
        status!!

        assertEquals(0x1420, status.modelId)
        assertEquals("AirPods Pro 2", status.modelName)
        assertTrue(status.paired)
        assertEquals(70, status.leftBattery)
        assertEquals(80, status.rightBattery)
        assertEquals(100, status.caseBattery)
        assertTrue(status.leftCharging)
        assertFalse(status.rightCharging)
        assertTrue(status.caseCharging)
        assertTrue(status.leftInEar)
        assertTrue(status.rightInEar)
        assertTrue(status.lidOpen)
        assertEquals("White", status.colorName)
        assertEquals("Music", status.connectionState)
    }

    @Test
    fun parseFlippedPrimaryRightAndDisconnectedCase() {
        // primaryLeft=false (bit5=0) -> isFlipped=true
        // podsBattery=0x95 -> leftNibble=9 (90%), rightNibble=5 (50%)
        // flagsCase=0x2F -> flags=0x2 (leftCharging=true when flipped), case=0xF (null)
        // lid=0x08 -> bit3=1 -> lidOpen=false
        val payload = byteArrayOf(
            0x07, 0x19, 0x01,
            0x0E, 0x20, // AirPods Pro
            0x02,       // primaryLeft=0, thisInCase=0 -> xorFactor=false -> leftInEar=(0x02&0x02)=true, rightInEar=false
            0x95.toByte(),
            0x2F,
            0x08
        )

        val status = BleContinuityParser.parse(payload)
        assertNotNull(status)
        status!!

        assertEquals("AirPods Pro", status.modelName)
        assertEquals(90, status.leftBattery)
        assertEquals(50, status.rightBattery)
        assertNull(status.caseBattery)
        assertTrue(status.leftCharging)
        assertFalse(status.rightCharging)
        assertFalse(status.caseCharging)
        assertTrue(status.leftInEar)
        assertFalse(status.rightInEar)
        assertFalse(status.lidOpen)
    }

    @Test
    fun parseTruncatedRepCloneAdvertisementWithoutCrashing() {
        // Some clone chips advertise only 8 bytes instead of 27
        val shortRepPayload = byteArrayOf(
            0x07, 0x06, 0x01,
            0x24, 0x20, // AirPods Pro 2 (USB-C)
            0x20,       // primaryLeft=true
            0x66,       // L=60%, R=60%
            0x08        // Case=80%, not charging
        )

        val status = BleContinuityParser.parse(shortRepPayload)
        assertNotNull(status)
        status!!

        assertEquals("AirPods Pro 2 (USB-C)", status.modelName)
        assertEquals(60, status.leftBattery)
        assertEquals(60, status.rightBattery)
        assertEquals(80, status.caseBattery)
        assertFalse(status.lidOpen)
    }

    @Test
    fun parseRealWorld21ByteRepAirPodsProStatusPacket() {
        // Real captured packet: 07 13 01 0E 20 75 AA 37 30 00 10 00 DA DB 5A 00 00 00 00 00 00
        val realRepStatus = byteArrayOf(
            0x07, 0x13, 0x01, 0x0E, 0x20, 0x75, 0xAA.toByte(), 0x37, 0x30,
            0x00, 0x10, 0x00, 0xDA.toByte(), 0xDB.toByte(), 0x5A,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00
        )

        val status = BleContinuityParser.parse(realRepStatus)
        assertNotNull(status)
        status!!

        assertEquals("AirPods Pro", status.modelName)
        assertEquals(100, status.leftBattery)
        assertEquals(100, status.rightBattery)
        assertEquals(70, status.caseBattery)
        assertTrue(status.leftCharging)
        assertTrue(status.rightCharging)
        assertFalse(status.caseCharging)
        assertTrue(status.lidOpen)
        assertFalse(status.leftInEar)
        assertFalse(status.rightInEar)
    }

    @Test
    fun ignoreUnpairedSetupBeaconContainingMacAddress() {
        // Real captured setup/pairing packet where bytes 5..10 are MAC 21:2A:F1:CC:82:48:
        // 07 0F 00 0E 20 21 2A F1 CC 82 48 F5 D8 DB 5A 0A 00
        val setupBeacon = byteArrayOf(
            0x07, 0x0F, 0x00, 0x0E, 0x20,
            0x21, 0x2A, 0xF1.toByte(), 0xCC.toByte(), 0x82.toByte(), 0x48,
            0xF5.toByte(), 0xD8.toByte(), 0xDB.toByte(), 0x5A, 0x0A, 0x00
        )
        assertNull(BleContinuityParser.parse(setupBeacon))
    }

    @Test
    fun ignoreNonProximityPairingAppleAdvertisement() {
        val nearbyInfoPayload = byteArrayOf(
            0x10, 0x05, 0x01, 0x1C, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00
        )
        assertNull(BleContinuityParser.parse(nearbyInfoPayload))
    }

    @Test
    fun ignoreTooShortPayload() {
        assertNull(BleContinuityParser.parse(byteArrayOf(0x07, 0x19, 0x01, 0x14)))
    }
}
