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

package me.kavishdevar.librepods.utils

import android.content.SharedPreferences
import android.os.Build
import androidx.core.content.edit

/**
 * Checks whether the current Android OS/device natively supports unhooked L2CAP
 * connections for genuine Apple AirPods without Xposed/Root.
 */
fun isNativeL2capEnvironmentSupported(): Boolean {
    if (Build.VERSION.SDK_INT >= 37) return true

    val isPixel = Build.MANUFACTURER.lowercase() == "google"
    val isOppoFamily = Build.MANUFACTURER.lowercase() in listOf("oneplus", "oppo", "realme")

    if (isPixel && Build.VERSION.SDK_INT == 36) {
        return Build.ID.startsWith("CP1A")
    } else if (isOppoFamily) {
        return Build.VERSION.SDK_INT >= 36
    }
    return false
}

/**
 * Multi-Protocol mode supports all Android devices (both rooted and non-root)
 * by automatically falling back to non-root protocols (BLE Continuity / SPP / GATT).
 */
@Suppress("UNUSED_PARAMETER")
fun isSupported(sharedPreferences: SharedPreferences): Boolean {
    return true
}

fun bypassDeviceCheck(sharedPreferences: SharedPreferences) {
    sharedPreferences.edit{ putBoolean("bypass_device_check.v2", true) }
}

fun removeDeviceCheckBypass(sharedPreferences: SharedPreferences) {
    sharedPreferences.edit{ putBoolean("bypass_device_check.v2", false) }
}
