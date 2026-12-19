package com.example.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "downloader_settings")

data class DownloaderSettings(
    val languageCode: String = "system",
    val saveFolderName: String = "Movies",
    val audioFolderName: String = "Music",
    val autoCloseBrowserOnDetect: Boolean = true,
    val maxConnections: Int = 8,
    val soundNotificationEnabled: Boolean = true,
    val vibrateNotificationEnabled: Boolean = true,
    val customTreeUri: String? = null,
    val adBlockerEnabled: Boolean = true,
    val updateSourceUrl: String = ""
)

class SettingsRepository(private val context: Context) {

    private object Keys {
        val LANGUAGE_CODE = stringPreferencesKey("language_code")
        val SAVE_FOLDER = stringPreferencesKey("save_folder")
        val AUDIO_FOLDER = stringPreferencesKey("audio_folder")
        val AUTO_CLOSE_BROWSER = booleanPreferencesKey("auto_close_browser")
        val MAX_CONNECTIONS = intPreferencesKey("max_connections")
        val SOUND_NOTIFY = booleanPreferencesKey("sound_notify")
        val VIBRATE_NOTIFY = booleanPreferencesKey("vibrate_notify")
        val CUSTOM_TREE_URI = stringPreferencesKey("custom_tree_uri")
        val AD_BLOCKER_ENABLED = booleanPreferencesKey("ad_blocker_enabled")
        val UPDATE_SOURCE_URL = stringPreferencesKey("update_source_url")
    }

    val settingsFlow: Flow<DownloaderSettings> = context.dataStore.data.map { prefs ->
        DownloaderSettings(
            languageCode = prefs[Keys.LANGUAGE_CODE] ?: "system",
            saveFolderName = prefs[Keys.SAVE_FOLDER] ?: "Movies",
            audioFolderName = prefs[Keys.AUDIO_FOLDER] ?: "Music",
            autoCloseBrowserOnDetect = prefs[Keys.AUTO_CLOSE_BROWSER] ?: true,
            maxConnections = (prefs[Keys.MAX_CONNECTIONS] ?: 8).coerceIn(1, 16),
            soundNotificationEnabled = prefs[Keys.SOUND_NOTIFY] ?: true,
            vibrateNotificationEnabled = prefs[Keys.VIBRATE_NOTIFY] ?: true,
            customTreeUri = prefs[Keys.CUSTOM_TREE_URI],
            adBlockerEnabled = prefs[Keys.AD_BLOCKER_ENABLED] ?: true,
            updateSourceUrl = prefs[Keys.UPDATE_SOURCE_URL] ?: ""
        )
    }

    suspend fun setLanguageCode(code: String) {
        context.dataStore.edit { it[Keys.LANGUAGE_CODE] = code }
    }

    suspend fun setSaveFolderName(name: String) {
        context.dataStore.edit { it[Keys.SAVE_FOLDER] = name }
    }

    suspend fun setAutoCloseBrowserOnDetect(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_CLOSE_BROWSER] = enabled }
    }

    suspend fun setMaxConnections(count: Int) {
        context.dataStore.edit { it[Keys.MAX_CONNECTIONS] = count.coerceIn(1, 16) }
    }

    suspend fun setSoundNotificationEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.SOUND_NOTIFY] = enabled }
    }

    suspend fun setVibrateNotificationEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.VIBRATE_NOTIFY] = enabled }
    }

    suspend fun setCustomTreeUri(uri: String?) {
        context.dataStore.edit {
            if (uri == null) it.remove(Keys.CUSTOM_TREE_URI) else it[Keys.CUSTOM_TREE_URI] = uri
        }
    }

    suspend fun setAdBlockerEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AD_BLOCKER_ENABLED] = enabled }
    }

    suspend fun setUpdateSourceUrl(url: String) {
        context.dataStore.edit { it[Keys.UPDATE_SOURCE_URL] = url.trim() }
    }
}
