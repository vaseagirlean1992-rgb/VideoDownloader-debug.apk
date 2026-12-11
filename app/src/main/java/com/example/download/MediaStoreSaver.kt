package com.example.download

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import java.io.File
import java.io.IOException

data class SavedMediaResult(
    val displayName: String,
    val localFilePath: String?,
    val mediaStoreUri: String?,
    val sizeBytes: Long,
    val fallbackWarning: String? = null
)

object MediaStoreSaver {

    fun getAvailableStorageBytes(context: Context? = null, customTreeUri: String? = null): Long {
        if (context != null && !customTreeUri.isNullOrBlank()) {
            try {
                val treeUri = Uri.parse(customTreeUri)
                val docId = DocumentsContract.getTreeDocumentId(treeUri).orEmpty()
                val volumeId = docId.substringBefore(':').trim()
                if (volumeId.equals("primary", ignoreCase = true)) {
                    @Suppress("DEPRECATION")
                    val extRoot = Environment.getExternalStorageDirectory()
                    if (extRoot != null && extRoot.exists()) {
                        return StatFs(extRoot.path).availableBytes
                    }
                } else if (volumeId.isNotBlank()) {
                    val matchedExternalDir = context.getExternalFilesDirs(null)
                        .filterNotNull()
                        .firstOrNull { dir -> dir.absolutePath.contains("/$volumeId/", ignoreCase = true) }
                    if (matchedExternalDir != null && matchedExternalDir.exists()) {
                        return StatFs(matchedExternalDir.absolutePath).availableBytes
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        val sm = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
                        val volDir = sm?.storageVolumes?.firstOrNull { vol ->
                            vol.uuid?.equals(volumeId, ignoreCase = true) == true
                        }?.directory
                        if (volDir != null && volDir.exists()) {
                            return StatFs(volDir.path).availableBytes
                        }
                    }
                    val authority = treeUri.authority
                    if (!authority.isNullOrBlank()) {
                        val rootsUri = DocumentsContract.buildRootsUri(authority)
                        context.contentResolver.query(
                            rootsUri,
                            arrayOf(
                                DocumentsContract.Root.COLUMN_ROOT_ID,
                                DocumentsContract.Root.COLUMN_DOCUMENT_ID,
                                DocumentsContract.Root.COLUMN_AVAILABLE_BYTES
                            ),
                            null,
                            null,
                            null
                        )?.use { cursor ->
                            val rootIdIdx = cursor.getColumnIndex(DocumentsContract.Root.COLUMN_ROOT_ID)
                            val docIdIdx = cursor.getColumnIndex(DocumentsContract.Root.COLUMN_DOCUMENT_ID)
                            val availIdx = cursor.getColumnIndex(DocumentsContract.Root.COLUMN_AVAILABLE_BYTES)
                            while (cursor.moveToNext()) {
                                val rId = if (rootIdIdx >= 0) cursor.getString(rootIdIdx).orEmpty() else ""
                                val rDocId = if (docIdIdx >= 0) cursor.getString(docIdIdx).orEmpty() else ""
                                if (rId.equals(volumeId, ignoreCase = true) ||
                                    rDocId.startsWith("$volumeId:", ignoreCase = true)
                                ) {
                                    val avail = if (availIdx >= 0 && !cursor.isNull(availIdx)) cursor.getLong(availIdx) else -1L
                                    if (avail > 0L) return avail
                                }
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
        return try {
            val stat = StatFs(Environment.getDataDirectory().path)
            stat.availableBytes
        } catch (_: Exception) {
            0L
        }
    }

    fun formatTreeUriDisplayName(
        context: Context,
        treeUriString: String?,
        fallbackSdName: String = "SD Card"
    ): String? {
        if (treeUriString.isNullOrBlank()) return null
        return try {
            val treeUri = Uri.parse(treeUriString)
            val docId = DocumentsContract.getTreeDocumentId(treeUri).orEmpty()
            val volumeId = docId.substringBefore(':').trim()
            val subPath = docId.substringAfter(':', "").trim('/')
            val volumeLabel = if (volumeId.equals("primary", ignoreCase = true)) {
                null
            } else {
                val sm = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
                val matchedVol = sm?.storageVolumes?.firstOrNull { vol ->
                    (volumeId.isNotBlank() && vol.uuid?.equals(volumeId, ignoreCase = true) == true) ||
                        (volumeId.isBlank() && vol.isRemovable)
                }
                matchedVol?.getDescription(context)?.takeIf { it.isNotBlank() }
                    ?: if (volumeId.isNotBlank()) "$fallbackSdName ($volumeId)" else fallbackSdName
            }
            when {
                volumeLabel != null && subPath.isNotBlank() -> "$volumeLabel/$subPath"
                volumeLabel != null -> "$volumeLabel/"
                subPath.isNotBlank() -> subPath
                else -> treeUri.lastPathSegment?.takeIf { it.isNotBlank() } ?: fallbackSdName
            }
        } catch (_: Exception) {
            fallbackSdName
        }
    }

    fun hasPersistedTreePermission(context: Context, customTreeUri: String?): Boolean {
        if (customTreeUri.isNullOrBlank()) return false
        return try {
            val target = Uri.parse(customTreeUri)
            context.contentResolver.persistedUriPermissions.any { perm ->
                perm.uri == target && perm.isReadPermission && perm.isWritePermission
            }
        } catch (_: Exception) {
            false
        }
    }

    fun isExternalStorageUri(localFilePath: String?, mediaStoreUri: String?): Boolean {
        if (!localFilePath.isNullOrBlank()) {
            return !localFilePath.contains("/emulated/", ignoreCase = true) &&
                !localFilePath.startsWith("/data/", ignoreCase = true)
        }
        val uriStr = mediaStoreUri?.trim().orEmpty()
        if (uriStr.isBlank()) return false
        val lower = uriStr.lowercase()
        if (lower.startsWith("content://media/")) {
            return !lower.startsWith("content://media/external_primary/") &&
                !lower.startsWith("content://media/internal/")
        }
        if (lower.startsWith("content://com.android.externalstorage.documents/")) {
            val parsed = runCatching { Uri.parse(uriStr) }.getOrNull()
            val docId = runCatching {
                if (parsed != null) DocumentsContract.getDocumentId(parsed) else ""
            }.getOrElse {
                runCatching {
                    if (parsed != null) DocumentsContract.getTreeDocumentId(parsed) else ""
                }.getOrDefault("")
            }
            val volume = docId.substringBefore(':').trim()
            return volume.isNotBlank() && !volume.equals("primary", ignoreCase = true)
        }
        return true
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

    private fun resolveMediaStoreRelativePathForTree(
        subPath: String,
        isAudio: Boolean
    ): String? {
        val clean = subPath.trim('/')
        if (clean.isBlank()) return null
        val root = clean.substringBefore('/').lowercase()
        val allowedRoots = if (isAudio) {
            setOf("music")
        } else {
            setOf("movies", "dcim", "pictures")
        }
        return if (root in allowedRoots) clean else null
    }

    private fun copyFileToStream(
        sourceFile: File,
        out: java.io.OutputStream,
        expectedSize: Long,
        onProgress: ((Float) -> Unit)?
    ): Long {
        val sourceSize = expectedSize.coerceAtLeast(1L)
        val buf = ByteArray(256 * 1024)
        var copied = 0L
        var lastReportMs = 0L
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
        if (out is java.io.FileOutputStream) {
            runCatching { out.fd.sync() }
        }
        return copied
    }

    private fun saveViaMediaStoreVolume(
        context: Context,
        volumeName: String,
        relativePath: String,
        sourceFile: File,
        fileName: String,
        mimeType: String,
        extension: String,
        isAudio: Boolean,
        expectedSize: Long,
        onProgress: ((Float) -> Unit)?
    ): SavedMediaResult {
        val resolver = context.contentResolver
        val collection = if (isAudio) {
            MediaStore.Audio.Media.getContentUri(volumeName)
        } else {
            MediaStore.Video.Media.getContentUri(volumeName)
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        val insertedUri = resolver.insert(collection, values)
            ?: throw IOException("Cannot insert into MediaStore volume $volumeName.")
        try {
            val outStream = resolver.openOutputStream(insertedUri, "w")
                ?: throw IOException("Cannot open MediaStore output stream.")
            val copied = outStream.use { out ->
                copyFileToStream(sourceFile, out, expectedSize, onProgress)
            }
            if (copied != expectedSize) {
                throw IOException("Incomplete write to MediaStore ($copied of $expectedSize bytes).")
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(insertedUri, values, null, null)
            }
            MediaMuxerHelper.verifySavedMediaUri(context, insertedUri, sourceFile, extension)?.let { reason ->
                throw IOException(reason)
            }
            val actualDisplayName = runCatching {
                resolver.query(
                    insertedUri,
                    arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                    null,
                    null,
                    null
                )?.use { c ->
                    if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
                }
            }.getOrNull()?.takeIf { it.isNotBlank() } ?: fileName
            onProgress?.invoke(1f)
            return SavedMediaResult(
                displayName = actualDisplayName,
                localFilePath = null,
                mediaStoreUri = insertedUri.toString(),
                sizeBytes = expectedSize
            )
        } catch (e: Exception) {
            runCatching { resolver.delete(insertedUri, null, null) }
            if (e is IOException) throw e
            throw IOException("MediaStore write failed: ${e.message}", e)
        }
    }

    fun saveToDeviceMediaLibrary(
        context: Context,
        sourceFile: File,
        title: String,
        extension: String,
        isAudio: Boolean,
        folderName: String,
        customTreeUri: String? = null,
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
            "ts", "m2ts" -> "video/mp2t"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            else -> if (isAudio) "audio/mpeg" else "video/mp4"
        }

        val expectedSize = sourceFile.length()
        val sourceSize = expectedSize.coerceAtLeast(1L)

        if (!customTreeUri.isNullOrBlank()) {
            val resolver = context.contentResolver
            val treeUri = Uri.parse(customTreeUri)
            val parentDocId = DocumentsContract.getTreeDocumentId(treeUri).orEmpty()
            val volumeId = parentDocId.substringBefore(':').trim()
            val subPath = parentDocId.substringAfter(':', "").trim('/')
            var externalFailureReason: String? = null

            // 1) Prefer native MediaStore on Android Q+ for indexed SD cards / external volumes
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val matchedVolume = runCatching {
                    val vols = MediaStore.getExternalVolumeNames(context)
                    when {
                        volumeId.equals("primary", ignoreCase = true) -> MediaStore.VOLUME_EXTERNAL_PRIMARY
                        volumeId.isNotBlank() -> vols.firstOrNull { it.equals(volumeId, ignoreCase = true) }
                        else -> null
                    }
                }.getOrNull()
                val relPath = resolveMediaStoreRelativePathForTree(subPath, isAudio)
                if (matchedVolume != null && relPath != null) {
                    try {
                        return saveViaMediaStoreVolume(
                            context = context,
                            volumeName = matchedVolume,
                            relativePath = relPath,
                            sourceFile = sourceFile,
                            fileName = fileName,
                            mimeType = mimeType,
                            extension = extension,
                            isAudio = isAudio,
                            expectedSize = expectedSize,
                            onProgress = onProgress
                        )
                    } catch (e: Exception) {
                        externalFailureReason = e.message
                    }
                }
            }

            // 2) Fallback to SAF with single-owner AutoCloseOutputStream + strict post-write verification
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
            val createdUri = DocumentsContract.createDocument(resolver, parentDocUri, mimeType, fileName)
            if (createdUri != null) {
                try {
                    val pfd = runCatching { resolver.openFileDescriptor(createdUri, "w") }.getOrNull()
                    val copied = if (pfd != null) {
                        android.os.ParcelFileDescriptor.AutoCloseOutputStream(pfd).use { out ->
                            copyFileToStream(sourceFile, out, expectedSize, onProgress)
                        }
                    } else {
                        val outStream = resolver.openOutputStream(createdUri, "w")
                            ?: throw IOException("Cannot open output stream on selected SD card folder.")
                        outStream.use { out ->
                            copyFileToStream(sourceFile, out, expectedSize, onProgress)
                        }
                    }
                    if (copied != expectedSize) {
                        throw IOException("Incomplete copy to SD card / USB storage ($copied of $expectedSize bytes written).")
                    }
                    val reportedDocSize = runCatching {
                        resolver.query(
                            createdUri,
                            arrayOf(DocumentsContract.Document.COLUMN_SIZE),
                            null,
                            null,
                            null
                        )?.use { cursor ->
                            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else -1L
                        } ?: -1L
                    }.getOrDefault(-1L)
                    if (reportedDocSize > 0L && reportedDocSize < expectedSize) {
                        throw IOException("SD card / USB storage truncated the saved file ($reportedDocSize of $expectedSize bytes).")
                    }
                    MediaMuxerHelper.verifySavedMediaUri(context, createdUri, sourceFile, extension)?.let { reason ->
                        throw IOException("SD card / USB verification failed: $reason")
                    }
                    val actualSafName = runCatching {
                        resolver.query(
                            createdUri,
                            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                            null,
                            null,
                            null
                        )?.use { c ->
                            if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
                        }
                    }.getOrNull()?.takeIf { it.isNotBlank() } ?: fileName
                    onProgress?.invoke(1f)
                    return SavedMediaResult(
                        displayName = actualSafName,
                        localFilePath = null,
                        mediaStoreUri = createdUri.toString(),
                        sizeBytes = expectedSize
                    )
                } catch (e: Exception) {
                    runCatching { DocumentsContract.deleteDocument(resolver, createdUri) }
                    externalFailureReason = e.message ?: externalFailureReason
                }
            } else if (externalFailureReason == null) {
                externalFailureReason = "Cannot create file on selected SD card / USB folder."
            }

            // 3) If external SD/USB corrupted or rejected the verified video, save to Phone internal MediaStore if space allows
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val internalFree = getAvailableStorageBytes(context, null)
                if (internalFree >= expectedSize + 64L * 1024L * 1024L) {
                    val fallbackRelativeRoot = if (isAudio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES
                    val subFolder = folderName.trim().ifBlank { fallbackRelativeRoot }
                    val fallbackRelPath = if (subFolder.equals(fallbackRelativeRoot, ignoreCase = true)) {
                        "$fallbackRelativeRoot/VideoDownloader"
                    } else {
                        "$fallbackRelativeRoot/$subFolder"
                    }
                    val internalRes = runCatching {
                        saveViaMediaStoreVolume(
                            context = context,
                            volumeName = MediaStore.VOLUME_EXTERNAL_PRIMARY,
                            relativePath = fallbackRelPath,
                            sourceFile = sourceFile,
                            fileName = fileName,
                            mimeType = mimeType,
                            extension = extension,
                            isAudio = isAudio,
                            expectedSize = expectedSize,
                            onProgress = onProgress
                        )
                    }.getOrNull()
                    if (internalRes != null) {
                        return internalRes.copy(
                            fallbackWarning = externalFailureReason ?: "SD card corrupted or rejected the file."
                        )
                    }
                }
            }
            throw IOException(externalFailureReason ?: "Cannot write verified file to the selected SD card / USB folder.")
        }

        var insertedUri: Uri? = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val relativeRoot = if (isAudio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES
            val subFolder = folderName.trim().ifBlank { relativeRoot }
            val relativePath = if (subFolder.equals(relativeRoot, ignoreCase = true)) {
                "$relativeRoot/VideoDownloader"
            } else {
                "$relativeRoot/$subFolder"
            }
            val primaryRes = runCatching {
                saveViaMediaStoreVolume(
                    context = context,
                    volumeName = MediaStore.VOLUME_EXTERNAL_PRIMARY,
                    relativePath = relativePath,
                    sourceFile = sourceFile,
                    fileName = fileName,
                    mimeType = mimeType,
                    extension = extension,
                    isAudio = isAudio,
                    expectedSize = expectedSize,
                    onProgress = onProgress
                )
            }.getOrNull()
            if (primaryRes != null) {
                return primaryRes
            }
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
                out.flush()
                runCatching { out.fd.sync() }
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
