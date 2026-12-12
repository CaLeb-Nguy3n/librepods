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
        assertFalse(status.isExactBattery)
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
        val payload = byteArrayOf(
            0x07, 0x19, 0x01,
            0x0E, 0x20,
            0x02,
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
        val shortRepPayload = byteArrayOf(
            0x07, 0x06, 0x01,
            0x24, 0x20,
            0x20,
            0x66,
            0x08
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
    fun parseRealWorld21ByteRepAirPodsProExactBatteryChargingAndRemoved() {
        // Real captured packet: L=90% charging (0xDA), R=91% charging (0xDB), Case=90% (0x5A)
        val chargingFrame = byteArrayOf(
            0x07, 0x13, 0x01, 0x0E, 0x20, 0x75, 0xAA.toByte(), 0x37, 0x30,
            0x00, 0x10, 0x00, 0xDA.toByte(), 0xDB.toByte(), 0x5A,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00
        )

        val chargingStatus = BleContinuityParser.parse(chargingFrame)
        assertNotNull(chargingStatus)
        chargingStatus!!

        assertTrue(chargingStatus.isExactBattery)
        assertEquals("AirPods Pro", chargingStatus.modelName)
        assertEquals(90, chargingStatus.leftBattery)
        assertEquals(91, chargingStatus.rightBattery)
        assertEquals(90, chargingStatus.caseBattery)
        assertTrue(chargingStatus.leftCharging)
        assertTrue(chargingStatus.rightCharging)
        assertFalse(chargingStatus.caseCharging)
        assertTrue(chargingStatus.lidOpen)

        // Real captured packet: L=100% charging (0xE4), R=100% NOT charging (0x64), Case=75% (0x4B)
        val rightRemovedFrame = byteArrayOf(
            0x07, 0x13, 0x01, 0x0E, 0x20, 0x75, 0xAA.toByte(), 0x37, 0x30,
            0x00, 0x10, 0x00, 0xE4.toByte(), 0x64, 0x4B,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00
        )
        val rightRemoved = BleContinuityParser.parse(rightRemovedFrame)!!
        assertEquals(100, rightRemoved.leftBattery)
        assertTrue(rightRemoved.leftCharging)
        assertEquals(100, rightRemoved.rightBattery)
        assertFalse(rightRemoved.rightCharging)
        assertEquals(75, rightRemoved.caseBattery)
        assertTrue(rightRemoved.lidOpen)

        // Real captured packet: both out of case, Case closed/0xFF
        val bothOutFrame = byteArrayOf(
            0x07, 0x13, 0x01, 0x0E, 0x20, 0x75, 0xAA.toByte(), 0x37, 0x30,
            0x00, 0x10, 0x00, 0x64, 0x64, 0xFF.toByte(),
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00
        )
        val bothOut = BleContinuityParser.parse(bothOutFrame)!!
        assertEquals(100, bothOut.leftBattery)
        assertFalse(bothOut.leftCharging)
        assertEquals(100, bothOut.rightBattery)
        assertFalse(bothOut.rightCharging)
        assertNull(bothOut.caseBattery)
        assertFalse(bothOut.lidOpen)
    }

    @Test
    fun parseRealWorld17Byte070F00RepExactBatteryFrame() {
        // Real captured 07 0F 00 frame: bytes 5..10 = MAC, bytes 12..14 = D5 (85%⚡), D8 (88%⚡), 5A (90%)
        val compactFrame = byteArrayOf(
            0x07, 0x0F, 0x00, 0x0E, 0x20,
            0x21, 0x2A, 0xF1.toByte(), 0xCC.toByte(), 0x82.toByte(), 0x48,
            0xF5.toByte(), 0xD5.toByte(), 0xD8.toByte(), 0x5A, 0x0A, 0x00
        )

        val status = BleContinuityParser.parse(compactFrame)
        assertNotNull(status)
        status!!

        assertTrue(status.isExactBattery)
        assertEquals(85, status.leftBattery)
        assertTrue(status.leftCharging)
        assertEquals(88, status.rightBattery)
        assertTrue(status.rightCharging)
        assertEquals(90, status.caseBattery)
        assertFalse(status.caseCharging)
        assertTrue(status.lidOpen)
    }

    @Test
    fun ignoreGenericUnpairedSetupBeaconWithZeroBattery() {
        val emptySetupBeacon = byteArrayOf(
            0x07, 0x0F, 0x00, 0x0E, 0x20,
            0x21, 0x2A, 0xF1.toByte(), 0xCC.toByte(), 0x82.toByte(), 0x48,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00
        )
        assertNull(BleContinuityParser.parse(emptySetupBeacon))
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
