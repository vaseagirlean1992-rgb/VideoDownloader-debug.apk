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

            executeParsedPlaylist(task, parsed, wantAudio, settings, depth = 0)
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

    private suspend fun executeParsedPlaylist(
        initialTask: DownloadTaskEntity,
        parsed: ParsedPlaylist,
        wantAudio: Boolean,
        settings: com.example.data.settings.DownloaderSettings,
        depth: Int
    ) {
        var task = initialTask
        val taskId = task.id
        when (parsed) {
            is ParsedPlaylist.HtmlPage -> {
                throw IllegalStateException("No direct playable audio/video stream found on this page. Open it in the in-app browser and press Play.")
            }

            is ParsedPlaylist.DrmProtected -> {
                throw IllegalStateException(parsed.reason)
            }

            is ParsedPlaylist.DashMedia -> {
                val workDir = workDirFor(taskId)
                val useAudioOnlyTrack = wantAudio || parsed.isAudio
                val videoSegUrls = if (wantAudio && parsed.pairedAudioSegmentUrls.isNotEmpty()) {
                    parsed.pairedAudioSegmentUrls
                } else {
                    parsed.segmentUrls
                }
                val videoInitUrl = if (wantAudio && parsed.pairedAudioSegmentUrls.isNotEmpty()) {
                    parsed.pairedAudioInitUrl
                } else {
                    parsed.initUrl
                }
                val audioSegUrls = if (!useAudioOnlyTrack) parsed.pairedAudioSegmentUrls else emptyList()
                val audioInitUrl = if (!useAudioOnlyTrack) parsed.pairedAudioInitUrl else null

                val totalSegs = videoSegUrls.size + audioSegUrls.size
                val initFile = videoInitUrl?.let { initUrl ->
                    File(workDir, "init.mp4").also { f ->
                        if (!f.exists()) {
                            f.writeBytes(parser.fetchBytes(initUrl, task.refererUrl, task.userAgent))
                        }
                    }
                }
                val audInitFile = audioInitUrl?.let { initUrl ->
                    File(workDir, "aud_init.mp4").also { f ->
                        if (!f.exists()) {
                            f.writeBytes(parser.fetchBytes(initUrl, task.refererUrl, task.userAgent))
                        }
                    }
                }

                val completedCounter = AtomicInteger(0)
                val downloadedBytesCounter = AtomicLong(0L)
                val segmentFiles = ArrayList<File>(videoSegUrls.size)
                for (idx in videoSegUrls.indices) {
                    val f = File(workDir, "dash_${idx.toString().padStart(5, '0')}.m4s")
                    segmentFiles.add(f)
                    if (f.exists() && f.length() > 0L) {
                        completedCounter.incrementAndGet()
                        downloadedBytesCounter.addAndGet(f.length())
                    }
                }
                val audioSegmentFiles = ArrayList<File>(audioSegUrls.size)
                for (idx in audioSegUrls.indices) {
                    val f = File(workDir, "aud_dash_${idx.toString().padStart(5, '0')}.m4s")
                    audioSegmentFiles.add(f)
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
                    progressPercent = if (totalSegs > 0) ((completedCounter.get() * 100f) / totalSegs).toInt().coerceIn(0, 99) else 0
                )
                dao.updateTask(task)

                val semaphore = Semaphore(settings.maxConnections.coerceIn(1, 8))
                val lastDbUpdate = AtomicLong(0L)

                coroutineScope {
                    val videoJobs = videoSegUrls.mapIndexed { idx, segUrl ->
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
                    }
                    val audioJobs = audioSegUrls.mapIndexed { idx, segUrl ->
                        async {
                            val targetFile = audioSegmentFiles[idx]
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
                    }
                    (videoJobs + audioJobs).awaitAll()
                }

                val directAudioFile = if (!useAudioOnlyTrack && audioSegUrls.isEmpty() && !parsed.pairedAudioDirectUrl.isNullOrBlank()) {
                    try {
                        val fmt = MediaStreamParser.detectFormatFromUrl(parsed.pairedAudioDirectUrl)
                        File(workDir, "aud_direct.$fmt").also { f ->
                            if (!f.exists() || f.length() == 0L) {
                                downloadDirectStreamToFile(parsed.pairedAudioDirectUrl, f, task.refererUrl, task.userAgent)
                            }
                        }.takeIf { it.exists() && it.length() > 0L }
                    } catch (_: Exception) {
                        null
                    }
                } else null

                task = task.copy(status = DownloadStatus.MUXING.name, progressPercent = 97)
                dao.updateTask(task)
                DownloadForegroundService.updateProgress(context, task.title, 97, "Finalizing media file...")

                val (mergedFile, ext) = MediaMuxerHelper.mergeSegmentsToOutput(
                    segmentFiles = segmentFiles,
                    initSegmentFile = initFile,
                    workDir = workDir,
                    wantAudioOnly = useAudioOnlyTrack,
                    audioSegmentFiles = audioSegmentFiles,
                    audioInitSegmentFile = audInitFile,
                    directAudioFile = directAudioFile
                )

                finishAndPersist(task, mergedFile, ext, useAudioOnlyTrack, settings.saveFolderName, settings.audioFolderName, settings)
            }

            is ParsedPlaylist.HlsMedia -> {
                val workDir = workDirFor(taskId)
                val audioSegs = if (!wantAudio) parsed.pairedAudioSegments else emptyList()
                val totalSegs = parsed.segments.size + audioSegs.size
                val initFile = parsed.initSegmentUrl?.let { initUrl ->
                    File(workDir, "init.mp4").also { f ->
                        if (!f.exists()) {
                            f.writeBytes(parser.fetchBytes(initUrl, task.refererUrl, task.userAgent))
                        }
                    }
                }
                val audInitFile = if (!wantAudio) {
                    parsed.pairedAudioInitUrl?.let { initUrl ->
                        File(workDir, "aud_init.mp4").also { f ->
                            if (!f.exists()) {
                                f.writeBytes(parser.fetchBytes(initUrl, task.refererUrl, task.userAgent))
                            }
                        }
                    }
                } else null

                val keyCache = ConcurrentHashMap<String, ByteArray>()
                val completedCounter = AtomicInteger(0)
                val downloadedBytesCounter = AtomicLong(0L)
                val segmentFiles = ArrayList<File>(parsed.segments.size)
                for (idx in parsed.segments.indices) {
                    val f = File(workDir, "seg_${idx.toString().padStart(5, '0')}.ts")
                    segmentFiles.add(f)
                    if (f.exists() && f.length() > 0L) {
                        completedCounter.incrementAndGet()
                        downloadedBytesCounter.addAndGet(f.length())
                    }
                }
                val audioSegmentFiles = ArrayList<File>(audioSegs.size)
                for (idx in audioSegs.indices) {
                    val f = File(workDir, "aud_seg_${idx.toString().padStart(5, '0')}.ts")
                    audioSegmentFiles.add(f)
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
                    progressPercent = if (totalSegs > 0) ((completedCounter.get() * 100f) / totalSegs).toInt().coerceIn(0, 99) else 0
                )
                dao.updateTask(task)

                val semaphore = Semaphore(settings.maxConnections.coerceIn(1, 8))
                val lastDbUpdate = AtomicLong(0L)

                coroutineScope {
                    val videoJobs = parsed.segments.mapIndexed { idx, segment ->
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
                    }
                    val audioJobs = audioSegs.mapIndexed { idx, segment ->
                        async {
                            val targetFile = audioSegmentFiles[idx]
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
                    }
                    (videoJobs + audioJobs).awaitAll()
                }

                val directAudioFile = if (!wantAudio && audioSegs.isEmpty() && !parsed.pairedAudioDirectUrl.isNullOrBlank()) {
                    try {
                        val fmt = MediaStreamParser.detectFormatFromUrl(parsed.pairedAudioDirectUrl)
                        File(workDir, "aud_direct.$fmt").also { f ->
                            if (!f.exists() || f.length() == 0L) {
                                downloadDirectStreamToFile(parsed.pairedAudioDirectUrl, f, task.refererUrl, task.userAgent)
                            }
                        }.takeIf { it.exists() && it.length() > 0L }
                    } catch (_: Exception) {
                        null
                    }
                } else null

                task = task.copy(status = DownloadStatus.MUXING.name, progressPercent = 97)
                dao.updateTask(task)
                DownloadForegroundService.updateProgress(context, task.title, 97, "Finalizing media file...")

                val (mergedFile, ext) = MediaMuxerHelper.mergeSegmentsToOutput(
                    segmentFiles = segmentFiles,
                    initSegmentFile = initFile,
                    workDir = workDir,
                    wantAudioOnly = wantAudio,
                    audioSegmentFiles = audioSegmentFiles,
                    audioInitSegmentFile = audInitFile,
                    directAudioFile = directAudioFile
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
                    .header("Accept", "*/*")
                if (!task.refererUrl.isNullOrBlank()) {
                    reqBuilder.header("Referer", task.refererUrl!!)
                    MediaStreamParser.originFromUrl(task.refererUrl)?.let { origin ->
                        reqBuilder.header("Origin", origin)
                    }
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
                                        ((downloaded * 90f) / totalBytes).toInt().coerceIn(1, 90)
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

                // Guard against servers returning an #EXTM3U playlist, MPD XML, or HTML/JSON error instead of media bytes
                if (tempFile.exists() && tempFile.length() in 1L..262_144L) {
                    val preview = tempFile.inputStream().use { inp ->
                        val headBuf = ByteArray(1024)
                        val n = inp.read(headBuf)
                        if (n > 0) String(headBuf, 0, n, Charsets.UTF_8).trimStart() else ""
                    }
                    if (preview.startsWith("#EXTM3U") && depth < 2) {
                        val fullText = tempFile.readText(Charsets.UTF_8)
                        tempFile.delete()
                        val reparsed = parser.parseHlsPlaylistText(
                            streamUrl = parsed.url,
                            body = fullText,
                            referer = task.refererUrl,
                            userAgent = task.userAgent,
                            preferAudio = wantAudio,
                            pairedAudioUrl = parsed.pairedAudioUrl
                        )
                        executeParsedPlaylist(task, reparsed, wantAudio, settings, depth + 1)
                        return
                    }
                    if ((preview.startsWith("<!doctype", true) ||
                            preview.startsWith("<html", true) ||
                            preview.startsWith("<error", true) ||
                            preview.startsWith("{") ||
                            preview.startsWith("[")) &&
                        !MediaMuxerHelper.hasPlayableMediaTrack(tempFile)
                    ) {
                        val len = tempFile.length()
                        cleanupWorkDir(taskId)
                        throw IllegalStateException(
                            "Server returned an HTML/JSON error ($len B) instead of video. Reload the page in browser and tap Play again."
                        )
                    }
                }

                val isAlreadyAudio = parsed.isAudio || MediaStreamParser.isAudioFormat(ext)
                val (finalFile, finalExt) = when {
                    wantAudio && !isAlreadyAudio -> {
                        task = task.copy(status = DownloadStatus.MUXING.name, progressPercent = 97)
                        dao.updateTask(task)
                        MediaMuxerHelper.extractAudioFromVideoFile(tempFile, workDir)
                    }
                    !wantAudio && !isAlreadyAudio && !parsed.pairedAudioUrl.isNullOrBlank() -> {
                        task = task.copy(status = DownloadStatus.MUXING.name, progressPercent = 93)
                        dao.updateTask(task)
                        DownloadForegroundService.updateProgress(context, task.title, 93, "Downloading & merging audio...")
                        val pairedAudioFile = resolveAndDownloadPairedAudio(
                            audioUrl = parsed.pairedAudioUrl,
                            workDir = workDir,
                            refererUrl = task.refererUrl,
                            userAgent = task.userAgent,
                            maxConnections = settings.maxConnections
                        )
                        if (pairedAudioFile != null) {
                            MediaMuxerHelper.mergeDirectVideoAndAudio(tempFile, pairedAudioFile, workDir)
                        } else {
                            tempFile to ext
                        }
                    }
                    else -> tempFile to ext
                }

                finishAndPersist(task, finalFile, finalExt, wantAudio, settings.saveFolderName, settings.audioFolderName, settings)
            }
        }
    }

    private fun downloadDirectStreamToFile(
        url: String,
        targetFile: File,
        refererUrl: String?,
        userAgent: String?
    ) {
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent ?: MediaStreamParser.DEFAULT_USER_AGENT)
            .header("Accept", "*/*")
        if (!refererUrl.isNullOrBlank()) {
            reqBuilder.header("Referer", refererUrl)
            MediaStreamParser.originFromUrl(refererUrl)?.let { origin ->
                reqBuilder.header("Origin", origin)
            }
        }
        MediaStreamParser.safeCookieFor(url)?.let { cookie ->
            reqBuilder.header("Cookie", cookie)
        }
        okHttpClient.newCall(reqBuilder.build()).execute().use { response ->
            if (!response.isSuccessful && response.code != 206) {
                throw IllegalStateException("HTTP ${response.code} downloading paired audio")
            }
            val body = response.body ?: throw IllegalStateException("Empty paired audio response")
            body.byteStream().use { input ->
                FileOutputStream(targetFile).use { out ->
                    input.copyTo(out)
                }
            }
        }
    }

    private suspend fun resolveAndDownloadPairedAudio(
        audioUrl: String,
        workDir: File,
        refererUrl: String?,
        userAgent: String?,
        maxConnections: Int
    ): File? {
        return try {
            val cleanAudio = MediaStreamParser.stripInternalFragments(audioUrl)
            when (val parsed = parser.parseStreamPlaylist(cleanAudio, refererUrl, userAgent, preferAudio = true)) {
                is ParsedPlaylist.DirectMedia -> {
                    val out = File(workDir, "paired_audio.${parsed.formatTag}")
                    if (!out.exists() || out.length() == 0L) {
                        downloadDirectStreamToFile(parsed.url, out, refererUrl, userAgent)
                    }
                    out.takeIf { it.exists() && it.length() > 0L }
                }
                is ParsedPlaylist.HlsMedia -> {
                    val initFile = parsed.initSegmentUrl?.let { initUrl ->
                        File(workDir, "aud_init.mp4").also { f ->
                            if (!f.exists()) f.writeBytes(parser.fetchBytes(initUrl, refererUrl, userAgent))
                        }
                    }
                    val keyCache = ConcurrentHashMap<String, ByteArray>()
                    val semaphore = Semaphore(maxConnections.coerceIn(1, 8))
                    val segFiles = ArrayList<File>(parsed.segments.size)
                    for (idx in parsed.segments.indices) {
                        segFiles.add(File(workDir, "aud_seg_${idx.toString().padStart(5, '0')}.ts"))
                    }
                    coroutineScope {
                        parsed.segments.mapIndexed { idx, segment ->
                            async {
                                val targetFile = segFiles[idx]
                                if (!targetFile.exists() || targetFile.length() == 0L) {
                                    semaphore.withPermit {
                                        var bytes = parser.fetchBytes(segment.url, refererUrl, userAgent)
                                        if (segment.keyUrl != null) {
                                            val key = keyCache.getOrPut(segment.keyUrl) {
                                                parser.fetchBytes(segment.keyUrl, refererUrl, userAgent)
                                            }
                                            bytes = parser.decryptAes128(bytes, key, segment.keyIvHex, idx)
                                        }
                                        targetFile.writeBytes(bytes)
                                    }
                                }
                            }
                        }.awaitAll()
                    }
                    val (mergedAudio, _) = MediaMuxerHelper.mergeSegmentsToOutput(
                        segmentFiles = segFiles,
                        initSegmentFile = initFile,
                        workDir = workDir,
                        wantAudioOnly = true
                    )
                    mergedAudio.takeIf { it.exists() && it.length() > 0L }
                }
                is ParsedPlaylist.DashMedia -> {
                    val initFile = parsed.initUrl?.let { initUrl ->
                        File(workDir, "aud_init.mp4").also { f ->
                            if (!f.exists()) f.writeBytes(parser.fetchBytes(initUrl, refererUrl, userAgent))
                        }
                    }
                    val semaphore = Semaphore(maxConnections.coerceIn(1, 8))
                    val segFiles = ArrayList<File>(parsed.segmentUrls.size)
                    for (idx in parsed.segmentUrls.indices) {
                        segFiles.add(File(workDir, "aud_dash_${idx.toString().padStart(5, '0')}.m4s"))
                    }
                    coroutineScope {
                        parsed.segmentUrls.mapIndexed { idx, segUrl ->
                            async {
                                val targetFile = segFiles[idx]
                                if (!targetFile.exists() || targetFile.length() == 0L) {
                                    semaphore.withPermit {
                                        targetFile.writeBytes(parser.fetchBytes(segUrl, refererUrl, userAgent))
                                    }
                                }
                            }
                        }.awaitAll()
                    }
                    val (mergedAudio, _) = MediaMuxerHelper.mergeSegmentsToOutput(
                        segmentFiles = segFiles,
                        initSegmentFile = initFile,
                        workDir = workDir,
                        wantAudioOnly = true
                    )
                    mergedAudio.takeIf { it.exists() && it.length() > 0L }
                }
                else -> null
            }
        } catch (_: Exception) {
            null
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
        if (!finalFile.exists() || finalFile.length() < 512L || !MediaMuxerHelper.hasPlayableMediaTrack(finalFile)) {
            val badLen = if (finalFile.exists()) finalFile.length() else 0L
            cleanupWorkDir(task.id)
            throw IllegalStateException(
                "Downloaded file is not playable (${MediaStoreSaver.formatFileSize(badLen)}). The stream may be DRM-protected or expired."
            )
        }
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
