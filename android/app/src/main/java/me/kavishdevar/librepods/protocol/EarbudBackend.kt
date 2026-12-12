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

import android.bluetooth.BluetoothDevice
import kotlinx.coroutines.flow.StateFlow

interface EarbudBackend {
    val id: String
    val displayName: String
    val capabilities: Set<DeviceCapability>
    val state: StateFlow<EarbudState>

    suspend fun probe(device: BluetoothDevice): ProbeResult
    suspend fun connect(device: BluetoothDevice): Result<Unit>
    suspend fun disconnect()
    suspend fun setAncMode(mode: AncMode): Result<Unit>
    suspend fun sendRawCommand(payload: ByteArray): Result<ByteArray>

    /**
     * Optional passive background monitoring (e.g., BLE broadcast scanning before Classic ACL connect).
     */
    suspend fun startPassiveMonitoring() {}

    /**
     * Optional cleanup for passive monitoring.
     */
    suspend fun stopPassiveMonitoring() {}
}
