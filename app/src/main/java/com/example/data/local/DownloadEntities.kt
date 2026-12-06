package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

enum class MediaOutputType {
    VIDEO,
    AUDIO
}

enum class DownloadStatus {
    QUEUED,
    EXTRACTING,
    DOWNLOADING,
    PAUSED,
    MUXING,
    COMPLETED,
    FAILED,
    CANCELLED
}

@Entity(tableName = "download_tasks")
data class DownloadTaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val sourceUrl: String,
    val streamUrl: String,
    val formatTag: String, // "mp4", "m3u8", "mpd", "mp3", "m4a"
    val outputType: String = MediaOutputType.VIDEO.name,
    val status: String = DownloadStatus.QUEUED.name,
    val progressPercent: Int = 0,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val completedSegments: Int = 0,
    val totalSegments: Int = 0,
    val errorMessage: String? = null,
    val localFilePath: String? = null,
    val mediaStoreUri: String? = null,
    val durationMs: Long = 0L,
    val refererUrl: String? = null,
    val userAgent: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val completedAt: Long? = null
)

@Entity(tableName = "ignore_rules")
data class IgnoreRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val pattern: String,
    val isPredefined: Boolean = false,
    val isEnabled: Boolean = true
)
