package org.classicmac.app.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

private val Context.classicMacPreferences by preferencesDataStore("classicmac")

class Preferences(context: Context) {
    private val store = context.applicationContext.classicMacPreferences
    private val profileKey = stringPreferencesKey("profiles")
    private val settingsKey = stringPreferencesKey("settings")
    private val activeKey = stringPreferencesKey("active_machine")

    val profiles = store.data.map { decodeProfiles(it[profileKey]) }.distinctUntilChanged()
    val settings = store.data.map { decodeSettings(it[settingsKey]) }.distinctUntilChanged()
    val activeProfile = store.data.map { it[activeKey] }.distinctUntilChanged()

    suspend fun saveProfile(profile: MachineProfile) {
        store.edit { values ->
            val profiles = decodeProfiles(values[profileKey]).toMutableList()
            val index = profiles.indexOfFirst { it.id == profile.id }
            if (index >= 0) profiles[index] = profile else profiles.add(profile)
            values[profileKey] = appJson.encodeToString(profiles)
        }
    }

    suspend fun deleteProfile(id: String) {
        store.edit { values ->
            values[profileKey] = appJson.encodeToString(decodeProfiles(values[profileKey]).filterNot { it.id == id })
            if (values[activeKey] == id) values.remove(activeKey)
        }
    }

    suspend fun updateSettings(change: (AppSettings) -> AppSettings) {
        store.edit { it[settingsKey] = appJson.encodeToString(change(decodeSettings(it[settingsKey]))) }
    }

    suspend fun setActiveProfile(id: String?) {
        store.edit { if (id == null) it.remove(activeKey) else it[activeKey] = id }
    }

    private fun decodeProfiles(value: String?): List<MachineProfile> =
        value?.let { appJson.decodeFromString(it) } ?: emptyList()

    private fun decodeSettings(value: String?): AppSettings =
        value?.let { appJson.decodeFromString(it) } ?: AppSettings()
}
