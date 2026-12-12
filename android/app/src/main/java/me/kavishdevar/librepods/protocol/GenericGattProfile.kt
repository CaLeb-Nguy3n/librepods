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

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.core.content.edit
import org.json.JSONObject
import java.util.UUID

data class GenericGattProfile(
    val profileName: String,
    val chipVendor: String?,
    val serviceUuid: UUID,
    val writeCharUuid: UUID,
    val notifyCharUuid: UUID?,
    val ancOnHex: String?,
    val ancOffHex: String?,
    val transparencyHex: String?,
    val readBatteryHex: String?
)

object GenericGattProfileStore {
    private const val TAG = "GenericGattProfileStore"
    private const val ASSETS_DIR = "rep_profiles"
    const val PREF_CUSTOM_PROFILE_JSON = "custom_gatt_profile_json"

    fun parseProfileJson(jsonText: String): Result<GenericGattProfile> {
        return try {
            val root = JSONObject(jsonText)
            val profileName = root.optString("profileName").takeIf { it.isNotBlank() }
                ?: return Result.failure(IllegalArgumentException("Missing profileName"))
            val serviceUuidStr = root.optString("serviceUuid").takeIf { it.isNotBlank() }
                ?: return Result.failure(IllegalArgumentException("Missing serviceUuid"))
            val writeCharStr = root.optString("writeCharUuid").takeIf { it.isNotBlank() }
                ?: return Result.failure(IllegalArgumentException("Missing writeCharUuid"))
            val notifyCharStr = root.optString("notifyCharUuid").takeIf { it.isNotBlank() }
            val chipVendor = root.optString("chipVendor").takeIf { it.isNotBlank() }

            val commandsObj = root.optJSONObject("commands")
            val ancOn = commandsObj?.optString("ancOn")?.takeIf { it.isNotBlank() }
                ?: root.optString("ancOn").takeIf { it.isNotBlank() }
            val ancOff = commandsObj?.optString("ancOff")?.takeIf { it.isNotBlank() }
                ?: root.optString("ancOff").takeIf { it.isNotBlank() }
            val transparency = commandsObj?.optString("transparency")?.takeIf { it.isNotBlank() }
                ?: root.optString("transparency").takeIf { it.isNotBlank() }
            val readBattery = commandsObj?.optString("readBattery")?.takeIf { it.isNotBlank() }
                ?: root.optString("readBattery").takeIf { it.isNotBlank() }

            Result.success(
                GenericGattProfile(
                    profileName = profileName,
                    chipVendor = chipVendor,
                    serviceUuid = UUID.fromString(serviceUuidStr),
                    writeCharUuid = UUID.fromString(writeCharStr),
                    notifyCharUuid = notifyCharStr?.let { UUID.fromString(it) },
                    ancOnHex = ancOn,
                    ancOffHex = ancOff,
                    transparencyHex = transparency,
                    readBatteryHex = readBattery
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun loadAllProfiles(context: Context, sharedPreferences: SharedPreferences): List<GenericGattProfile> {
        val profiles = mutableListOf<GenericGattProfile>()

        // Custom user profile has highest priority
        val customJson = sharedPreferences.getString(PREF_CUSTOM_PROFILE_JSON, null)
        if (!customJson.isNullOrBlank()) {
            parseProfileJson(customJson)
                .onSuccess { profiles.add(it) }
                .onFailure { Log.w(TAG, "Invalid custom GATT profile JSON: ${it.message}") }
        }

        // Bundled profiles in assets/rep_profiles/
        try {
            val files = context.assets.list(ASSETS_DIR).orEmpty()
            for (fileName in files) {
                if (!fileName.endsWith(".json", ignoreCase = true)) continue
                try {
                    val content = context.assets.open("$ASSETS_DIR/$fileName")
                        .bufferedReader()
                        .use { it.readText() }
                    parseProfileJson(content)
                        .onSuccess { profiles.add(it) }
                        .onFailure { Log.w(TAG, "Failed parsing asset profile $fileName: ${it.message}") }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed reading asset profile $fileName: ${e.message}")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed listing assets/$ASSETS_DIR: ${e.message}")
        }

        return profiles
    }

    fun saveCustomProfileJson(sharedPreferences: SharedPreferences, jsonText: String): Result<GenericGattProfile> {
        val parsed = parseProfileJson(jsonText)
        if (parsed.isSuccess) {
            sharedPreferences.edit { putString(PREF_CUSTOM_PROFILE_JSON, jsonText.trim()) }
        }
        return parsed
    }

    fun clearCustomProfile(sharedPreferences: SharedPreferences) {
        sharedPreferences.edit { remove(PREF_CUSTOM_PROFILE_JSON) }
    }
}
