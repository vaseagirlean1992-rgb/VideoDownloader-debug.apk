package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [DownloadTaskEntity::class, IgnoreRuleEntity::class],
    version = 1,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun downloadDao(): DownloadDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "video_downloader_db"
                ).build().also { INSTANCE = it }
            }
        }

        val DEFAULT_IGNORE_PATTERNS = listOf(
            "doubleclick.net",
            "googlesyndication.com",
            "googleadservices.com",
            "google-analytics.com",
            "googletagmanager.com",
            "mc.yandex.ru",
            "an.yandex.ru",
            "ads.adfox.ru",
            "facebook.com/tr",
            "connect.facebook.net",
            "scorecardresearch.com",
            "taboola.com",
            "outbrain.com",
            "adnxs.com",
            "criteo.com",
            "favicon.ico",
            ".css",
            ".woff2",
            ".svg"
        )
    }
}
