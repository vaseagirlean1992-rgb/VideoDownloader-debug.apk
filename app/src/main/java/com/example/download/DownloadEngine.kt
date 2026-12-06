package com.example.download

import android.content.Context
import android.media.RingtoneManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.example.data.local.AppDatabase
import com.example.data.local.DownloadDao
import com.example.data.local.DownloadStatus
import com.example.data.local.DownloadTaskEntity
import com.example.data.local.IgnoreRuleEntity
import com.example.data.local.MediaOutputType
import com.example.data.settings.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class DownloadEngine(
    private val context: Context,
    private val dao: DownloadDao,
    private val settingsRepository: SettingsRepository
) {
    val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    val parser = MediaStreamParser(okHttpClient)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<Long, Job>()

    init {
        scope.launch {
            if (dao.countIgnoreRules() == 0) {
                dao.insertIgnoreRules(
                    AppDatabase.DEFAULT_IGNORE_PATTERNS.map {
                        IgnoreRuleEntity(pattern = it, isPredefined = true, isEnabled = true)
                    }
                )
            }
        }
    }

    fun enqueueDownload(
        title: String,
        sourceUrl: String,
        streamUrl: String,
        formatTag: String,
        outputType: MediaOutputType,
        refererUrl: String? = null,
        userAgent: String? = null
    ) {
        scope.launch {
            val cleanTitle = title.ifBlank { "Media_${System.currentTimeMillis()}" }
            val taskId = dao.insertTask(
                DownloadTaskEntity(
                    title = cleanTitle,
                    sourceUrl = sourceUrl,
                    streamUrl = streamUrl,
                    formatTag = formatTag.lowercase(),
                    outputType = outputType.name,
                    status = DownloadStatus.QUEUED.name,
                    refererUrl = refererUrl,
                    userAgent = userAgent
                )
            )
            startTask(taskId)
        }
    }

    fun startTask(taskId: Long) {
        if (activeJobs[taskId]?.isActive == true) return
        val job = scope.launch {
            runTask(taskId)
        }
        activeJobs[taskId] = job
        job.invokeOnCompletion {
            activeJobs.remove(taskId)
            scope.launch {
                if (activeJobs.isEmpty()) {
                    DownloadForegroundService.stopService(context)
                }
            }
        }
    }

    fun pauseTask(taskId: Long) {
        activeJobs[taskId]?.cancel(PauseException())
        scope.launch {
            dao.getTaskById(taskId)?.let { task ->
                if (task.status != DownloadStatus.COMPLETED.name && task.status != DownloadStatus.CANCELLED.name) {
                    dao.updateTask(task.copy(status = DownloadStatus.PAUSED.name))
                }
            }
        }
    }

    fun pauseAll() {
        activeJobs.keys.toList().forEach { pauseTask(it) }
    }

    fun resumeAll() {
        scope.launch {
            val tasks = dao.observeActiveAndQueuedTasks().first()
            tasks.filter { it.status == DownloadStatus.PAUSED.name || it.status == DownloadStatus.FAILED.name }
                .forEach { startTask(it.id) }
        }
    }

    fun cancelTask(taskId: Long) {
        activeJobs[taskId]?.cancel(CancelException())
        scope.launch {
            dao.getTaskById(taskId)?.let { task ->
                cleanupWorkDir(taskId)
                dao.deleteTaskById(task.id)
            }
        }
    }

    private fun workDirFor(taskId: Long): File =
        File(context.cacheDir, "downloads/task_$taskId").apply { mkdirs() }

    private fun cleanupWorkDir(taskId: Long) {
        File(context.cacheDir, "downloads/task_$taskId").deleteRecursively()
    }

    private suspend fun runTask(taskId: Long) {
        var task = dao.getTaskById(taskId) ?: return
        val settings = settingsRepository.settingsFlow.first()
        val wantAudio = task.outputType == MediaOutputType.AUDIO.name

        try {
            task = task.copy(status = DownloadStatus.EXTRACTING.name, errorMessage = null)
            dao.updateTask(task)
            DownloadForegroundService.updateProgress(context, task.title, 0, "Analyzing stream...")

            var effectiveStreamUrl = task.streamUrl
            var parsed = parser.parseStreamPlaylist(effectiveStreamUrl, task.refererUrl, task.userAgent, wantAudio)

            // If user pasted a webpage URL directly, scan HTML for media URLs
            val isUnresolvedDirectPage = parsed is ParsedPlaylist.HtmlPage || (
                parsed is ParsedPlaylist.DirectMedia &&
                    task.sourceUrl == effectiveStreamUrl &&
                    !MediaStreamParser.hasExplicitMediaExtension(effectiveStreamUrl) &&
                    !MediaStreamParser.isAudioUrlHint(effectiveStreamUrl) &&
                    !effectiveStreamUrl.lowercase().contains("videoplayback")
                )
            if (isUnresolvedDirectPage) {
                val ignorePatterns = dao.getEnabledIgnoreRules().map { it.pattern }
                val (pageTitle, detected) = parser.extractStreamsFromWebpage(
                    pageUrl = effectiveStreamUrl,
                    ignorePatterns = ignorePatterns,
                    preferAudio = wantAudio
                )
                val best = detected.firstOrNull()
                    ?: throw IllegalStateException(
                        "No direct video/audio stream found in HTML. Use 'Open page & Extract media' to play the video in the in-app browser so the stream sniffer can capture it."
                    )
                effectiveStreamUrl = best.url
                task = task.copy(
                    title = if (task.title.startsWith("Media_")) pageTitle else task.title,
                    streamUrl = best.url,
                    formatTag = best.formatTag
                )
                dao.updateTask(task)
                parsed = parser.parseStreamPlaylist(best.url, task.sourceUrl, task.userAgent, wantAudio)
            }

            when (parsed) {
                is ParsedPlaylist.HtmlPage -> {
                    throw IllegalStateException("No direct playable audio/video stream found on this page. Open it in the in-app browser and press Play.")
                }

                is ParsedPlaylist.DrmProtected -> {
                    throw IllegalStateException(parsed.reason)
                }

                is ParsedPlaylist.DashMedia -> {
                    val workDir = workDirFor(taskId)
                    val totalSegs = parsed.segmentUrls.size
                    val initFile = parsed.initUrl?.let { initUrl ->
                        File(workDir, "init.mp4").also { f ->
                            if (!f.exists()) {
                                f.writeBytes(parser.fetchBytes(initUrl, task.refererUrl, task.userAgent))
                            }
                        }
                    }

                    val completedCounter = AtomicInteger(0)
                    val downloadedBytesCounter = AtomicLong(0L)
                    val segmentFiles = ArrayList<File>(totalSegs)
                    for (idx in 0 until totalSegs) {
                        val f = File(workDir, "dash_${idx.toString().padStart(5, '0')}.m4s")
                        segmentFiles.add(f)
                        if (f.exists() && f.length() > 0L) {
                            completedCounter.incrementAndGet()
                            downloadedBytesCounter.addAndGet(f.length())
                        }
                    }

                    task = task.copy(
                        status = DownloadStatus.DOWNLOADING.name,
                        totalSegments = totalSegs,
                        completedSegments = completedCounter.get(),
                        downloadedBytes = downloadedBytesCounter.get(),
                        progressPercent = ((completedCounter.get() * 100f) / totalSegs).toInt().coerceIn(0, 99)
                    )
                    dao.updateTask(task)

                    val semaphore = Semaphore(settings.maxConnections.coerceIn(1, 8))
                    val lastDbUpdate = AtomicLong(0L)

                    coroutineScope {
                        parsed.segmentUrls.mapIndexed { idx, segUrl ->
                            async {
                                val targetFile = segmentFiles[idx]
                                if (!targetFile.exists() || targetFile.length() == 0L) {
                                    semaphore.withPermit {
                                        val bytes = parser.fetchBytes(segUrl, task.refererUrl, task.userAgent)
                                        targetFile.writeBytes(bytes)
                                        val done = completedCounter.incrementAndGet()
                                        val totalB = downloadedBytesCounter.addAndGet(bytes.size.toLong())
                                        val now = System.currentTimeMillis()
                                        if (now - lastDbUpdate.get() > 350L || done == totalSegs) {
                                            lastDbUpdate.set(now)
                                            val pct = ((done * 95f) / totalSegs).toInt().coerceIn(1, 95)
                                            val updated = task.copy(
                                                progressPercent = pct,
                                                downloadedBytes = totalB,
                                                completedSegments = done
                                            )
                                            task = updated
                                            dao.updateTask(updated)
                                            DownloadForegroundService.updateProgress(
                                                context,
                                                task.title,
                                                pct,
                                                "${MediaStoreSaver.formatFileSize(totalB)} • $done/$totalSegs segments"
                                            )
                                        }
                                    }
                                }
                            }
                        }.awaitAll()
                    }

                    task = task.copy(status = DownloadStatus.MUXING.name, progressPercent = 97)
                    dao.updateTask(task)
                    DownloadForegroundService.updateProgress(context, task.title, 97, "Finalizing media file...")

                    val (mergedFile, ext) = MediaMuxerHelper.mergeSegmentsToOutput(
                        segmentFiles = segmentFiles,
                        initSegmentFile = initFile,
                        workDir = workDir,
                        wantAudioOnly = wantAudio || parsed.isAudio
                    )

                    finishAndPersist(task, mergedFile, ext, wantAudio || parsed.isAudio, settings.saveFolderName, settings.audioFolderName, settings)
                }

                is ParsedPlaylist.HlsMedia -> {
                    val workDir = workDirFor(taskId)
                    val totalSegs = parsed.segments.size
                    val initFile = parsed.initSegmentUrl?.let { initUrl ->
                        File(workDir, "init.mp4").also { f ->
                            if (!f.exists()) {
                                f.writeBytes(parser.fetchBytes(initUrl, task.refererUrl, task.userAgent))
                            }
                        }
                    }

                    val keyCache = ConcurrentHashMap<String, ByteArray>()
                    val completedCounter = AtomicInteger(0)
                    val downloadedBytesCounter = AtomicLong(0L)
                    val segmentFiles = ArrayList<File>(totalSegs)
                    for (idx in 0 until totalSegs) {
                        val f = File(workDir, "seg_${idx.toString().padStart(5, '0')}.ts")
                        segmentFiles.add(f)
                        if (f.exists() && f.length() > 0L) {
                            completedCounter.incrementAndGet()
                            downloadedBytesCounter.addAndGet(f.length())
                        }
                    }

                    task = task.copy(
                        status = DownloadStatus.DOWNLOADING.name,
                        totalSegments = totalSegs,
                        completedSegments = completedCounter.get(),
                        downloadedBytes = downloadedBytesCounter.get(),
                        progressPercent = ((completedCounter.get() * 100f) / totalSegs).toInt().coerceIn(0, 99)
                    )
                    dao.updateTask(task)

                    val semaphore = Semaphore(settings.maxConnections.coerceIn(1, 8))
                    val lastDbUpdate = AtomicLong(0L)

                    coroutineScope {
                        parsed.segments.mapIndexed { idx, segment ->
                            async {
                                val targetFile = segmentFiles[idx]
                                if (!targetFile.exists() || targetFile.length() == 0L) {
                                    semaphore.withPermit {
                                        var bytes = parser.fetchBytes(segment.url, task.refererUrl, task.userAgent)
                                        if (segment.keyUrl != null) {
                                            val key = keyCache.getOrPut(segment.keyUrl) {
                                                parser.fetchBytes(segment.keyUrl, task.refererUrl, task.userAgent)
                                            }
                                            bytes = parser.decryptAes128(bytes, key, segment.keyIvHex, idx)
                                        }
                                        targetFile.writeBytes(bytes)
                                        val done = completedCounter.incrementAndGet()
                                        val totalB = downloadedBytesCounter.addAndGet(bytes.size.toLong())
                                        val now = System.currentTimeMillis()
                                        if (now - lastDbUpdate.get() > 350L || done == totalSegs) {
                                            lastDbUpdate.set(now)
                                            val pct = ((done * 95f) / totalSegs).toInt().coerceIn(1, 95)
                                            val updated = task.copy(
                                                progressPercent = pct,
                                                downloadedBytes = totalB,
                                                completedSegments = done
                                            )
                                            task = updated
                                            dao.updateTask(updated)
                                            DownloadForegroundService.updateProgress(
                                                context,
                                                task.title,
                                                pct,
                                                "${MediaStoreSaver.formatFileSize(totalB)} • $done/$totalSegs segments"
                                            )
                                        }
                                    }
                                }
                            }
                        }.awaitAll()
                    }

                    task = task.copy(status = DownloadStatus.MUXING.name, progressPercent = 97)
                    dao.updateTask(task)
                    DownloadForegroundService.updateProgress(context, task.title, 97, "Finalizing media file...")

                    val (mergedFile, ext) = MediaMuxerHelper.mergeSegmentsToOutput(
                        segmentFiles = segmentFiles,
                        initSegmentFile = initFile,
                        workDir = workDir,
                        wantAudioOnly = wantAudio
                    )

                    finishAndPersist(task, mergedFile, ext, wantAudio, settings.saveFolderName, settings.audioFolderName, settings)
                }

                is ParsedPlaylist.DirectMedia -> {
                    val workDir = workDirFor(taskId)
                    val ext = parsed.formatTag
                    val tempFile = File(workDir, "direct.$ext")
                    val existingBytes = if (tempFile.exists()) tempFile.length() else 0L

                    val reqBuilder = Request.Builder()
                        .url(parsed.url)
                        .header("User-Agent", task.userAgent ?: MediaStreamParser.DEFAULT_USER_AGENT)
                    if (!task.refererUrl.isNullOrBlank()) {
                        reqBuilder.header("Referer", task.refererUrl!!)
                    }
                    MediaStreamParser.safeCookieFor(parsed.url)?.let { cookie ->
                        reqBuilder.header("Cookie", cookie)
                    }
                    if (existingBytes > 0L) {
                        reqBuilder.header("Range", "bytes=$existingBytes-")
                    }

                    okHttpClient.newCall(reqBuilder.build()).execute().use { response ->
                        if (!response.isSuccessful && response.code != 206) {
                            throw IllegalStateException("HTTP ${response.code} downloading media")
                        }
                        val append = response.code == 206 && existingBytes > 0L
                        val body = response.body ?: throw IllegalStateException("Empty response body")
                        val contentLen = body.contentLength()
                        val totalBytes = if (contentLen > 0) {
                            if (append) existingBytes + contentLen else contentLen
                        } else 0L

                        task = task.copy(
                            status = DownloadStatus.DOWNLOADING.name,
                            totalBytes = totalBytes,
                            downloadedBytes = if (append) existingBytes else 0L
                        )
                        dao.updateTask(task)

                        var downloaded = if (append) existingBytes else 0L
                        var lastUpdate = 0L
                        val buf = ByteArray(16 * 1024)

                        body.byteStream().use { input ->
                            FileOutputStream(tempFile, append).use { out ->
                                while (true) {
                                    val read = input.read(buf)
                                    if (read == -1) break
                                    out.write(buf, 0, read)
                                    downloaded += read
                                    val now = System.currentTimeMillis()
                                    if (now - lastUpdate > 350L) {
                                        lastUpdate = now
                                        val pct = if (totalBytes > 0) {
                                            ((downloaded * 95f) / totalBytes).toInt().coerceIn(1, 95)
                                        } else 50
                                        task = task.copy(
                                            progressPercent = pct,
                                            downloadedBytes = downloaded
                                        )
                                        dao.updateTask(task)
                                        DownloadForegroundService.updateProgress(
                                            context,
                                            task.title,
                                            pct,
                                            MediaStoreSaver.formatFileSize(downloaded) +
                                                if (totalBytes > 0) " / ${MediaStoreSaver.formatFileSize(totalBytes)}" else ""
                                        )
                                    }
                                }
                            }
                        }
                    }

                    val isAlreadyAudio = parsed.isAudio || MediaStreamParser.isAudioFormat(ext)
                    val (finalFile, finalExt) = if (wantAudio && !isAlreadyAudio) {
                        task = task.copy(status = DownloadStatus.MUXING.name, progressPercent = 97)
                        dao.updateTask(task)
                        MediaMuxerHelper.extractAudioFromVideoFile(tempFile, workDir)
                    } else {
                        tempFile to ext
                    }

                    finishAndPersist(task, finalFile, finalExt, wantAudio, settings.saveFolderName, settings.audioFolderName, settings)
                }
            }
        } catch (e: CancellationException) {
            if (e is CancelException) {
                cleanupWorkDir(taskId)
            } else {
                // Paused or coroutine cancelled gracefully
                dao.getTaskById(taskId)?.let { latest ->
                    if (latest.status != DownloadStatus.CANCELLED.name && latest.status != DownloadStatus.COMPLETED.name) {
                        dao.updateTask(latest.copy(status = DownloadStatus.PAUSED.name))
                    }
                }
            }
        } catch (e: Exception) {
            dao.getTaskById(taskId)?.let { latest ->
                dao.updateTask(
                    latest.copy(
                        status = DownloadStatus.FAILED.name,
                        errorMessage = e.message ?: "Download failed"
                    )
                )
            }
            notifyCompletion(settings.soundNotificationEnabled, settings.vibrateNotificationEnabled)
        }
    }

    private suspend fun finishAndPersist(
        task: DownloadTaskEntity,
        finalFile: File,
        ext: String,
        isAudio: Boolean,
        videoFolder: String,
        audioFolder: String,
        settings: com.example.data.settings.DownloaderSettings
    ) {
        val durationMs = MediaMuxerHelper.readDurationMs(finalFile)
        val saved = MediaStoreSaver.saveToDeviceMediaLibrary(
            context = context,
            sourceFile = finalFile,
            title = task.title,
            extension = ext,
            isAudio = isAudio,
            folderName = if (isAudio) audioFolder else videoFolder
        )
        cleanupWorkDir(task.id)
        dao.updateTask(
            task.copy(
                title = saved.displayName,
                formatTag = ext,
                status = DownloadStatus.COMPLETED.name,
                progressPercent = 100,
                downloadedBytes = saved.sizeBytes,
                totalBytes = saved.sizeBytes,
                localFilePath = saved.localFilePath,
                mediaStoreUri = saved.mediaStoreUri,
                durationMs = durationMs,
                completedAt = System.currentTimeMillis(),
                errorMessage = null
            )
        )
        notifyCompletion(settings.soundNotificationEnabled, settings.vibrateNotificationEnabled)
    }

    private fun notifyCompletion(sound: Boolean, vibrate: Boolean) {
        if (sound) {
            try {
                val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                RingtoneManager.getRingtone(context, uri)?.play()
            } catch (_: Exception) {
            }
        }
        if (vibrate) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val vm = context.getSystemService(VibratorManager::class.java)
                    vm.defaultVibrator.vibrate(VibrationEffect.createOneShot(180, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION")
                    val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        vibrator.vibrate(VibrationEffect.createOneShot(180, VibrationEffect.DEFAULT_AMPLITUDE))
                    } else {
                        @Suppress("DEPRECATION")
                        vibrator.vibrate(180)
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private class PauseException : CancellationException("Paused by user")
    private class CancelException : CancellationException("Cancelled by user")
}
