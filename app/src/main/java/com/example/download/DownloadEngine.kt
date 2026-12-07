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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class DownloadLiveStats(
    val bytesPerSecond: Long = 0L,
    val etaSeconds: Long? = null
)

class DownloadEngine(
    private val context: Context,
    private val dao: DownloadDao,
    private val settingsRepository: SettingsRepository
) {
    val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(
            Dispatcher().apply {
                maxRequests = 64
                maxRequestsPerHost = 24
            }
        )
        .connectionPool(ConnectionPool(24, 5, TimeUnit.MINUTES))
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    val parser = MediaStreamParser(okHttpClient)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<Long, Job>()
    private val _liveStats = MutableStateFlow<Map<Long, DownloadLiveStats>>(emptyMap())
    val liveStats: StateFlow<Map<Long, DownloadLiveStats>> = _liveStats.asStateFlow()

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
            clearLiveStats(taskId)
            scope.launch {
                if (activeJobs.isEmpty()) {
                    DownloadForegroundService.stopService(context)
                }
            }
        }
    }

    private fun updateLiveStats(taskId: Long, stats: DownloadLiveStats) {
        _liveStats.update { cur -> cur + (taskId to stats) }
    }

    private fun clearLiveStats(taskId: Long) {
        _liveStats.update { cur -> if (cur.containsKey(taskId)) cur - taskId else cur }
    }

    fun pauseTask(taskId: Long) {
        activeJobs[taskId]?.cancel(PauseException())
        clearLiveStats(taskId)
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

                val effectiveConns = (if (totalSegs >= 100) maxOf(settings.maxConnections, 10) else settings.maxConnections)
                    .coerceIn(1, 16)
                val originHeader = MediaStreamParser.originFromUrl(task.refererUrl)
                val cachedCookie = (videoSegUrls.firstOrNull() ?: audioSegUrls.firstOrNull())?.let {
                    MediaStreamParser.safeCookieFor(it)
                }
                val lastDbUpdate = AtomicLong(0L)
                val nextIndex = AtomicInteger(0)
                val videoCount = videoSegUrls.size
                val workerCount = effectiveConns.coerceAtMost(totalSegs.coerceAtLeast(1))
                val etaTracker = ProgressEtaTracker(
                    initialBytes = downloadedBytesCounter.get(),
                    initialUnits = completedCounter.get().toLong(),
                    totalUnits = totalSegs.toLong()
                )

                coroutineScope {
                    val workers = List(workerCount) {
                        async {
                            val copyBuf = ByteArray(64 * 1024)
                            while (true) {
                                val flatIdx = nextIndex.getAndIncrement()
                                if (flatIdx >= totalSegs) break
                                val isVideoSeg = flatIdx < videoCount
                                val segUrl = if (isVideoSeg) videoSegUrls[flatIdx] else audioSegUrls[flatIdx - videoCount]
                                val targetFile = if (isVideoSeg) segmentFiles[flatIdx] else audioSegmentFiles[flatIdx - videoCount]
                                if (targetFile.exists() && targetFile.length() > 0L) continue

                                val writtenBytes = downloadSegmentToFile(
                                    url = segUrl,
                                    targetFile = targetFile,
                                    referer = task.refererUrl,
                                    originHeader = originHeader,
                                    userAgent = task.userAgent,
                                    cachedCookie = cachedCookie,
                                    copyBuf = copyBuf
                                )
                                val done = completedCounter.incrementAndGet()
                                val totalB = downloadedBytesCounter.addAndGet(writtenBytes)
                                val now = System.currentTimeMillis()
                                val prev = lastDbUpdate.get()
                                if ((now - prev > 500L && lastDbUpdate.compareAndSet(prev, now)) || done == totalSegs) {
                                    val pct = ((done * 95f) / totalSegs).toInt().coerceIn(1, 95)
                                    val stats = etaTracker.sample(totalB, done.toLong(), now)
                                    updateLiveStats(taskId, stats)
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
                                        formatSegmentedNotificationDetail(totalB, done, totalSegs, stats)
                                    )
                                }
                            }
                        }
                    }
                    workers.awaitAll()
                }
                clearLiveStats(taskId)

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

                val effectiveConns = (if (totalSegs >= 100) maxOf(settings.maxConnections, 10) else settings.maxConnections)
                    .coerceIn(1, 16)
                val originHeader = MediaStreamParser.originFromUrl(task.refererUrl)
                val cachedCookie = (parsed.segments.firstOrNull()?.url ?: audioSegs.firstOrNull()?.url)?.let {
                    MediaStreamParser.safeCookieFor(it)
                }
                val lastDbUpdate = AtomicLong(0L)
                val nextIndex = AtomicInteger(0)
                val videoCount = parsed.segments.size
                val workerCount = effectiveConns.coerceAtMost(totalSegs.coerceAtLeast(1))
                val etaTracker = ProgressEtaTracker(
                    initialBytes = downloadedBytesCounter.get(),
                    initialUnits = completedCounter.get().toLong(),
                    totalUnits = totalSegs.toLong()
                )

                coroutineScope {
                    val workers = List(workerCount) {
                        async {
                            val copyBuf = ByteArray(64 * 1024)
                            while (true) {
                                val flatIdx = nextIndex.getAndIncrement()
                                if (flatIdx >= totalSegs) break
                                val isVideoSeg = flatIdx < videoCount
                                val localIdx = if (isVideoSeg) flatIdx else flatIdx - videoCount
                                val segment = if (isVideoSeg) parsed.segments[localIdx] else audioSegs[localIdx]
                                val targetFile = if (isVideoSeg) segmentFiles[localIdx] else audioSegmentFiles[localIdx]
                                if (targetFile.exists() && targetFile.length() > 0L) continue

                                val keyBytes = segment.keyUrl?.let { kUrl ->
                                    keyCache.getOrPut(kUrl) {
                                        parser.fetchBytes(kUrl, task.refererUrl, task.userAgent)
                                    }
                                }
                                val writtenBytes = downloadSegmentToFile(
                                    url = segment.url,
                                    targetFile = targetFile,
                                    referer = task.refererUrl,
                                    originHeader = originHeader,
                                    userAgent = task.userAgent,
                                    cachedCookie = cachedCookie,
                                    keyBytes = keyBytes,
                                    keyIvHex = segment.keyIvHex,
                                    segIndex = localIdx,
                                    copyBuf = copyBuf
                                )
                                val done = completedCounter.incrementAndGet()
                                val totalB = downloadedBytesCounter.addAndGet(writtenBytes)
                                val now = System.currentTimeMillis()
                                val prev = lastDbUpdate.get()
                                if ((now - prev > 500L && lastDbUpdate.compareAndSet(prev, now)) || done == totalSegs) {
                                    val pct = ((done * 95f) / totalSegs).toInt().coerceIn(1, 95)
                                    val stats = etaTracker.sample(totalB, done.toLong(), now)
                                    updateLiveStats(taskId, stats)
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
                                        formatSegmentedNotificationDetail(totalB, done, totalSegs, stats)
                                    )
                                }
                            }
                        }
                    }
                    workers.awaitAll()
                }
                clearLiveStats(taskId)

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
                    val buf = ByteArray(128 * 1024)
                    val etaTracker = ProgressEtaTracker(
                        initialBytes = downloaded,
                        initialUnits = downloaded,
                        totalUnits = totalBytes
                    )

                    body.byteStream().use { input ->
                        FileOutputStream(tempFile, append).use { out ->
                            while (true) {
                                val read = input.read(buf)
                                if (read == -1) break
                                out.write(buf, 0, read)
                                downloaded += read
                                val now = System.currentTimeMillis()
                                if (now - lastUpdate > 450L) {
                                    lastUpdate = now
                                    val pct = if (totalBytes > 0) {
                                        ((downloaded * 90f) / totalBytes).toInt().coerceIn(1, 90)
                                    } else 50
                                    val stats = etaTracker.sample(downloaded, downloaded, now)
                                    updateLiveStats(taskId, stats)
                                    task = task.copy(
                                        progressPercent = pct,
                                        downloadedBytes = downloaded
                                    )
                                    dao.updateTask(task)
                                    DownloadForegroundService.updateProgress(
                                        context,
                                        task.title,
                                        pct,
                                        formatDirectNotificationDetail(downloaded, totalBytes, stats)
                                    )
                                }
                            }
                        }
                    }
                    clearLiveStats(taskId)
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

    private fun downloadSegmentToFile(
        url: String,
        targetFile: File,
        referer: String?,
        originHeader: String?,
        userAgent: String?,
        cachedCookie: String?,
        keyBytes: ByteArray? = null,
        keyIvHex: String? = null,
        segIndex: Int = 0,
        copyBuf: ByteArray = ByteArray(64 * 1024)
    ): Long {
        var lastError: Exception? = null
        val partFile = File(targetFile.parentFile, "${targetFile.name}.part")
        for (attempt in 0 until 3) {
            try {
                val reqBuilder = Request.Builder()
                    .url(url)
                    .header("User-Agent", userAgent ?: MediaStreamParser.DEFAULT_USER_AGENT)
                    .header("Accept", "*/*")
                if (!referer.isNullOrBlank()) {
                    reqBuilder.header("Referer", referer)
                }
                if (!originHeader.isNullOrBlank()) {
                    reqBuilder.header("Origin", originHeader)
                }
                if (!cachedCookie.isNullOrBlank()) {
                    reqBuilder.header("Cookie", cachedCookie)
                }
                okHttpClient.newCall(reqBuilder.build()).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IllegalStateException("HTTP ${response.code} while downloading $url")
                    }
                    val body = response.body ?: throw IllegalStateException("Empty body while downloading $url")
                    if (keyBytes != null) {
                        val enc = body.bytes()
                        val dec = parser.decryptAes128(enc, keyBytes, keyIvHex, segIndex)
                        FileOutputStream(partFile).use { out -> out.write(dec) }
                    } else {
                        body.byteStream().use { input ->
                            FileOutputStream(partFile).use { out ->
                                while (true) {
                                    val r = input.read(copyBuf)
                                    if (r <= 0) break
                                    out.write(copyBuf, 0, r)
                                }
                            }
                        }
                    }
                }
                if (targetFile.exists()) targetFile.delete()
                if (!partFile.renameTo(targetFile)) {
                    partFile.copyTo(targetFile, overwrite = true)
                    partFile.delete()
                }
                return targetFile.length()
            } catch (e: CancellationException) {
                partFile.delete()
                throw e
            } catch (e: Exception) {
                partFile.delete()
                lastError = e
            }
        }
        throw (lastError ?: IllegalStateException("Failed downloading segment $url"))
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
            val buf = ByteArray(128 * 1024)
            body.byteStream().use { input ->
                FileOutputStream(targetFile).use { out ->
                    while (true) {
                        val r = input.read(buf)
                        if (r <= 0) break
                        out.write(buf, 0, r)
                    }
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
            val cleanAudio = audioUrl.replace(Regex("""#vd_aud=[^#]*"""), "")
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
                    val total = parsed.segments.size
                    val effectiveConns = (if (total >= 100) maxOf(maxConnections, 10) else maxConnections).coerceIn(1, 16)
                    val originHeader = MediaStreamParser.originFromUrl(refererUrl)
                    val cachedCookie = parsed.segments.firstOrNull()?.url?.let { MediaStreamParser.safeCookieFor(it) }
                    val segFiles = ArrayList<File>(total)
                    for (idx in 0 until total) {
                        segFiles.add(File(workDir, "aud_seg_${idx.toString().padStart(5, '0')}.ts"))
                    }
                    val nextIdx = AtomicInteger(0)
                    coroutineScope {
                        List(effectiveConns.coerceAtMost(total.coerceAtLeast(1))) {
                            async {
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    val idx = nextIdx.getAndIncrement()
                                    if (idx >= total) break
                                    val targetFile = segFiles[idx]
                                    if (targetFile.exists() && targetFile.length() > 0L) continue
                                    val segment = parsed.segments[idx]
                                    val key = segment.keyUrl?.let { kUrl ->
                                        keyCache.getOrPut(kUrl) { parser.fetchBytes(kUrl, refererUrl, userAgent) }
                                    }
                                    downloadSegmentToFile(
                                        url = segment.url,
                                        targetFile = targetFile,
                                        referer = refererUrl,
                                        originHeader = originHeader,
                                        userAgent = userAgent,
                                        cachedCookie = cachedCookie,
                                        keyBytes = key,
                                        keyIvHex = segment.keyIvHex,
                                        segIndex = idx,
                                        copyBuf = buf
                                    )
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
                    val total = parsed.segmentUrls.size
                    val effectiveConns = (if (total >= 100) maxOf(maxConnections, 10) else maxConnections).coerceIn(1, 16)
                    val originHeader = MediaStreamParser.originFromUrl(refererUrl)
                    val cachedCookie = parsed.segmentUrls.firstOrNull()?.let { MediaStreamParser.safeCookieFor(it) }
                    val segFiles = ArrayList<File>(total)
                    for (idx in 0 until total) {
                        segFiles.add(File(workDir, "aud_dash_${idx.toString().padStart(5, '0')}.m4s"))
                    }
                    val nextIdx = AtomicInteger(0)
                    coroutineScope {
                        List(effectiveConns.coerceAtMost(total.coerceAtLeast(1))) {
                            async {
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    val idx = nextIdx.getAndIncrement()
                                    if (idx >= total) break
                                    val targetFile = segFiles[idx]
                                    if (targetFile.exists() && targetFile.length() > 0L) continue
                                    downloadSegmentToFile(
                                        url = parsed.segmentUrls[idx],
                                        targetFile = targetFile,
                                        referer = refererUrl,
                                        originHeader = originHeader,
                                        userAgent = userAgent,
                                        cachedCookie = cachedCookie,
                                        copyBuf = buf
                                    )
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

    private fun formatSegmentedNotificationDetail(
        downloadedBytes: Long,
        doneSegments: Int,
        totalSegments: Int,
        stats: DownloadLiveStats
    ): String {
        val sizeText = MediaStoreSaver.formatFileSize(downloadedBytes)
        val etaText = stats.etaSeconds?.let { MediaStoreSaver.formatRemainingDuration(it) }.orEmpty()
        val speedText = MediaStoreSaver.formatSpeed(stats.bytesPerSecond)
        return buildString {
            append("$sizeText • $doneSegments/$totalSegments")
            if (etaText.isNotEmpty()) {
                append(" • $etaText")
            }
            if (speedText.isNotEmpty()) {
                append(" • $speedText")
            }
        }
    }

    private fun formatDirectNotificationDetail(
        downloadedBytes: Long,
        totalBytes: Long,
        stats: DownloadLiveStats
    ): String {
        val downloadedText = MediaStoreSaver.formatFileSize(downloadedBytes)
        val totalPart = if (totalBytes > 0L) " / ${MediaStoreSaver.formatFileSize(totalBytes)}" else ""
        val etaText = stats.etaSeconds?.let { MediaStoreSaver.formatRemainingDuration(it) }.orEmpty()
        val speedText = MediaStoreSaver.formatSpeed(stats.bytesPerSecond)
        return buildString {
            append(downloadedText)
            append(totalPart)
            if (etaText.isNotEmpty()) {
                append(" • $etaText")
            }
            if (speedText.isNotEmpty()) {
                append(" • $speedText")
            }
        }
    }

    private class ProgressEtaTracker(
        private val initialBytes: Long,
        private val initialUnits: Long = 0L,
        private val totalUnits: Long = 0L
    ) {
        private val startMs = System.currentTimeMillis()
        private var lastSampleMs = startMs
        private var lastSampleBytes = initialBytes
        private var lastSampleUnits = initialUnits
        private var smoothedBytesPerSec = 0.0
        private var smoothedUnitsPerSec = 0.0

        @Synchronized
        fun sample(currentBytes: Long, currentUnits: Long = 0L, nowMs: Long = System.currentTimeMillis()): DownloadLiveStats {
            val elapsedMs = nowMs - startMs
            val sessionBytes = (currentBytes - initialBytes).coerceAtLeast(0L)
            val sessionUnits = (currentUnits - initialUnits).coerceAtLeast(0L)

            val windowMs = nowMs - lastSampleMs
            if (windowMs >= 400L) {
                val dtSec = windowMs / 1000.0
                val instBytesPerSec = ((currentBytes - lastSampleBytes).coerceAtLeast(0L)) / dtSec
                val instUnitsPerSec = ((currentUnits - lastSampleUnits).coerceAtLeast(0L)) / dtSec
                smoothedBytesPerSec = if (smoothedBytesPerSec <= 0.0) {
                    if (elapsedMs > 0L) sessionBytes / (elapsedMs / 1000.0) else instBytesPerSec
                } else {
                    0.65 * smoothedBytesPerSec + 0.35 * instBytesPerSec
                }
                if (totalUnits > 0L) {
                    smoothedUnitsPerSec = if (smoothedUnitsPerSec <= 0.0) {
                        if (elapsedMs > 0L) sessionUnits / (elapsedMs / 1000.0) else instUnitsPerSec
                    } else {
                        0.65 * smoothedUnitsPerSec + 0.35 * instUnitsPerSec
                    }
                }
                lastSampleMs = nowMs
                lastSampleBytes = currentBytes
                lastSampleUnits = currentUnits
            }

            val avgBytesPerSec = if (elapsedMs >= 1000L && sessionBytes > 0L) {
                sessionBytes / (elapsedMs / 1000.0)
            } else {
                0.0
            }
            val effectiveBytesPerSec = when {
                smoothedBytesPerSec > 0.0 -> smoothedBytesPerSec.toLong()
                avgBytesPerSec > 0.0 -> avgBytesPerSec.toLong()
                else -> 0L
            }

            val etaSec: Long? = if (totalUnits > 0L && elapsedMs >= 1500L) {
                val remainingUnits = (totalUnits - currentUnits).coerceAtLeast(0L)
                when {
                    remainingUnits == 0L -> 0L
                    sessionUnits >= 2L || sessionBytes >= 128L * 1024L -> {
                        val avgUnitsPerSec = sessionUnits / (elapsedMs / 1000.0)
                        val rate = if (smoothedUnitsPerSec > 0.0) smoothedUnitsPerSec else avgUnitsPerSec
                        if (rate > 0.0001) {
                            (remainingUnits / rate).toLong().coerceAtLeast(1L)
                        } else null
                    }
                    else -> null
                }
            } else null

            return DownloadLiveStats(bytesPerSecond = effectiveBytesPerSec, etaSeconds = etaSec)
        }
    }

    private class PauseException : CancellationException("Paused by user")
    private class CancelException : CancellationException("Cancelled by user")
}
