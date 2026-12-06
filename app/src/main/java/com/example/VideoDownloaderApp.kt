package com.example

import android.app.Application
import com.example.data.local.AppDatabase
import com.example.data.settings.SettingsRepository
import com.example.download.DownloadEngine

class VideoDownloaderApp : Application() {
    val database: AppDatabase by lazy { AppDatabase.getInstance(this) }
    val settingsRepository: SettingsRepository by lazy { SettingsRepository(this) }
    val downloadEngine: DownloadEngine by lazy {
        DownloadEngine(
            context = this,
            dao = database.downloadDao(),
            settingsRepository = settingsRepository
        )
    }
}
