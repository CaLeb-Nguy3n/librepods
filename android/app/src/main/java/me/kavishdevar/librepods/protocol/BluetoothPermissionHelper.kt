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

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import androidx.core.content.ContextCompat

object BluetoothPermissionHelper {
    private const val TAG = "BtPermissionHelper"

    fun hasConnectPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun hasScanPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_SCAN
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    @SuppressLint("MissingPermission")
    fun safeDeviceName(context: Context, device: BluetoothDevice?): String? {
        if (device == null || !hasConnectPermission(context)) return null
        return try {
            device.name
        } catch (e: SecurityException) {
            Log.w(TAG, "Missing permission reading device name: ${e.message}")
            null
        } catch (e: Exception) {
            Log.w(TAG, "Error reading device name: ${e.message}")
            null
        }
    }

    @SuppressLint("MissingPermission")
    fun safeDeviceUuids(context: Context, device: BluetoothDevice?): List<ParcelUuid> {
        if (device == null || !hasConnectPermission(context)) return emptyList()
        return try {
            device.uuids?.toList().orEmpty()
        } catch (e: SecurityException) {
            Log.w(TAG, "Missing permission reading device UUIDs: ${e.message}")
            emptyList()
        } catch (e: Exception) {
            Log.w(TAG, "Error reading device UUIDs: ${e.message}")
            emptyList()
        }
    }

    @SuppressLint("MissingPermission")
    fun safeBondedDevices(context: Context, adapter: BluetoothAdapter?): Set<BluetoothDevice> {
        if (adapter == null || !hasConnectPermission(context)) return emptySet()
        return try {
            adapter.bondedDevices?.toSet().orEmpty()
        } catch (e: SecurityException) {
            Log.w(TAG, "Missing permission reading bonded devices: ${e.message}")
            emptySet()
        } catch (e: Exception) {
            Log.w(TAG, "Error reading bonded devices: ${e.message}")
            emptySet()
        }
    }

    @SuppressLint("MissingPermission")
    fun safeFetchUuidsWithSdp(context: Context, device: BluetoothDevice?): Boolean {
        if (device == null || !hasConnectPermission(context)) return false
        return try {
            device.fetchUuidsWithSdp()
        } catch (e: SecurityException) {
            Log.w(TAG, "Missing permission calling fetchUuidsWithSdp: ${e.message}")
            false
        } catch (e: Exception) {
            Log.w(TAG, "Error calling fetchUuidsWithSdp: ${e.message}")
            false
        }
    }
}
