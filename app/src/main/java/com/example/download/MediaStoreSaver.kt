package com.example.download

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import java.io.File

data class SavedMediaResult(
    val displayName: String,
    val localFilePath: String?,
    val mediaStoreUri: String?,
    val sizeBytes: Long
)

object MediaStoreSaver {

    fun getAvailableStorageBytes(): Long {
        return try {
            val stat = StatFs(Environment.getDataDirectory().path)
            stat.availableBytes
        } catch (_: Exception) {
            0L
        }
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytes >= gb -> String.format("%.1f GB", bytes / gb)
            bytes >= mb -> String.format("%.1f MB", bytes / mb)
            bytes >= kb -> String.format("%.1f KB", bytes / kb)
            else -> "$bytes B"
        }
    }

    fun formatCompactFileSize(bytes: Long): String {
        if (bytes <= 0L) return ""
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytes >= gb -> {
                val valGb = bytes / gb
                val formatted = if (valGb >= 10.0) String.format("%.0f", valGb) else String.format("%.1f", valGb)
                val clean = formatted.removeSuffix(".0").removeSuffix(",0")
                "${clean}GB"
            }
            bytes >= mb -> {
                val valMb = bytes / mb
                val formatted = String.format("%.0f", valMb)
                "${formatted}MB"
            }
            bytes >= kb -> "${(bytes / kb).toLong()}KB"
            else -> "${bytes}B"
        }
    }

    fun formatDuration(ms: Long): String {
        if (ms <= 0L) return "00:00"
        val totalSeconds = ms / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0) {
            String.format("%02d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format("%02d:%02d", minutes, seconds)
        }
    }

    fun sanitizeFileName(raw: String): String {
        return raw.replace(Regex("""[\\/:*?"<>|]"""), "_")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .take(90)
            .ifBlank { "media_${System.currentTimeMillis()}" }
    }

    fun saveToDeviceMediaLibrary(
        context: Context,
        sourceFile: File,
        title: String,
        extension: String,
        isAudio: Boolean,
        folderName: String
    ): SavedMediaResult {
        val cleanBase = sanitizeFileName(title).removeSuffix(".$extension")
        val fileName = "$cleanBase.$extension"
        val mimeType = when (extension.lowercase()) {
            "mp3" -> "audio/mpeg"
            "m4a", "aac" -> "audio/mp4"
            "ogg", "opus" -> "audio/ogg"
            "flac" -> "audio/flac"
            "wav" -> "audio/wav"
            "webm" -> if (isAudio) "audio/webm" else "video/webm"
            else -> if (isAudio) "audio/mpeg" else "video/mp4"
        }

        // Also keep a readable copy in app-owned external media directory for guaranteed playback & offline access
        val appMediaRoot = File(
            context.getExternalFilesDir(if (isAudio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES),
            "VideoDownloader"
        ).apply { mkdirs() }
        val appCopy = File(appMediaRoot, fileName)
        sourceFile.copyTo(appCopy, overwrite = true)

        var insertedUri: Uri? = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val collection = if (isAudio) {
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            }
            val relativeRoot = if (isAudio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES
            val subFolder = folderName.trim().ifBlank { relativeRoot }
            val relativePath = if (subFolder.equals(relativeRoot, ignoreCase = true)) {
                "$relativeRoot/VideoDownloader"
            } else {
                "$relativeRoot/$subFolder"
            }

            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }

            try {
                insertedUri = resolver.insert(collection, values)
                if (insertedUri != null) {
                    resolver.openOutputStream(insertedUri)?.use { out ->
                        appCopy.inputStream().use { input -> input.copyTo(out) }
                    }
                    values.clear()
                    values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    resolver.update(insertedUri, values, null, null)
                }
            } catch (_: Exception) {
                insertedUri = null
            }
        }

        return SavedMediaResult(
            displayName = fileName,
            localFilePath = appCopy.absolutePath,
            mediaStoreUri = insertedUri?.toString(),
            sizeBytes = appCopy.length()
        )
    }
}
