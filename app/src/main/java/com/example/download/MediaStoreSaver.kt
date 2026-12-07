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

    fun formatSpeed(bytesPerSecond: Long): String {
        if (bytesPerSecond <= 0L) return ""
        return "${formatFileSize(bytesPerSecond)}/s"
    }

    fun formatRemainingDuration(seconds: Long): String {
        if (seconds <= 0L) return ""
        val hours = seconds / 3600L
        val minutes = (seconds % 3600L) / 60L
        val secs = seconds % 60L
        return when {
            hours > 0L -> "~${hours}h ${minutes}m"
            minutes > 0L -> "~${minutes}m ${secs.toString().padStart(2, '0')}s"
            else -> "~${secs}s"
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
        folderName: String,
        onProgress: ((Float) -> Unit)? = null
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

        val sourceSize = sourceFile.length().coerceAtLeast(1L)
        var insertedUri: Uri? = null
        var mediaStoreWriteSucceeded = false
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
                    val buf = ByteArray(256 * 1024)
                    var copied = 0L
                    var lastReportMs = 0L
                    resolver.openOutputStream(insertedUri)?.use { out ->
                        sourceFile.inputStream().use { input ->
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                out.write(buf, 0, read)
                                copied += read
                                if (onProgress != null) {
                                    val now = System.currentTimeMillis()
                                    if (now - lastReportMs >= 300L) {
                                        lastReportMs = now
                                        onProgress((copied.toFloat() / sourceSize).coerceIn(0f, 1f))
                                    }
                                }
                            }
                        }
                        out.flush()
                    }
                    values.clear()
                    values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    resolver.update(insertedUri, values, null, null)
                    onProgress?.invoke(1f)
                    mediaStoreWriteSucceeded = true
                }
            } catch (_: Exception) {
                insertedUri = null
                mediaStoreWriteSucceeded = false
            }
        }

        if (mediaStoreWriteSucceeded && insertedUri != null) {
            return SavedMediaResult(
                displayName = fileName,
                localFilePath = null,
                mediaStoreUri = insertedUri.toString(),
                sizeBytes = sourceFile.length()
            )
        }

        // Fallback for pre-Android 10 or failed MediaStore write: keep readable copy in app-owned directory
        val appMediaRoot = File(
            context.getExternalFilesDir(if (isAudio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES),
            "VideoDownloader"
        ).apply { mkdirs() }
        val appCopy = File(appMediaRoot, fileName)
        val copyBuf = ByteArray(256 * 1024)
        var copiedFallback = 0L
        var lastFallbackMs = 0L
        sourceFile.inputStream().use { input ->
            appCopy.outputStream().use { out ->
                while (true) {
                    val read = input.read(copyBuf)
                    if (read <= 0) break
                    out.write(copyBuf, 0, read)
                    copiedFallback += read
                    if (onProgress != null) {
                        val now = System.currentTimeMillis()
                        if (now - lastFallbackMs >= 300L) {
                            lastFallbackMs = now
                            onProgress((copiedFallback.toFloat() / sourceSize).coerceIn(0f, 1f))
                        }
                    }
                }
            }
        }
        onProgress?.invoke(1f)

        return SavedMediaResult(
            displayName = fileName,
            localFilePath = appCopy.absolutePath,
            mediaStoreUri = insertedUri?.toString(),
            sizeBytes = appCopy.length()
        )
    }
}
