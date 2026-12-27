package com.example.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.BuildConfig
import com.example.VideoDownloaderApp
import com.example.data.local.DownloadTaskEntity
import com.example.data.local.IgnoreRuleEntity
import com.example.data.local.MediaOutputType
import com.example.data.settings.DownloaderSettings
import com.example.download.DetectedStream
import com.example.download.DownloadLiveStats
import com.example.download.MediaStoreSaver
import com.example.download.MediaStreamParser
import com.example.download.StreamInspectionResult
import com.example.download.StreamQualityOption
import com.example.ui.components.QualityPickerUiState
import com.example.ui.i18n.StringsProvider
import com.example.update.AppUpdateChecker
import com.example.update.AppUpdateState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as VideoDownloaderApp
    private val dao = app.database.downloadDao()
    private val settingsRepo = app.settingsRepository
    private val engine = app.downloadEngine

    val activeTasks: StateFlow<List<DownloadTaskEntity>> = dao.observeActiveAndQueuedTasks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val liveDownloadStats: StateFlow<Map<Long, DownloadLiveStats>> = engine.liveStats

    val completedMedia: StateFlow<List<DownloadTaskEntity>> = dao.observeCompletedDownloads()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val ignoreRules: StateFlow<List<IgnoreRuleEntity>> = dao.observeIgnoreRules()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val settings: StateFlow<DownloaderSettings> = settingsRepo.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), DownloaderSettings())

    private val _urlInput = MutableStateFlow("")
    val urlInput: StateFlow<String> = _urlInput.asStateFlow()

    private val _updateState = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
    val updateState: StateFlow<AppUpdateState> = _updateState.asStateFlow()

    private val _customTitleInput = MutableStateFlow("")
    val customTitleInput: StateFlow<String> = _customTitleInput.asStateFlow()

    private val _selectedTaskSubTab = MutableStateFlow(0) // 0 = Webpage URL, 1 = Stream / Link
    val selectedTaskSubTab: StateFlow<Int> = _selectedTaskSubTab.asStateFlow()

    private val _selectedOutputType = MutableStateFlow(MediaOutputType.VIDEO)
    val selectedOutputType: StateFlow<MediaOutputType> = _selectedOutputType.asStateFlow()

    private val _availableSpaceText = MutableStateFlow(
        MediaStoreSaver.formatFileSize(MediaStoreSaver.getAvailableStorageBytes())
    )
    val availableSpaceText: StateFlow<String> = _availableSpaceText.asStateFlow()

    private val _rawDetectedStreams = MutableStateFlow<List<DetectedStream>>(emptyList())
    val detectedStreams: StateFlow<List<DetectedStream>> = _rawDetectedStreams
        .map { buildGroupedStreamsForDisplay(it) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _browserTitle = MutableStateFlow("")
    val browserTitle: StateFlow<String> = _browserTitle.asStateFlow()

    private val _qualityPickerState = MutableStateFlow(QualityPickerUiState())
    val qualityPickerState: StateFlow<QualityPickerUiState> = _qualityPickerState.asStateFlow()

    private val seenStreamUrls = ConcurrentHashMap.newKeySet<String>()
    private val expandedMasterUrls = ConcurrentHashMap.newKeySet<String>()
    private val variantMetadataMap = ConcurrentHashMap<String, StreamQualityOption>()
    private val measuredTrackBytesMap = ConcurrentHashMap<String, Long>()
    private var allPickerVideoVariants: List<StreamQualityOption> = emptyList()

    fun setUrlInput(value: String) {
        _urlInput.value = value
    }

    fun setCustomTitleInput(value: String) {
        _customTitleInput.value = value
    }

    fun setTaskSubTab(index: Int) {
        _selectedTaskSubTab.value = index
    }

    fun setOutputType(type: MediaOutputType) {
        _selectedOutputType.value = MediaOutputType.VIDEO
    }

    fun refreshAvailableSpace() {
        viewModelScope.launch(Dispatchers.IO) {
            val treeUri = runCatching { settingsRepo.settingsFlow.first().customTreeUri }.getOrNull()
            _availableSpaceText.value = MediaStoreSaver.formatFileSize(
                MediaStoreSaver.getAvailableStorageBytes(app, treeUri)
            )
        }
    }

    fun normalizeUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        return if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
            trimmed
        } else {
            "https://$trimmed"
        }
    }

    fun requestDirectLinkQualityPicker(url: String, customTitle: String, outputType: MediaOutputType) {
        val normalized = normalizeUrl(url)
        if (normalized.isBlank()) return
        val format = MediaStreamParser.detectFormatFromUrl(normalized)
        val title = customTitle.trim().ifBlank {
            val pathSeg = Uri.parse(normalized).lastPathSegment?.substringBefore('.')?.take(60)
            pathSeg?.takeIf { it.isNotBlank() } ?: "Media_${System.currentTimeMillis()}"
        }
        val syntheticStream = DetectedStream(
            url = normalized,
            title = title,
            formatTag = if (outputType == MediaOutputType.AUDIO && format == "mp4") "m4a" else format,
            isAudioOnly = outputType == MediaOutputType.AUDIO
        )
        requestStreamQualityPicker(syntheticStream, outputType)
    }

    private fun findPairedAudioUrl(stream: DetectedStream): String? {
        if (!stream.pairedAudioUrl.isNullOrBlank()) return stream.pairedAudioUrl
        if (stream.isAudioOnly || stream.audioBitrateKbps > 0) return null
        val targetGroupKey = streamGroupKey(stream)
        val sameGroupAudio = _rawDetectedStreams.value.filter {
            it.isAudioOnly && it.url != stream.url && streamGroupKey(it) == targetGroupKey
        }
        val exactPageAudio = _rawDetectedStreams.value.filter {
            it.isAudioOnly && it.refererUrl == stream.refererUrl && it.url != stream.url
        }
        val candidatesPool = when {
            sameGroupAudio.isNotEmpty() -> sameGroupAudio
            exactPageAudio.isNotEmpty() -> exactPageAudio
            else -> {
                val host = stream.refererUrl?.let { runCatching { Uri.parse(it).host }.getOrNull() }
                if (!host.isNullOrBlank()) {
                    _rawDetectedStreams.value.filter { candidate ->
                        candidate.isAudioOnly &&
                            candidate.url != stream.url &&
                            candidate.refererUrl?.let { r -> runCatching { Uri.parse(r).host }.getOrNull() } == host
                    }
                } else {
                    emptyList()
                }
            }
        }
        if (candidatesPool.isEmpty()) return null
        // Prefer MP4/AAC/MP3/M3U8 audio tracks so MediaMuxer can mux cleanly into MP4
        val muxerFriendly = candidatesPool.filter {
            it.formatTag.lowercase() in setOf("m4a", "aac", "mp4", "mp3", "m3u8")
        }
        val candidates = muxerFriendly.ifEmpty { candidatesPool }
        return candidates.maxByOrNull { it.audioBitrateKbps.toLong().coerceAtLeast(it.bandwidthBps) }?.url
    }

    private fun isCompatibleDuration(aSec: Double, bSec: Double): Boolean {
        if (aSec < 1.0 || bSec < 1.0) return true
        return kotlin.math.abs(aSec - bSec) <= maxOf(45.0, maxOf(aSec, bSec) * 0.22)
    }

    private fun getAudioChoicesForStream(stream: DetectedStream): List<StreamQualityOption> {
        val rawPool = _rawDetectedStreams.value
        val targetGroupKey = streamGroupKey(stream)
        val groupMembers = rawPool.filter { streamGroupKey(it) == targetGroupKey }
        val fromMaster = (stream.availableAudioTracks + groupMembers.flatMap { it.availableAudioTracks })
            .distinctBy { opt ->
                val langKey = opt.audioLanguageLabel.lowercase().ifBlank { opt.languageCode.lowercase() }
                "${opt.targetUrl}#$langKey"
            }
        val targetHost = stream.refererUrl?.let { runCatching { Uri.parse(it).host }.getOrNull() }
        fun sameGroupOrPage(cand: DetectedStream): Boolean {
            if (streamGroupKey(cand) == targetGroupKey) return true
            if (cand.refererUrl == stream.refererUrl) return true
            return !targetHost.isNullOrBlank() &&
                cand.refererUrl?.let { r -> runCatching { Uri.parse(r).host }.getOrNull() } == targetHost
        }
        val pageAudioStreams = rawPool.filter { cand ->
            cand.isAudioOnly && cand.url != stream.url && sameGroupOrPage(cand)
        }.map { aud ->
            val safeLang = aud.audioLanguage.takeUnless { MediaStreamParser.isStreamProfileNotLanguage(it) }.orEmpty()
            val safeCode = aud.languageCode.takeUnless { MediaStreamParser.isStreamProfileNotLanguage(it) }.orEmpty()
            StreamQualityOption(
                height = 0,
                titleLabel = aud.qualityLabel,
                bandwidthBps = aud.bandwidthBps,
                targetUrl = aud.url,
                formatTag = aud.formatTag,
                audioBitrateKbps = aud.audioBitrateKbps,
                contentLengthBytes = aud.sizeBytes,
                durationSec = aud.durationSec,
                audioLanguageLabel = safeLang,
                languageCode = safeCode,
                isRecommended = aud.url == stream.pairedAudioUrl,
                isMuxedVideoSource = false
            )
        }

        // Also gather sibling video streams carrying distinct real languages (e.g., separate RU/EN streams)
        val samePageVideoWithLang = rawPool.filter { cand ->
            !cand.isAudioOnly &&
                sameGroupOrPage(cand) &&
                isCompatibleDuration(stream.durationSec, cand.durationSec) &&
                (cand.audioLanguage.isNotBlank() || cand.languageCode.isNotBlank()) &&
                (!MediaStreamParser.isStreamProfileNotLanguage(cand.audioLanguage) ||
                    !MediaStreamParser.isStreamProfileNotLanguage(cand.languageCode))
        }
        val distinctSiblingLangCount = samePageVideoWithLang
            .map { it.audioLanguage.lowercase().ifBlank { it.languageCode.lowercase() } }
            .distinct()
            .size
        val distinctMasterLangCount = fromMaster.count { MediaStreamParser.hasIdentifiableAudioLanguage(it) }
        val siblingMuxedAudioOptions = if (distinctSiblingLangCount > 1 && distinctMasterLangCount <= 1) {
            samePageVideoWithLang
                .groupBy { it.audioLanguage.lowercase().ifBlank { it.languageCode.lowercase() } }
                .values
                .map { grp ->
                    val best = grp.firstOrNull { it.url == stream.url }
                        ?: grp.maxWithOrNull(
                            compareBy<DetectedStream> { it.height }
                                .thenBy { it.bandwidthBps }
                                .thenBy { it.sizeBytes }
                        )!!
                    val langTag = best.audioLanguage.ifBlank { best.languageCode.uppercase() }
                    StreamQualityOption(
                        height = best.height,
                        titleLabel = langTag,
                        bandwidthBps = best.bandwidthBps,
                        targetUrl = best.url,
                        formatTag = best.formatTag,
                        audioBitrateKbps = best.audioBitrateKbps,
                        contentLengthBytes = best.sizeBytes,
                        durationSec = best.durationSec,
                        audioLanguageLabel = langTag,
                        languageCode = best.languageCode,
                        isRecommended = best.url == stream.url,
                        isMuxedVideoSource = true
                    )
                }
        } else {
            emptyList()
        }

        val combined = (fromMaster + pageAudioStreams + siblingMuxedAudioOptions)
            .distinctBy { opt ->
                val langKey = opt.audioLanguageLabel.lowercase().ifBlank { opt.languageCode.lowercase() }
                "${opt.targetUrl}#$langKey"
            }
        return MediaStreamParser.deduplicateAudioTracksByLanguage(combined)
    }

    private fun getRawAudioOptionsForPicker(
        stream: DetectedStream,
        groupMembers: List<DetectedStream>
    ): List<StreamQualityOption> {
        val rawPool = _rawDetectedStreams.value
        val targetHost = stream.refererUrl?.let { runCatching { Uri.parse(it).host }.getOrNull() }
        val groupKeys = groupMembers.map { streamGroupKey(it) }.toSet()
        fun inScope(cand: DetectedStream): Boolean {
            return streamGroupKey(cand) in groupKeys ||
                cand.refererUrl == stream.refererUrl ||
                (!targetHost.isNullOrBlank() && cand.refererUrl?.let { r -> runCatching { Uri.parse(r).host }.getOrNull() } == targetHost)
        }
        val fromMaster = (stream.availableAudioTracks + groupMembers.flatMap { it.availableAudioTracks })
        val directAudio = rawPool.filter { it.isAudioOnly && inScope(it) }.map { aud ->
            val safeLang = aud.audioLanguage.takeUnless { MediaStreamParser.isStreamProfileNotLanguage(it) }.orEmpty()
            val safeCode = aud.languageCode.takeUnless { MediaStreamParser.isStreamProfileNotLanguage(it) }.orEmpty()
            StreamQualityOption(
                height = 0,
                titleLabel = aud.qualityLabel.ifBlank {
                    if (aud.audioBitrateKbps > 0) "${aud.audioBitrateKbps} kbps" else aud.formatTag.uppercase()
                },
                bandwidthBps = aud.bandwidthBps,
                targetUrl = aud.url,
                formatTag = aud.formatTag,
                audioBitrateKbps = aud.audioBitrateKbps,
                contentLengthBytes = aud.sizeBytes,
                durationSec = aud.durationSec,
                audioLanguageLabel = safeLang,
                languageCode = safeCode,
                isRecommended = aud.url == stream.pairedAudioUrl,
                isMuxedVideoSource = false
            )
        }
        return (fromMaster + directAudio)
            .groupBy { opt ->
                val lang = opt.audioLanguageLabel.lowercase().ifBlank { opt.languageCode.lowercase() }
                val kbps = opt.audioBitrateKbps
                val title = opt.titleLabel.lowercase()
                "$lang#$kbps#$title"
            }
            .values
            .map { grp -> grp.maxByOrNull { maxOf(it.audioBitrateKbps.toLong(), it.bandwidthBps, it.contentLengthBytes) }!! }
            .sortedWith(
                compareByDescending<StreamQualityOption> { it.isRecommended }
                    .thenByDescending { it.audioBitrateKbps }
                    .thenByDescending { it.contentLengthBytes }
                    .thenByDescending { it.bandwidthBps }
            )
    }

    private fun detectedStreamToVideoOption(
        vid: DetectedStream,
        preferredUrl: String
    ): StreamQualityOption {
        val mapped = variantMetadataMap[vid.url]
        return StreamQualityOption(
            height = vid.height,
            titleLabel = vid.qualityLabel.ifBlank {
                if (vid.height > 0) "${vid.height}p" else vid.formatTag.uppercase()
            },
            bandwidthBps = vid.bandwidthBps,
            targetUrl = vid.url,
            formatTag = vid.formatTag,
            audioBitrateKbps = vid.audioBitrateKbps,
            contentLengthBytes = vid.sizeBytes,
            durationSec = vid.durationSec,
            pairedAudioUrl = vid.pairedAudioUrl,
            audioLanguageLabel = vid.audioLanguage.takeUnless { MediaStreamParser.isStreamProfileNotLanguage(it) }.orEmpty(),
            languageCode = vid.languageCode.takeUnless { MediaStreamParser.isStreamProfileNotLanguage(it) }.orEmpty(),
            isRecommended = vid.url == preferredUrl,
            isMeasuredSize = mapped?.isMeasuredSize == true || measuredTrackBytesMap.containsKey(vid.url)
        )
    }

    /**
     * Starts download directly when only a single quality and single/default language exists,
     * or opens the quality/audio-language picker for multi-variant/grouped movies or multi-language streams.
     * Returns true if download started immediately without opening the modal picker.
     */
    fun startDetectedStreamDownload(stream: DetectedStream, outputType: MediaOutputType): Boolean {
        if (stream.isDrmProtected) {
            return false
        }
        val groupKey = streamGroupKey(stream)
        val groupMembersRaw = _rawDetectedStreams.value
            .filter { streamGroupKey(it) == groupKey }
            .ifEmpty { listOf(stream) }
        val groupMembers = filterGroupTeasersIfMovieExists(groupMembersRaw)
        val videoSiblings = groupMembers.filter { !it.isAudioOnly }
        val audioSiblings = groupMembers.filter { it.isAudioOnly }
        val resolvedTitle = _customTitleInput.value.trim().ifBlank { cleanDisplayTitle(stream.title) }

        val hasUnexpandedOrProbingVideo = videoSiblings.any { s ->
            s.isMultiVariant ||
                s.isProbing ||
                (s.formatTag.lowercase() in setOf("m3u8", "mpd") &&
                    s.height == 0 &&
                    variantMetadataMap[s.url] == null &&
                    !expandedMasterUrls.contains(s.url))
        }
        val hasProbingAudio = outputType == MediaOutputType.AUDIO &&
            audioSiblings.any { it.isProbing }
        val singleUnexpandedContainer = videoSiblings.size == 1 &&
            videoSiblings.first().let { onlyVid ->
                onlyVid.formatTag.lowercase() in setOf("m3u8", "mpd") &&
                    !expandedMasterUrls.contains(onlyVid.url) &&
                    variantMetadataMap[onlyVid.url] == null &&
                    onlyVid.sizeBytes == 0L
            }
        val needsManifestProbe = (stream.isProbing && stream.height == 0 && stream.audioBitrateKbps == 0) ||
            hasUnexpandedOrProbingVideo ||
            hasProbingAudio ||
            singleUnexpandedContainer ||
            (videoSiblings.isEmpty() && audioSiblings.isEmpty() &&
                (stream.isMultiVariant || stream.formatTag.lowercase() in setOf("m3u8", "mpd")))

        if (needsManifestProbe) {
            requestStreamQualityPicker(stream, outputType, groupMembers)
            return false
        }

        if (outputType == MediaOutputType.AUDIO) {
            val rawAudioChoices = getRawAudioOptionsForPicker(stream, groupMembers)
            if (rawAudioChoices.size > 1) {
                val defaultAudioIdx = rawAudioChoices.indexOfFirst {
                    it.targetUrl == stream.pairedAudioUrl ||
                        (stream.audioLanguage.isNotBlank() && it.audioLanguageLabel.equals(stream.audioLanguage, true))
                }.takeIf { it >= 0 } ?: 0
                allPickerVideoVariants = emptyList()
                _qualityPickerState.value = QualityPickerUiState(
                    isVisible = true,
                    isLoading = false,
                    title = resolvedTitle,
                    sourceUrl = stream.refererUrl ?: stream.url,
                    outputType = outputType,
                    refererUrl = stream.refererUrl,
                    userAgent = stream.userAgent,
                    options = rawAudioChoices,
                    selectedIndex = defaultAudioIdx
                )
                return false
            }
            if (rawAudioChoices.size == 1) {
                val onlyAudio = rawAudioChoices.first()
                val fmtTag = when {
                    onlyAudio.audioLanguageLabel.isNotBlank() && onlyAudio.audioBitrateKbps > 0 ->
                        "${onlyAudio.audioLanguageLabel} • ${onlyAudio.audioBitrateKbps}k"
                    onlyAudio.audioLanguageLabel.isNotBlank() -> onlyAudio.audioLanguageLabel
                    onlyAudio.audioBitrateKbps > 0 -> "${onlyAudio.audioBitrateKbps}k • ${onlyAudio.formatTag}"
                    else -> onlyAudio.formatTag.ifBlank { "mp3" }
                }
                engine.enqueueDownload(
                    title = resolvedTitle,
                    sourceUrl = stream.refererUrl ?: stream.url,
                    streamUrl = onlyAudio.targetUrl,
                    formatTag = fmtTag,
                    outputType = MediaOutputType.AUDIO,
                    refererUrl = stream.refererUrl,
                    userAgent = stream.userAgent
                )
                _customTitleInput.value = ""
                return true
            }
        }

        if (!stream.isAudioOnly) {
            val allAudioChoices = getAudioChoicesForStream(stream)
            val multiLangChoices = if (MediaStreamParser.hasMultipleAudioLanguages(allAudioChoices)) {
                allAudioChoices
            } else {
                emptyList()
            }
            val rawVideoOptions = videoSiblings.ifEmpty { listOf(stream) }
                .map { detectedStreamToVideoOption(it, stream.url) }
            val appLang = StringsProvider.effectiveLanguageCode(settings.value.languageCode).lowercase()
            val preferredOrder = when {
                appLang.startsWith("ru") -> listOf("ru", "ro", "uk", "en")
                appLang.startsWith("ro") -> listOf("ro", "ru", "uk", "en")
                else -> listOf(appLang.take(2), "en")
            }
            val defaultAudioIdx = if (multiLangChoices.isNotEmpty()) {
                preferredOrder.firstNotNullOfOrNull { targetLang ->
                    multiLangChoices.indexOfFirst { a ->
                        a.languageCode.equals(targetLang, ignoreCase = true) ||
                            a.audioLanguageLabel.startsWith("${targetLang.uppercase()} ", ignoreCase = true)
                    }.takeIf { it >= 0 }
                } ?: multiLangChoices.indexOfFirst { a ->
                    a.targetUrl == stream.pairedAudioUrl ||
                        (stream.audioLanguage.isNotBlank() && a.audioLanguageLabel.equals(stream.audioLanguage, true)) ||
                        (stream.languageCode.isNotBlank() && a.languageCode.equals(stream.languageCode, true))
                }.takeIf { it >= 0 } ?: 0
            } else {
                0
            }
            val collapsedVideos = collapseVideoOptionsForDisplay(
                rawVideoOptions,
                multiLangChoices.getOrNull(defaultAudioIdx)
            )
            if (multiLangChoices.isNotEmpty() || collapsedVideos.size > 1) {
                allPickerVideoVariants = rawVideoOptions
                val clickedIdx = collapsedVideos.indexOfFirst {
                    it.targetUrl == stream.url || (stream.height > 0 && it.height == stream.height)
                }.coerceAtLeast(0)
                _qualityPickerState.value = QualityPickerUiState(
                    isVisible = true,
                    isLoading = false,
                    title = resolvedTitle,
                    sourceUrl = stream.refererUrl ?: stream.url,
                    outputType = outputType,
                    refererUrl = stream.refererUrl,
                    userAgent = stream.userAgent,
                    options = collapsedVideos,
                    selectedIndex = clickedIdx,
                    audioOptions = multiLangChoices,
                    selectedAudioIndex = defaultAudioIdx
                )
                return false
            }
        }

        val effectiveAudioUrl = findPairedAudioUrl(stream)
            ?: audioSiblings.maxByOrNull { it.audioBitrateKbps.toLong().coerceAtLeast(it.bandwidthBps) }?.url
        val targetStreamUrl = when {
            outputType == MediaOutputType.AUDIO && !stream.isAudioOnly && !effectiveAudioUrl.isNullOrBlank() ->
                effectiveAudioUrl
            outputType == MediaOutputType.VIDEO && !stream.isAudioOnly && !effectiveAudioUrl.isNullOrBlank() ->
                MediaStreamParser.appendPairedAudioFragment(stream.url, effectiveAudioUrl)
            else -> stream.url
        }
        val resolvedFormatTag = when {
            outputType == MediaOutputType.AUDIO && stream.audioLanguage.isNotBlank() && stream.audioBitrateKbps > 0 ->
                "${stream.audioLanguage} • ${stream.audioBitrateKbps}k"
            outputType == MediaOutputType.AUDIO && stream.audioLanguage.isNotBlank() ->
                stream.audioLanguage
            outputType == MediaOutputType.AUDIO && stream.audioBitrateKbps > 0 -> "${stream.audioBitrateKbps}k • mp3"
            outputType == MediaOutputType.AUDIO -> "mp3"
            stream.height > 0 -> "${stream.height}p • ${stream.formatTag}"
            else -> stream.formatTag
        }
        engine.enqueueDownload(
            title = resolvedTitle,
            sourceUrl = stream.refererUrl ?: stream.url,
            streamUrl = targetStreamUrl,
            formatTag = resolvedFormatTag,
            outputType = outputType,
            refererUrl = stream.refererUrl,
            userAgent = stream.userAgent
        )
        _customTitleInput.value = ""
        return true
    }

    fun requestStreamQualityPicker(
        stream: DetectedStream,
        outputType: MediaOutputType,
        extraGroupMembers: List<DetectedStream>? = null
    ) {
        val resolvedTitle = _customTitleInput.value.trim().ifBlank { cleanDisplayTitle(stream.title) }
        val groupMembers = extraGroupMembers ?: filterGroupTeasersIfMovieExists(
            _rawDetectedStreams.value
                .filter { streamGroupKey(it) == streamGroupKey(stream) }
                .ifEmpty { listOf(stream) }
        )
        allPickerVideoVariants = emptyList()
        _qualityPickerState.value = QualityPickerUiState(
            isVisible = true,
            isLoading = true,
            title = resolvedTitle,
            sourceUrl = stream.refererUrl ?: stream.url,
            outputType = outputType,
            refererUrl = stream.refererUrl,
            userAgent = stream.userAgent
        )
        viewModelScope.launch(Dispatchers.IO) {
            val extraTargets = if (outputType == MediaOutputType.VIDEO) {
                groupMembers.filter {
                    !it.isAudioOnly &&
                        it.url != stream.url &&
                        (it.isMultiVariant ||
                            (it.formatTag.lowercase() in setOf("m3u8", "mpd") &&
                                it.height == 0 &&
                                variantMetadataMap[it.url]?.isMeasuredSize != true))
                }.take(5)
            } else {
                emptyList()
            }
            val probeTargets = (listOf(stream) + extraTargets).distinctBy { it.url }

            val probed = coroutineScope {
                probeTargets.map { target ->
                    async {
                        try {
                            engine.parser.probeAvailableQualities(
                                streamUrl = target.url,
                                referer = target.refererUrl,
                                userAgent = target.userAgent,
                                preferAudio = outputType == MediaOutputType.AUDIO
                            )
                        } catch (_: Exception) {
                            emptyList()
                        }
                    }
                }.awaitAll().flatten()
            }

            val audioChoices = if (outputType == MediaOutputType.VIDEO && !stream.isAudioOnly) {
                val existingAudioChoices = getAudioChoicesForStream(stream)
                val containerTargets = probeTargets
                    .filter { it.formatTag.lowercase() in setOf("m3u8", "mpd") }
                    .take(5)
                val probedAudio = if (containerTargets.isNotEmpty()) {
                    coroutineScope {
                        containerTargets.map { target ->
                            async {
                                try {
                                    engine.parser.probeAvailableAudioTracks(
                                        streamUrl = target.url,
                                        referer = target.refererUrl,
                                        userAgent = target.userAgent
                                    )
                                } catch (_: Exception) {
                                    emptyList()
                                }
                            }
                        }.awaitAll().flatten()
                    }
                } else {
                    emptyList()
                }
                val probedVideoLangChoices = probed
                    .filter {
                        (it.audioLanguageLabel.isNotBlank() && !MediaStreamParser.isStreamProfileNotLanguage(it.audioLanguageLabel)) ||
                            (it.languageCode.isNotBlank() && !MediaStreamParser.isStreamProfileNotLanguage(it.languageCode))
                    }
                    .groupBy { it.audioLanguageLabel.lowercase().ifBlank { it.languageCode.lowercase() } }
                    .values
                    .mapNotNull { grp ->
                        val best = grp.maxByOrNull { maxOf(it.height.toLong(), it.bandwidthBps, it.contentLengthBytes) }
                            ?: return@mapNotNull null
                        val langTag = best.audioLanguageLabel.ifBlank { best.languageCode.uppercase() }
                        StreamQualityOption(
                            height = best.height,
                            titleLabel = langTag,
                            bandwidthBps = best.bandwidthBps,
                            targetUrl = best.targetUrl,
                            formatTag = best.formatTag,
                            audioBitrateKbps = best.audioBitrateKbps,
                            contentLengthBytes = best.contentLengthBytes,
                            durationSec = best.durationSec,
                            pairedAudioUrl = best.pairedAudioUrl,
                            audioLanguageLabel = langTag,
                            languageCode = best.languageCode,
                            isRecommended = best.isRecommended,
                            isMuxedVideoSource = best.isMuxedVideoSource || best.pairedAudioUrl.isNullOrBlank()
                        )
                    }
                val combinedAudio = MediaStreamParser.deduplicateAudioTracksByLanguage(
                    (probedAudio + existingAudioChoices + probedVideoLangChoices).distinctBy { opt ->
                        val langKey = opt.audioLanguageLabel.lowercase().ifBlank { opt.languageCode.lowercase() }
                        "${opt.targetUrl}#$langKey"
                    }
                )
                if (MediaStreamParser.hasMultipleAudioLanguages(combinedAudio)) combinedAudio else emptyList()
            } else {
                emptyList()
            }

            val mergedOptions = if (outputType == MediaOutputType.VIDEO) {
                val siblingVideoOpts = groupMembers
                    .filter { !it.isAudioOnly && !it.isMultiVariant && (it.height > 0 || it.formatTag.lowercase() !in setOf("m3u8", "mpd")) }
                    .map { detectedStreamToVideoOption(it, stream.url) }
                val baseList = (probed + siblingVideoOpts).ifEmpty {
                    listOf(detectedStreamToVideoOption(stream, stream.url))
                }
                baseList.distinctBy { opt ->
                    "${MediaStreamParser.stripInternalFragments(opt.targetUrl)}#${opt.height}#${opt.languageCode.lowercase()}"
                }
            } else {
                val siblingAudioOpts = getRawAudioOptionsForPicker(stream, groupMembers)
                (probed + siblingAudioOpts)
                    .ifEmpty {
                        listOf(
                            StreamQualityOption(
                                height = 0,
                                titleLabel = stream.qualityLabel.ifBlank { "Audio" },
                                bandwidthBps = stream.bandwidthBps,
                                targetUrl = stream.url,
                                formatTag = stream.formatTag,
                                audioBitrateKbps = stream.audioBitrateKbps,
                                audioLanguageLabel = stream.audioLanguage.takeUnless {
                                    MediaStreamParser.isStreamProfileNotLanguage(it)
                                }.orEmpty(),
                                languageCode = stream.languageCode.takeUnless {
                                    MediaStreamParser.isStreamProfileNotLanguage(it)
                                }.orEmpty(),
                                isRecommended = true
                            )
                        )
                    }
                    .groupBy { opt ->
                        val lang = opt.audioLanguageLabel.lowercase().ifBlank { opt.languageCode.lowercase() }
                        "$lang#${opt.audioBitrateKbps}#${opt.titleLabel.lowercase()}"
                    }
                    .values
                    .map { grp -> grp.maxByOrNull { maxOf(it.audioBitrateKbps.toLong(), it.bandwidthBps, it.contentLengthBytes) }!! }
                    .sortedWith(
                        compareByDescending<StreamQualityOption> { it.isRecommended }
                            .thenByDescending { it.audioBitrateKbps }
                            .thenByDescending { it.contentLengthBytes }
                            .thenByDescending { it.bandwidthBps }
                    )
            }

            val appLang = StringsProvider.effectiveLanguageCode(settings.value.languageCode).lowercase()
            val preferredLangOrder = when {
                appLang.startsWith("ru") -> listOf("ru", "ro", "uk", "en")
                appLang.startsWith("ro") -> listOf("ro", "ru", "uk", "en")
                else -> listOf(appLang.take(2), "en")
            }
            val preferredAudioIndex = if (audioChoices.isNotEmpty()) {
                preferredLangOrder.firstNotNullOfOrNull { targetLang ->
                    audioChoices.indexOfFirst { opt ->
                        opt.languageCode.equals(targetLang, ignoreCase = true) ||
                            opt.audioLanguageLabel.startsWith("${targetLang.uppercase()} ", ignoreCase = true)
                    }.takeIf { it >= 0 }
                } ?: 0
            } else {
                0
            }
            val defaultAudioChoice = audioChoices.getOrNull(preferredAudioIndex)
            val displayOptions = if (outputType == MediaOutputType.VIDEO) {
                allPickerVideoVariants = mergedOptions
                collapseVideoOptionsForDisplay(mergedOptions, defaultAudioChoice)
            } else {
                mergedOptions
            }
            _qualityPickerState.value = _qualityPickerState.value.copy(
                isLoading = false,
                options = displayOptions,
                selectedIndex = 0,
                audioOptions = audioChoices,
                selectedAudioIndex = preferredAudioIndex
            )
        }
    }

    fun selectQualityOption(index: Int) {
        _qualityPickerState.value = _qualityPickerState.value.copy(selectedIndex = index)
    }

    fun selectAudioOption(index: Int) {
        val state = _qualityPickerState.value
        val chosenAudio = state.audioOptions.getOrNull(index)
        if (state.outputType == MediaOutputType.VIDEO && allPickerVideoVariants.isNotEmpty() && chosenAudio != null) {
            val prevHeight = state.options.getOrNull(state.selectedIndex)?.height ?: 0
            val nextOptions = collapseVideoOptionsForDisplay(allPickerVideoVariants, chosenAudio)
            val nextIdx = if (prevHeight > 0) {
                nextOptions.indexOfFirst { it.height == prevHeight }.takeIf { it >= 0 } ?: 0
            } else 0
            _qualityPickerState.value = state.copy(
                selectedAudioIndex = index,
                options = nextOptions,
                selectedIndex = nextIdx
            )
        } else {
            _qualityPickerState.value = state.copy(selectedAudioIndex = index)
        }
    }

    fun confirmQualityDownload(
        option: StreamQualityOption,
        chosenAudio: StreamQualityOption? = null
    ) {
        val state = _qualityPickerState.value
        val isMuxedAudioChoice = chosenAudio?.isMuxedVideoSource == true
        if (state.outputType == MediaOutputType.VIDEO && isMuxedAudioChoice && chosenAudio != null) {
            val embeddedTrackIdx = MediaStreamParser.extractPreferredAudioTrackIndex(chosenAudio.targetUrl)
            val resolvedStreamUrl: String
            val finalFormatTag: String
            if (embeddedTrackIdx != null) {
                resolvedStreamUrl = MediaStreamParser.appendAudioTrackFragment(option.targetUrl, embeddedTrackIdx)
                finalFormatTag = if (chosenAudio.audioLanguageLabel.isNotBlank()) {
                    "${option.formatTag} • ${chosenAudio.audioLanguageLabel}"
                } else option.formatTag
            } else {
                val pool = (allPickerVideoVariants + state.options).distinctBy { "${it.targetUrl}#${it.languageCode}" }
                val langMatches = pool.filter { matchesMuxedLanguage(it, chosenAudio) }
                val exactHeightMatch = if (option.height > 0) {
                    langMatches.firstOrNull { it.height == option.height }
                } else {
                    langMatches.firstOrNull()
                }
                if (exactHeightMatch != null) {
                    resolvedStreamUrl = exactHeightMatch.targetUrl
                    finalFormatTag = if (chosenAudio.audioLanguageLabel.isNotBlank()) {
                        "${option.formatTag} • ${chosenAudio.audioLanguageLabel}"
                    } else option.formatTag
                } else {
                    // Preserve the user's chosen resolution (e.g. 2160p/1440p) instead of downgrading to a lower-height track
                    resolvedStreamUrl = option.targetUrl
                    finalFormatTag = if (option.audioLanguageLabel.isNotBlank()) {
                        "${option.formatTag} • ${option.audioLanguageLabel}"
                    } else option.formatTag
                }
            }
            engine.enqueueDownload(
                title = state.title,
                sourceUrl = state.sourceUrl,
                streamUrl = resolvedStreamUrl,
                formatTag = finalFormatTag,
                outputType = state.outputType,
                refererUrl = state.refererUrl,
                userAgent = state.userAgent
            )
            _customTitleInput.value = ""
            allPickerVideoVariants = emptyList()
            _qualityPickerState.value = QualityPickerUiState()
            return
        }

        val effectiveOption = if (state.outputType == MediaOutputType.VIDEO &&
            chosenAudio != null &&
            !matchesMuxedLanguage(option, chosenAudio)
        ) {
            val pool = (allPickerVideoVariants + state.options).distinctBy { "${it.targetUrl}#${it.languageCode}" }
            val langMatches = pool.filter { matchesMuxedLanguage(it, chosenAudio) }
            when {
                option.height > 0 -> langMatches.firstOrNull { it.height == option.height } ?: option
                langMatches.isNotEmpty() -> langMatches.first()
                else -> option
            }
        } else {
            option
        }
        val fallbackPairedAudio = if (state.outputType == MediaOutputType.VIDEO &&
            chosenAudio == null &&
            !effectiveOption.isMuxedVideoSource &&
            effectiveOption.pairedAudioUrl.isNullOrBlank() &&
            effectiveOption.audioBitrateKbps == 0
        ) {
            val cleanOptUrl = MediaStreamParser.stripInternalFragments(effectiveOption.targetUrl)
            val matchedStream = _rawDetectedStreams.value.firstOrNull {
                !it.isAudioOnly && MediaStreamParser.stripInternalFragments(it.url) == cleanOptUrl
            } ?: DetectedStream(
                url = effectiveOption.targetUrl,
                title = state.title,
                formatTag = effectiveOption.formatTag,
                height = effectiveOption.height,
                audioBitrateKbps = effectiveOption.audioBitrateKbps,
                isAudioOnly = false,
                refererUrl = state.refererUrl,
                userAgent = state.userAgent
            )
            findPairedAudioUrl(matchedStream)
        } else null
        val effectivePairedAudio = chosenAudio?.takeIf { !it.isMuxedVideoSource }?.targetUrl
            ?: effectiveOption.pairedAudioUrl
            ?: fallbackPairedAudio
        val targetStreamUrl = when {
            state.outputType == MediaOutputType.AUDIO && !effectivePairedAudio.isNullOrBlank() ->
                effectivePairedAudio
            state.outputType == MediaOutputType.VIDEO && !effectivePairedAudio.isNullOrBlank() ->
                MediaStreamParser.appendPairedAudioFragment(effectiveOption.targetUrl, effectivePairedAudio)
            else -> effectiveOption.targetUrl
        }
        val finalFormatTag = when {
            state.outputType == MediaOutputType.AUDIO && effectiveOption.audioLanguageLabel.isNotBlank() && effectiveOption.audioBitrateKbps > 0 ->
                "${effectiveOption.audioLanguageLabel} • ${effectiveOption.audioBitrateKbps}k"
            state.outputType == MediaOutputType.AUDIO && effectiveOption.audioLanguageLabel.isNotBlank() ->
                effectiveOption.audioLanguageLabel
            chosenAudio != null && chosenAudio.audioLanguageLabel.isNotBlank() && state.outputType == MediaOutputType.VIDEO ->
                "${effectiveOption.formatTag} • ${chosenAudio.audioLanguageLabel}"
            else -> effectiveOption.formatTag
        }
        engine.enqueueDownload(
            title = state.title,
            sourceUrl = state.sourceUrl,
            streamUrl = targetStreamUrl,
            formatTag = finalFormatTag,
            outputType = state.outputType,
            refererUrl = state.refererUrl,
            userAgent = state.userAgent
        )
        _customTitleInput.value = ""
        allPickerVideoVariants = emptyList()
        _qualityPickerState.value = QualityPickerUiState()
    }

    fun dismissQualityPicker() {
        _qualityPickerState.value = QualityPickerUiState()
    }

    private var lastBrowserPageIdentity: String = ""

    private fun browserPageIdentity(url: String): String {
        val raw = url.trim()
        if (!raw.startsWith("http://", true) && !raw.startsWith("https://", true)) return ""
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return ""
        val host = uri.host?.lowercase().orEmpty()
        if (host.isBlank() ||
            host.startsWith("passport.") || host.contains(".passport.") ||
            host.startsWith("sso.") || host.contains(".sso.") ||
            host.startsWith("oauth.") || host.startsWith("login.") ||
            host.startsWith("accounts.google.") || host.contains("captcha")
        ) {
            return ""
        }
        val path = uri.path?.trimEnd('/')?.lowercase().orEmpty()
        val idParams = listOf(
            "v", "film", "id", "movie", "episode",
            "contentid", "playingcontentid", "watch", "track", "album", "list", "q"
        )
        val qParts = idParams.mapNotNull { key ->
            val actualVal = runCatching {
                uri.queryParameterNames.firstOrNull { it.equals(key, ignoreCase = true) }?.let { origKey ->
                    uri.getQueryParameter(origKey)?.takeIf { v -> v.isNotBlank() }?.let { v -> "$key=$v" }
                }
            }.getOrNull()
            actualVal
        }
        return if (qParts.isNotEmpty()) "$host$path?${qParts.joinToString("&")}" else "$host$path"
    }

    fun onBrowserPageChanged(pageUrl: String) {
        val identity = browserPageIdentity(pageUrl)
        if (identity.isBlank()) return
        if (lastBrowserPageIdentity.isNotEmpty() && identity != lastBrowserPageIdentity) {
            seenStreamUrls.clear()
            expandedMasterUrls.clear()
            variantMetadataMap.clear()
            measuredTrackBytesMap.clear()
            _rawDetectedStreams.value = emptyList()
            _browserTitle.value = ""
        }
        lastBrowserPageIdentity = identity
    }

    fun clearDetectedStreams() {
        seenStreamUrls.clear()
        expandedMasterUrls.clear()
        variantMetadataMap.clear()
        measuredTrackBytesMap.clear()
        _rawDetectedStreams.value = emptyList()
        _browserTitle.value = ""
        lastBrowserPageIdentity = ""
    }

    fun updateBrowserPageTitle(title: String) {
        if (title.isNotBlank()) {
            _browserTitle.value = title
        }
    }

    private fun durationRank(durationSec: Double): Int = when {
        durationSec >= 1200.0 -> 4 // Feature-length (>= 20 min)
        durationSec >= 300.0 -> 3  // Medium/long (>= 5 min)
        durationSec <= 0.0 -> 2    // Unknown/probing
        durationSec >= 60.0 -> 1   // Short preview/trailer (1-5 min)
        else -> 0                  // Micro clip/bumper (< 60s)
    }

    private fun cleanDisplayTitle(rawTitle: String): String {
        var cleaned = rawTitle.trim()
        if (cleaned.isBlank()) return "Captured Media"
        val noiseSplitRegex = Regex(
            """(?i)(?:\s*[—–\-|•·]\s*(?:смотреть|viziona[țt]i|watch)\b.*$|\s+(?:смотреть|viziona[țt]i)\s+(?:фильм|сериал|видео|онлайн|бесплатно|online)\b.*$|\s+(?:смотреть\s+онлайн|viziona[țt]i\s+online|watch\s+online|онлайн\s+бесплатно|в\s+хорошем\s+качестве).*$|\s*[-|—–•·]\s*(?:иви|ivi(?:\.ru)?|megogo(?:\.net)?|okko|wink|kinopoisk|кинопоиск|youtube|rutube|vk(?:\s*видео)?|vkontakte|hdrezka|rezka|lordfilm|filmix|start|premier|kion)\s*$)"""
        )
        cleaned = noiseSplitRegex.replace(cleaned, "").trim(' ', '-', '|', '—', '–', '•', '·', ',')
        return cleaned.ifBlank { rawTitle.trim() }
    }

    private fun isGenericStreamTitle(title: String, refererUrl: String? = null): Boolean {
        val clean = title.trim().lowercase()
        if (clean.isBlank() || clean == "captured media" || clean == "video" || clean == "audio") return true
        if (clean.startsWith("http://") || clean.startsWith("https://")) return true
        if (clean.contains("фильмы и сериалы по подписке") || clean == "кинопоиск") return true
        val refererHost = refererUrl?.let { runCatching { Uri.parse(it).host?.lowercase() }.getOrNull() }.orEmpty()
        if (refererHost.isNotBlank() && (clean == refererHost || clean == refererHost.removePrefix("www."))) {
            return true
        }
        return !clean.contains(' ') && clean.contains('.') && clean.length < 48
    }

    private fun normalizeGroupTitle(rawTitle: String): String {
        var t = cleanDisplayTitle(rawTitle).lowercase()
        // Strip parenthesized release tags like "(фильм 2022)" / "(2022)" so movie title variants merge cleanly
        t = t.replace(Regex("""[\(\[]\s*(?:фильм|сериал|movie|film)?\s*\d{4}\s*[\)\]]"""), " ")
        // Unify "Title, 2021, Country..." and "Title, 2021 — ..." into "title 2021"
        val yearMetaMatch = Regex("""^(.+?),\s*((?:19|20)\d{2})(?:\s*[,—–\-].*)?$""").find(t)
        if (yearMetaMatch != null) {
            t = "${yearMetaMatch.groupValues[1].trim()} ${yearMetaMatch.groupValues[2]}"
        }
        t = t.replace(Regex("""\s+"""), " ").trim(' ', '-', '|', '—', '–', '•', '·', ',')
        return t
    }

    private fun streamGroupKey(stream: DetectedStream): String {
        val cleaned = cleanDisplayTitle(stream.title)
        if (!isGenericStreamTitle(cleaned, stream.refererUrl)) {
            val norm = normalizeGroupTitle(cleaned)
            if (norm.isNotBlank()) return "title:$norm"
        }
        val cleanReferer = stream.refererUrl?.substringBefore('#')?.substringBefore('?')
            ?.trimEnd('/')?.lowercase().orEmpty()
        if (cleanReferer.isNotBlank()) {
            val host = runCatching { Uri.parse(cleanReferer).host.orEmpty() }.getOrElse { "" }
            val path = runCatching { Uri.parse(cleanReferer).path.orEmpty() }.getOrElse { "" }
            if (path.isNotBlank() && path != "/") {
                return "page:$cleanReferer"
            }
            val cleanMediaPath = runCatching {
                val u = Uri.parse(MediaStreamParser.stripInternalFragments(stream.url))
                u.path?.substringBeforeLast('/')?.lowercase().orEmpty()
            }.getOrElse { "" }
            return "host:$host#$cleanMediaPath"
        }
        return "url:${MediaStreamParser.stripInternalFragments(stream.url).substringBefore('?')}"
    }

    private fun filterGroupTeasersIfMovieExists(members: List<DetectedStream>): List<DetectedStream> {
        if (members.size <= 1) return members
        val hasLongMovie = members.any { it.durationSec >= 1200.0 }
        if (hasLongMovie) {
            return members.filter { it.durationSec == 0.0 || it.durationSec > 180.0 }.ifEmpty { members }
        }
        val hasMediumVideo = members.any { it.durationSec >= 300.0 }
        if (hasMediumVideo) {
            return members.filter { it.durationSec == 0.0 || it.durationSec > 45.0 }.ifEmpty { members }
        }
        return members
    }

    private fun buildGroupedStreamsForDisplay(raw: List<DetectedStream>): List<DetectedStream> {
        if (raw.isEmpty()) return emptyList()
        val preferAudioFirst = _selectedOutputType.value == MediaOutputType.AUDIO
        val activeTitleNorm = _browserTitle.value
            .takeIf { it.isNotBlank() && !isGenericStreamTitle(cleanDisplayTitle(it)) }
            ?.let { normalizeGroupTitle(it) }
            .orEmpty()
        val activePageId = browserPageIdentity(
            raw.maxByOrNull { it.detectedAt }?.refererUrl.orEmpty()
        )
        val nonDrmLongMovieReferers = raw
            .filter { !it.isAudioOnly && !it.isDrmProtected && it.durationSec >= 1200.0 }
            .mapNotNull { it.refererUrl?.substringBefore('#')?.trimEnd('/')?.lowercase()?.takeIf { r -> r.isNotBlank() } }
            .toSet()
        val groupedCards = raw
            .groupBy { streamGroupKey(it) }
            .values
            .map { members ->
                val pool = filterGroupTeasersIfMovieExists(members)
                val videoMembers = pool.filter { !it.isAudioOnly }
                val audioMembers = pool.filter { it.isAudioOnly }
                val useAudioRep = (preferAudioFirst && audioMembers.isNotEmpty()) || videoMembers.isEmpty()
                val rep = if (!useAudioRep) {
                    videoMembers.maxWithOrNull(
                        compareBy<DetectedStream> { durationRank(it.durationSec) }
                            .thenBy { it.height }
                            .thenBy { it.sizeBytes }
                            .thenBy { it.bandwidthBps }
                            .thenBy { if (it.isProbing) 0 else 1 }
                    )!!
                } else {
                    audioMembers.maxWithOrNull(
                        compareBy<DetectedStream> { durationRank(it.durationSec) }
                            .thenBy { it.audioBitrateKbps }
                            .thenBy { it.sizeBytes }
                            .thenBy { it.bandwidthBps }
                            .thenBy { if (it.isProbing) 0 else 1 }
                    )!!
                }
                val bestDuration = pool.maxOfOrNull { it.durationSec } ?: rep.durationSec
                val bestAudioKbps = pool.maxOfOrNull { it.audioBitrateKbps } ?: rep.audioBitrateKbps
                val bestAudioStream = audioMembers.maxByOrNull {
                    it.audioBitrateKbps.toLong().coerceAtLeast(it.bandwidthBps)
                }
                val rawBestSize = rep.sizeBytes.takeIf { it > 0L }
                    ?: videoMembers.maxOfOrNull { it.sizeBytes }
                    ?: audioMembers.maxOfOrNull { it.sizeBytes }
                    ?: 0L
                val bestSizeBytes = if (!useAudioRep &&
                    rep.pairedAudioUrl.isNullOrBlank() &&
                    rep.audioBitrateKbps == 0 &&
                    bestAudioStream != null &&
                    rawBestSize > 0L &&
                    bestAudioStream.sizeBytes > 0L
                ) {
                    rawBestSize + bestAudioStream.sizeBytes
                } else {
                    rawBestSize
                }
                val directAudioOptions = audioMembers.map { aud ->
                    val safeLang = aud.audioLanguage.takeUnless { MediaStreamParser.isStreamProfileNotLanguage(it) }.orEmpty()
                    val safeCode = aud.languageCode.takeUnless { MediaStreamParser.isStreamProfileNotLanguage(it) }.orEmpty()
                    StreamQualityOption(
                        height = 0,
                        titleLabel = aud.qualityLabel,
                        bandwidthBps = aud.bandwidthBps,
                        targetUrl = aud.url,
                        formatTag = aud.formatTag,
                        audioBitrateKbps = aud.audioBitrateKbps,
                        contentLengthBytes = aud.sizeBytes,
                        durationSec = aud.durationSec,
                        audioLanguageLabel = safeLang,
                        languageCode = safeCode,
                        isRecommended = aud.url == rep.pairedAudioUrl,
                        isMuxedVideoSource = false
                    )
                }
                val videoLangOptions = videoMembers
                    .filter {
                        (it.audioLanguage.isNotBlank() && !MediaStreamParser.isStreamProfileNotLanguage(it.audioLanguage)) ||
                            (it.languageCode.isNotBlank() && !MediaStreamParser.isStreamProfileNotLanguage(it.languageCode))
                    }
                    .map { vid ->
                        val langTag = vid.audioLanguage.ifBlank { vid.languageCode.uppercase() }
                        StreamQualityOption(
                            height = vid.height,
                            titleLabel = langTag,
                            bandwidthBps = vid.bandwidthBps,
                            targetUrl = vid.url,
                            formatTag = vid.formatTag,
                            audioBitrateKbps = vid.audioBitrateKbps,
                            contentLengthBytes = vid.sizeBytes,
                            durationSec = vid.durationSec,
                            audioLanguageLabel = langTag,
                            languageCode = vid.languageCode,
                            isRecommended = vid.url == rep.url,
                            isMuxedVideoSource = true
                        )
                    }
                val mergedAudioTracks = MediaStreamParser.deduplicateAudioTracksByLanguage(
                    (pool.flatMap { it.availableAudioTracks } + directAudioOptions + videoLangOptions)
                        .distinctBy { opt ->
                            val langKey = opt.audioLanguageLabel.lowercase().ifBlank { opt.languageCode.lowercase() }
                            "${opt.targetUrl}#$langKey"
                        }
                )
                val latestDetectedAt = members.maxOf { it.detectedAt }
                val hasMultiVariants = videoMembers.size > 1 ||
                    pool.any { it.isMultiVariant } ||
                    MediaStreamParser.hasMultipleAudioLanguages(mergedAudioTracks)
                val preferredTitle = members
                    .firstOrNull { !isGenericStreamTitle(cleanDisplayTitle(it.title), it.refererUrl) }
                    ?.title ?: rep.title
                val allPoolDrm = pool.all { it.isDrmProtected }
                rep.copy(
                    title = cleanDisplayTitle(preferredTitle),
                    qualityLabel = if (allPoolDrm) "DRM" else rep.qualityLabel,
                    height = if (allPoolDrm) 0 else rep.height,
                    audioBitrateKbps = if (allPoolDrm) 0 else bestAudioKbps,
                    bandwidthBps = if (allPoolDrm) 0L else rep.bandwidthBps,
                    durationSec = bestDuration,
                    sizeBytes = if (allPoolDrm) 0L else bestSizeBytes,
                    isDrmProtected = allPoolDrm,
                    availableAudioTracks = if (allPoolDrm) emptyList() else mergedAudioTracks,
                    pairedAudioUrl = if (allPoolDrm) null else (rep.pairedAudioUrl ?: bestAudioStream?.url),
                    isMultiVariant = if (allPoolDrm) false else (rep.isMultiVariant || hasMultiVariants),
                    isProbing = rep.isProbing && pool.all { it.isProbing },
                    detectedAt = latestDetectedAt
                )
            }
            .filter { card ->
                val refKey = card.refererUrl?.substringBefore('#')?.trimEnd('/')?.lowercase().orEmpty()
                !(refKey in nonDrmLongMovieReferers && card.durationSec in 1.0..240.0)
            }

        val videoCards = groupedCards.filter { !it.isAudioOnly }
        if (videoCards.isNotEmpty()) {
            fun titleMatchesActive(card: DetectedStream): Boolean {
                if (activeTitleNorm.isBlank()) return false
                val cardNorm = normalizeGroupTitle(card.title)
                return cardNorm.isNotBlank() && (
                    cardNorm == activeTitleNorm ||
                        cardNorm.contains(activeTitleNorm) ||
                        activeTitleNorm.contains(cardNorm)
                    )
            }
            fun primaryVideoRank(card: DetectedStream): Int = when {
                !card.isDrmProtected && card.durationSec >= 300.0 -> 4
                !card.isDrmProtected && card.durationSec == 0.0 -> 3
                !card.isDrmProtected -> 2
                titleMatchesActive(card) && card.durationSec >= 1200.0 -> 2
                else -> 1
            }
            val singleMovie = videoCards.maxWithOrNull(
                compareBy<DetectedStream> { primaryVideoRank(it) }
                    .thenBy { if (titleMatchesActive(it)) 1 else 0 }
                    .thenBy {
                        val cardPage = browserPageIdentity(it.refererUrl.orEmpty())
                        if (activePageId.isNotBlank() && cardPage == activePageId) 1 else 0
                    }
                    .thenBy { durationRank(it.durationSec) }
                    .thenBy { it.detectedAt }
                    .thenBy { it.height }
                    .thenBy { it.sizeBytes }
            )
            return listOfNotNull(singleMovie)
        }

        // Only surface downloadable video streams; audio-only tracks remain paired inside _rawDetectedStreams for muxing
        return emptyList()
    }

    private fun sortStreams(list: List<DetectedStream>): List<DetectedStream> {
        val preferAudioFirst = _selectedOutputType.value == MediaOutputType.AUDIO
        return list.sortedWith(
            compareByDescending<DetectedStream> {
                if (preferAudioFirst) {
                    if (it.isAudioOnly) 1 else 0
                } else {
                    if (it.isAudioOnly) 0 else 1
                }
            }
                .thenByDescending { durationRank(it.durationSec) }
                .thenByDescending { it.height }
                .thenByDescending { it.audioBitrateKbps }
                .thenByDescending { it.bandwidthBps }
                .thenByDescending { it.sizeBytes }
                .thenBy { it.detectedAt }
        )
    }

    fun onWebResourceSeen(
        resourceUrl: String,
        pageUrl: String,
        pageTitle: String,
        userAgent: String?,
        hintIsAudio: Boolean = false,
        hintLanguage: String? = null
    ) {
        val rawLower = resourceUrl.lowercase()
        if (!rawLower.startsWith("http://") && !rawLower.startsWith("https://")) return
        // Ignore YouTube SABR/UMP protobuf transport chunks
        if (rawLower.contains("ump=1") || rawLower.contains("srfvp=1")) return

        // Normalize YouTube/GoogleVideo chunked range URLs when range isn't signed in sparams
        val normalizedUrl = if (rawLower.contains("videoplayback") && (rawLower.contains("&range=") || rawLower.contains("?range="))) {
            val sparams = Regex("""[?&]sparams=([^&]+)""").find(resourceUrl)?.groupValues?.getOrNull(1).orEmpty()
            if (!sparams.contains("range", ignoreCase = true)) {
                resourceUrl
                    .replace(Regex("""\?range=[^&]+&"""), "?")
                    .replace(Regex("""&range=[^&]+"""), "")
                    .replace(Regex("""&rn=[^&]+"""), "")
                    .replace(Regex("""&rbuf=[^&]+"""), "")
            } else resourceUrl
        } else resourceUrl

        val lower = normalizedUrl.lowercase()
        val pathOnly = lower.substringBefore('?').substringBefore('#')

        // Skip individual segments & static web assets
        if (pathOnly.endsWith(".ts") || pathOnly.endsWith(".m4s") ||
            pathOnly.endsWith(".js") || pathOnly.endsWith(".css") ||
            pathOnly.endsWith(".png") || pathOnly.endsWith(".jpg") ||
            pathOnly.endsWith(".jpeg") || pathOnly.endsWith(".gif") ||
            pathOnly.endsWith(".webp") || pathOnly.endsWith(".svg") ||
            pathOnly.endsWith(".woff") || pathOnly.endsWith(".woff2") ||
            pathOnly.endsWith(".ttf") || pathOnly.endsWith(".ico") ||
            pathOnly.endsWith(".vtt") || pathOnly.endsWith(".srt")
        ) return

        val isInitOrChunkFragment = !lower.contains("videoplayback") && (
            Regex("""(?:^|/)(?:init|header)(?:[._-][^/]*)?\.(?:mp4|m4v|m4a|webm)$""").containsMatchIn(pathOnly) ||
                Regex("""(?:^|/)(?:seg|segment|chunk|frag|fragment|part|sq)[._-]?\d+[^/]*\.(?:mp4|m4v|m4a|aac|webm)$""").containsMatchIn(pathOnly) ||
                (lower.contains("&bytestart=") || lower.contains("?bytestart=") || lower.contains("&byteend=") ||
                    ((lower.contains("&range=") || lower.contains("?range=") || lower.contains("&sq=")) &&
                        (pathOnly.endsWith(".mp4") || pathOnly.endsWith(".m4a") || pathOnly.endsWith(".webm"))))
            )
        if (isInitOrChunkFragment) return

        val rules = ignoreRules.value.filter { it.isEnabled }
        if (rules.any { it.pattern.isNotBlank() && lower.contains(it.pattern.lowercase()) }) {
            return
        }

        val isIgnoredYandexAsset = lower.contains("yastatic.net") ||
            lower.contains("avatars.mds.yandex.net") ||
            lower.contains("mc.yandex.") ||
            lower.contains("passport.yandex.") ||
            lower.contains("sso.yandex.") ||
            lower.contains("log.strm.yandex.") ||
            lower.contains("an.yandex.") ||
            lower.contains("yandex.ru/clck") ||
            lower.contains("/_next/static") ||
            lower.contains("/manifest.json")

        if (isIgnoredYandexAsset) return

        val hasDirectMediaHint = hintIsAudio ||
            MediaStreamParser.hasExplicitMediaExtension(normalizedUrl) ||
            MediaStreamParser.isAudioUrlHint(normalizedUrl) ||
            lower.contains("videoplayback") ||
            lower.contains("mime=video") ||
            lower.contains("mime%3dvideo") ||
            lower.contains("/stream/hls") ||
            lower.contains("/stream/progressive")

        val needsContentTypeDiscovery = !hasDirectMediaHint && (
            lower.contains("mycdn.me") ||
                lower.contains("okcdn") ||
                lower.contains("vcdn.biz") ||
                lower.contains("yandex.net") ||
                lower.contains("strm.yandex") ||
                lower.contains("sndcdn.com") ||
                lower.contains("dzcdn.net") ||
                lower.contains("scdn.co") ||
                lower.contains("bcbits.com") ||
                lower.contains("vkuseraudio") ||
                lower.contains("vk-cdn.net") ||
                lower.contains("userapi.com") ||
                lower.contains("audiomack") ||
                lower.contains("mixcloud") ||
                lower.contains("jamendo") ||
                lower.contains("/audio") ||
                lower.contains("/music") ||
                lower.contains("/track") ||
                lower.contains("cmd=media") ||
                lower.contains("st.cmd=usermusic")
            )

        if (!hasDirectMediaHint && !needsContentTypeDiscovery) return

        val cleanTitle = pageTitle.ifBlank { _browserTitle.value }
            .ifBlank { Uri.parse(pageUrl).host ?: "Captured Media" }

        val safeHintLang = hintLanguage?.trim()?.takeUnless { MediaStreamParser.isStreamProfileNotLanguage(it) }
        val resolvedHintCode = MediaStreamParser.normalizeLanguageCode(safeHintLang, safeHintLang)
        val resolvedHintLabel = if (!safeHintLang.isNullOrBlank()) {
            MediaStreamParser.formatAudioLanguageTag(
                if (resolvedHintCode.isNotBlank()) resolvedHintCode else safeHintLang,
                if (safeHintLang.length > 3) safeHintLang else null
            )
        } else ""

        if (expandedMasterUrls.contains(normalizedUrl)) return
        if (!seenStreamUrls.add(normalizedUrl)) {
            // Refresh track metadata only when something actually changed so StateFlow does not spam UI recompositions
            _rawDetectedStreams.update { cur ->
                var changed = false
                val next = cur.map { item ->
                    if (item.url == normalizedUrl) {
                        val updatedTitle = when {
                            cleanTitle.contains(" - ") && !item.title.contains(" - ") -> cleanTitle
                            isGenericStreamTitle(item.title, item.refererUrl) && !isGenericStreamTitle(cleanTitle, pageUrl) -> cleanTitle
                            else -> item.title
                        }
                        val promotedAudio = hintIsAudio && !item.isAudioOnly && item.height == 0
                        val nextFmt = if (promotedAudio && item.formatTag == "mp4") "mp3" else item.formatTag
                        val nextLangLabel = item.audioLanguage.ifBlank { resolvedHintLabel }
                        val nextLangCode = item.languageCode.ifBlank { resolvedHintCode }
                        val nextAudio = item.isAudioOnly || promotedAudio
                        if (updatedTitle != item.title ||
                            nextAudio != item.isAudioOnly ||
                            nextFmt != item.formatTag ||
                            nextLangLabel != item.audioLanguage ||
                            nextLangCode != item.languageCode
                        ) {
                            changed = true
                            item.copy(
                                title = updatedTitle,
                                isAudioOnly = nextAudio,
                                formatTag = nextFmt,
                                audioLanguage = nextLangLabel,
                                languageCode = nextLangCode
                            )
                        } else item
                    } else item
                }
                if (changed) next else cur
            }
            return
        }

        if (needsContentTypeDiscovery) {
            viewModelScope.launch(Dispatchers.IO) {
                val probedType = try {
                    engine.parser.probeContentTypeInfo(normalizedUrl, pageUrl, userAgent)
                } catch (_: Exception) {
                    null
                }
                if (probedType == null || !probedType.isMedia) return@launch
                addAndInspectDetectedStream(
                    resourceUrl = normalizedUrl,
                    pageUrl = pageUrl,
                    cleanTitle = cleanTitle,
                    userAgent = userAgent,
                    forcedFormat = probedType.formatTag,
                    forcedAudioOnly = probedType.isAudio,
                    hintLangLabel = resolvedHintLabel,
                    hintLangCode = resolvedHintCode
                )
            }
            return
        }

        addAndInspectDetectedStream(
            resourceUrl = normalizedUrl,
            pageUrl = pageUrl,
            cleanTitle = cleanTitle,
            userAgent = userAgent,
            forcedFormat = null,
            forcedAudioOnly = hintIsAudio,
            hintLangLabel = resolvedHintLabel,
            hintLangCode = resolvedHintCode
        )
    }

    private fun addAndInspectDetectedStream(
        resourceUrl: String,
        pageUrl: String,
        cleanTitle: String,
        userAgent: String?,
        forcedFormat: String?,
        forcedAudioOnly: Boolean,
        hintLangLabel: String = "",
        hintLangCode: String = ""
    ) {
        val fmt = forcedFormat ?: MediaStreamParser.detectFormatFromUrl(resourceUrl)
        val isAudio = forcedAudioOnly || MediaStreamParser.isAudioFormat(fmt) || MediaStreamParser.isAudioUrlHint(resourceUrl)

        val mapped = variantMetadataMap[resourceUrl]
        val inferredH = mapped?.height ?: if (isAudio) 0 else MediaStreamParser.inferHeightFromUrl(resourceUrl)
        val inferredAudioKbps = mapped?.audioBitrateKbps ?: if (isAudio) MediaStreamParser.inferAudioBitrateFromUrl(resourceUrl) else 0
        val (urlLangCode, urlLangLabel) = MediaStreamParser.inferAudioLanguageFromUrl(resourceUrl)
        val resolvedLangLabel = mapped?.audioLanguageLabel?.takeIf { it.isNotBlank() }
            ?: hintLangLabel.takeIf { it.isNotBlank() }
            ?: urlLangLabel
        val resolvedLangCode = mapped?.languageCode?.takeIf { it.isNotBlank() }
            ?: hintLangCode.takeIf { it.isNotBlank() }
            ?: urlLangCode
        val initialLabel = when {
            mapped != null -> mapped.titleLabel
            isAudio && resolvedLangLabel.isNotBlank() && inferredAudioKbps > 0 -> "$resolvedLangLabel • $inferredAudioKbps kbps"
            isAudio && resolvedLangLabel.isNotBlank() -> resolvedLangLabel
            isAudio && inferredAudioKbps > 0 -> "$inferredAudioKbps kbps"
            isAudio -> "Audio ${if (fmt == "mp4") "MP3" else fmt.uppercase()}"
            inferredH > 0 -> "${inferredH}p"
            else -> fmt.uppercase()
        }

        val needsProbe = mapped == null && (
            fmt == "m3u8" ||
                fmt == "mpd" ||
                !MediaStreamParser.hasExplicitMediaExtension(resourceUrl) ||
                (fmt == "mp4" && (inferredH == 0 || inferredAudioKbps == 0)) ||
                (isAudio && inferredAudioKbps == 0)
            )

        val newItem = DetectedStream(
            url = resourceUrl,
            title = cleanTitle,
            formatTag = if (isAudio && fmt == "mp4") "mp3" else fmt,
            qualityLabel = initialLabel,
            height = inferredH,
            audioBitrateKbps = inferredAudioKbps,
            bandwidthBps = mapped?.bandwidthBps ?: 0L,
            sizeBytes = mapped?.contentLengthBytes ?: 0L,
            durationSec = mapped?.durationSec ?: 0.0,
            isProbing = needsProbe,
            isAudioOnly = isAudio,
            audioLanguage = resolvedLangLabel,
            languageCode = resolvedLangCode,
            refererUrl = pageUrl,
            userAgent = userAgent
        )
        _rawDetectedStreams.update { current ->
            if (current.any { it.url == resourceUrl }) current else sortStreams(current + newItem)
        }

        // Probe in background so every MP4 and MP3 button shows its real quality
        if (needsProbe || fmt == "m3u8" || fmt == "mpd") {
            viewModelScope.launch(Dispatchers.IO) {
                val result = try {
                    engine.parser.inspectDetectedStream(
                        streamUrl = resourceUrl,
                        referer = pageUrl,
                        userAgent = userAgent,
                        cacheDir = app.cacheDir
                    )
                } catch (_: Exception) {
                    null
                }

                if (result == null) {
                    _rawDetectedStreams.update { current ->
                        current.map { item ->
                            if (item.url == resourceUrl) item.copy(isProbing = false) else item
                        }
                    }
                    return@launch
                }

                when (result) {
                    is StreamInspectionResult.MasterVariants -> {
                        if (result.isDrmProtected) {
                            val drmDur = (result.variants + result.audioVariants)
                                .maxOfOrNull { it.durationSec } ?: 0.0
                            _rawDetectedStreams.update { current ->
                                sortStreams(
                                    current.map { item ->
                                        if (item.url == resourceUrl) {
                                            item.copy(
                                                qualityLabel = "DRM",
                                                height = 0,
                                                audioBitrateKbps = 0,
                                                bandwidthBps = 0L,
                                                sizeBytes = 0L,
                                                durationSec = if (drmDur > 0.0) drmDur else item.durationSec,
                                                isMultiVariant = false,
                                                isDrmProtected = true,
                                                availableAudioTracks = emptyList(),
                                                isProbing = false
                                            )
                                        } else item
                                    }
                                )
                            }
                            return@launch
                        }
                        result.variants.forEach { variant ->
                            variantMetadataMap[variant.targetUrl] = variant
                        }
                        result.audioVariants.forEach { audioVar ->
                            variantMetadataMap[audioVar.targetUrl] = audioVar
                            if (audioVar.isMeasuredSize && audioVar.contentLengthBytes > 0L) {
                                measuredTrackBytesMap[audioVar.targetUrl] = audioVar.contentLengthBytes
                            }
                        }
                        val bestAudioOption = result.audioVariants.firstOrNull()
                        val bestAudioFromMaster = bestAudioOption?.audioBitrateKbps ?: 0
                        val distinctAudioTracks = MediaStreamParser.deduplicateAudioTracksByLanguage(result.audioVariants)
                        val hasExpandedChildren = result.variants.size > 1 || result.audioVariants.isNotEmpty()
                        if (hasExpandedChildren) {
                            expandedMasterUrls.add(resourceUrl)
                            val variantsToProbeAudio = mutableListOf<Pair<String, Long>>()
                            val pairedAudioUrlsToProbe = LinkedHashSet<String>()
                            _rawDetectedStreams.update { current ->
                                val withoutMaster = current.filterNot { it.url == resourceUrl }.toMutableList()
                                result.variants.forEach { variant ->
                                    seenStreamUrls.add(variant.targetUrl)
                                    val variantFormat = MediaStreamParser.detectFormatFromUrl(variant.targetUrl)
                                    val existingIdx = withoutMaster.indexOfFirst { it.url == variant.targetUrl }
                                    val existingAudio = if (existingIdx >= 0) withoutMaster[existingIdx].audioBitrateKbps else 0
                                    val pairedAudio = variant.pairedAudioUrl ?: bestAudioOption?.targetUrl
                                    val resolvedAudioKbps = when {
                                        existingAudio > 0 -> existingAudio
                                        variant.audioBitrateKbps > 0 -> variant.audioBitrateKbps
                                        else -> bestAudioFromMaster
                                    }
                                    if ((resolvedAudioKbps == 0 || bestAudioOption?.isMeasuredSize != true) && !pairedAudio.isNullOrBlank()) {
                                        pairedAudioUrlsToProbe.add(pairedAudio)
                                    }
                                    if ((resolvedAudioKbps == 0 && pairedAudio.isNullOrBlank()) || !variant.isMeasuredSize || variant.contentLengthBytes == 0L) {
                                        variantsToProbeAudio.add(variant.targetUrl to variant.bandwidthBps)
                                    }
                                    val masterParentLang = current.firstOrNull { it.url == resourceUrl }?.audioLanguage.orEmpty()
                                    val masterParentCode = current.firstOrNull { it.url == resourceUrl }?.languageCode.orEmpty()
                                    val singleTrackLang = if (distinctAudioTracks.size == 1) distinctAudioTracks.first().audioLanguageLabel else ""
                                    val singleTrackCode = if (distinctAudioTracks.size == 1) distinctAudioTracks.first().languageCode else ""
                                    val resolvedVariantLang = variant.audioLanguageLabel.ifBlank { singleTrackLang }.ifBlank { masterParentLang }
                                    val resolvedVariantCode = variant.languageCode.ifBlank { singleTrackCode }.ifBlank { masterParentCode }
                                    val updatedStream = DetectedStream(
                                        url = variant.targetUrl,
                                        title = cleanTitle,
                                        formatTag = variantFormat,
                                        qualityLabel = variant.titleLabel,
                                        height = variant.height,
                                        audioBitrateKbps = resolvedAudioKbps,
                                        bandwidthBps = variant.bandwidthBps,
                                        sizeBytes = variant.contentLengthBytes,
                                        durationSec = variant.durationSec,
                                        isProbing = false,
                                        isMultiVariant = false,
                                        isAudioOnly = isAudio,
                                        audioLanguage = resolvedVariantLang,
                                        languageCode = resolvedVariantCode,
                                        availableAudioTracks = distinctAudioTracks,
                                        pairedAudioUrl = pairedAudio,
                                        refererUrl = pageUrl,
                                        userAgent = userAgent
                                    )
                                    if (existingIdx >= 0) {
                                        withoutMaster[existingIdx] = updatedStream
                                    } else {
                                        withoutMaster.add(updatedStream)
                                    }
                                }
                                // Add dedicated audio-only quality variants with preserved language tags
                                result.audioVariants.forEach { audioVar ->
                                    seenStreamUrls.add(audioVar.targetUrl)
                                    if (audioVar.audioBitrateKbps == 0 || audioVar.contentLengthBytes == 0L) {
                                        pairedAudioUrlsToProbe.add(audioVar.targetUrl)
                                    }
                                    val audioFmt = MediaStreamParser.detectFormatFromUrl(audioVar.targetUrl)
                                    val existingIdx = withoutMaster.indexOfFirst { it.url == audioVar.targetUrl }
                                    val audioStream = DetectedStream(
                                        url = audioVar.targetUrl,
                                        title = cleanTitle,
                                        formatTag = audioFmt,
                                        qualityLabel = audioVar.titleLabel,
                                        height = 0,
                                        audioBitrateKbps = audioVar.audioBitrateKbps,
                                        bandwidthBps = audioVar.bandwidthBps,
                                        sizeBytes = audioVar.contentLengthBytes,
                                        durationSec = audioVar.durationSec,
                                        isProbing = false,
                                        isMultiVariant = false,
                                        isAudioOnly = true,
                                        audioLanguage = audioVar.audioLanguageLabel,
                                        languageCode = audioVar.languageCode,
                                        refererUrl = pageUrl,
                                        userAgent = userAgent
                                    )
                                    if (existingIdx >= 0) {
                                        withoutMaster[existingIdx] = audioStream
                                    } else {
                                        withoutMaster.add(audioStream)
                                    }
                                }
                                sortStreams(withoutMaster)
                            }
                            // Probe dedicated paired audio playlists once to populate kbps & size while preserving language label
                            pairedAudioUrlsToProbe.forEach { audioUrl ->
                                launch(Dispatchers.IO) {
                                    val single = try {
                                        engine.parser.inspectDetectedStream(
                                            streamUrl = audioUrl,
                                            referer = pageUrl,
                                            userAgent = userAgent,
                                            cacheDir = app.cacheDir
                                        ) as? StreamInspectionResult.SingleStream
                                    } catch (_: Exception) {
                                        null
                                    }
                                    if (single != null && (single.audioBitrateKbps > 0 || single.sizeBytes > 0L || single.durationSec > 0.0)) {
                                        if (single.sizeBytes > 0L && single.isMeasuredSize) {
                                            measuredTrackBytesMap[audioUrl] = single.sizeBytes
                                        }
                                        _rawDetectedStreams.update { cur ->
                                            sortStreams(
                                                cur.map { item ->
                                                    when {
                                                        item.url == audioUrl -> {
                                                            val resolvedKbps = if (single.audioBitrateKbps > 0) single.audioBitrateKbps else item.audioBitrateKbps
                                                            val newLabel = when {
                                                                item.audioLanguage.isNotBlank() && resolvedKbps > 0 ->
                                                                    "${item.audioLanguage} • $resolvedKbps kbps"
                                                                item.audioLanguage.isNotBlank() -> item.audioLanguage
                                                                resolvedKbps > 0 -> "$resolvedKbps kbps"
                                                                else -> item.qualityLabel
                                                            }
                                                            item.copy(
                                                                audioBitrateKbps = resolvedKbps,
                                                                sizeBytes = if (single.sizeBytes > 0L) single.sizeBytes else item.sizeBytes,
                                                                durationSec = if (single.durationSec > 0.0) single.durationSec else item.durationSec,
                                                                qualityLabel = newLabel
                                                            )
                                                        }
                                                        item.pairedAudioUrl == audioUrl -> {
                                                            val updatedTracks = item.availableAudioTracks.map { trk ->
                                                                if (trk.targetUrl == audioUrl && single.sizeBytes > 0L) {
                                                                    trk.copy(
                                                                        contentLengthBytes = single.sizeBytes,
                                                                        audioBitrateKbps = single.audioBitrateKbps.takeIf { it > 0 } ?: trk.audioBitrateKbps,
                                                                        isMeasuredSize = single.isMeasuredSize
                                                                    )
                                                                } else trk
                                                            }
                                                            item.copy(
                                                                audioBitrateKbps = if (single.audioBitrateKbps > 0) single.audioBitrateKbps else item.audioBitrateKbps,
                                                                durationSec = if (single.durationSec > 0.0 && item.durationSec == 0.0) single.durationSec else item.durationSec,
                                                                availableAudioTracks = updatedTracks
                                                            )
                                                        }
                                                        else -> item
                                                    }
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                            // Probe muxed audio track kbps & real VBR size for expanded variants
                            variantsToProbeAudio.forEach { (variantUrl, variantBandwidth) ->
                                launch(Dispatchers.IO) {
                                    val single = try {
                                        engine.parser.inspectDetectedStream(
                                            streamUrl = variantUrl,
                                            referer = pageUrl,
                                            userAgent = userAgent,
                                            cacheDir = app.cacheDir,
                                            knownBandwidthBps = variantBandwidth
                                        ) as? StreamInspectionResult.SingleStream
                                    } catch (_: Exception) {
                                        null
                                    }
                                    if (single != null && (single.audioBitrateKbps > 0 || single.sizeBytes > 0L || single.durationSec > 0.0)) {
                                        val alreadyMeasuredFromMaster = variantMetadataMap[variantUrl]?.isMeasuredSize == true
                                        _rawDetectedStreams.update { cur ->
                                            sortStreams(
                                                cur.map { item ->
                                                    if (item.url == variantUrl) {
                                                        val updatedSize = when {
                                                            alreadyMeasuredFromMaster && item.sizeBytes > 0L -> item.sizeBytes
                                                            single.sizeBytes > 0L && single.isMeasuredSize -> {
                                                                measuredTrackBytesMap[variantUrl] = single.sizeBytes
                                                                val pairedBytes = if (!item.pairedAudioUrl.isNullOrBlank()) {
                                                                    measuredTrackBytesMap[item.pairedAudioUrl]
                                                                        ?: item.availableAudioTracks.firstOrNull { it.targetUrl == item.pairedAudioUrl }?.contentLengthBytes?.takeIf { it > 0L }
                                                                        ?: if (item.audioBitrateKbps > 0 && single.durationSec > 0.0) {
                                                                            ((item.audioBitrateKbps * 1000.0 * single.durationSec) / 8.0).toLong()
                                                                        } else 0L
                                                                } else 0L
                                                                single.sizeBytes + pairedBytes
                                                            }
                                                            item.sizeBytes > 0L -> item.sizeBytes
                                                            else -> single.sizeBytes
                                                        }
                                                        item.copy(
                                                            audioBitrateKbps = if (single.audioBitrateKbps > 0) single.audioBitrateKbps else item.audioBitrateKbps,
                                                            bandwidthBps = if (!alreadyMeasuredFromMaster && single.isMeasuredSize && single.bandwidthBps > 0L) single.bandwidthBps else item.bandwidthBps,
                                                            sizeBytes = updatedSize,
                                                            durationSec = if (single.durationSec > 0.0) single.durationSec else item.durationSec
                                                        )
                                                    } else item
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            val only = result.variants.firstOrNull()
                            if (only != null) {
                                variantMetadataMap[resourceUrl] = only
                            }
                            _rawDetectedStreams.update { current ->
                                sortStreams(
                                    current.map { item ->
                                        if (item.url == resourceUrl) {
                                            item.copy(
                                                height = only?.height ?: item.height,
                                                audioBitrateKbps = only?.audioBitrateKbps?.takeIf { it > 0 } ?: bestAudioFromMaster,
                                                bandwidthBps = only?.bandwidthBps ?: item.bandwidthBps,
                                                sizeBytes = only?.contentLengthBytes?.takeIf { it > 0L } ?: item.sizeBytes,
                                                durationSec = only?.durationSec?.takeIf { it > 0.0 } ?: item.durationSec,
                                                qualityLabel = only?.titleLabel ?: item.qualityLabel,
                                                audioLanguage = only?.audioLanguageLabel?.ifBlank { bestAudioOption?.audioLanguageLabel.orEmpty() }?.ifBlank { item.audioLanguage } ?: item.audioLanguage,
                                                languageCode = only?.languageCode?.ifBlank { bestAudioOption?.languageCode.orEmpty() }?.ifBlank { item.languageCode } ?: item.languageCode,
                                                availableAudioTracks = distinctAudioTracks,
                                                pairedAudioUrl = only?.pairedAudioUrl ?: bestAudioOption?.targetUrl,
                                                isProbing = false
                                            )
                                        } else item
                                    }
                                )
                            }
                        }
                    }

                    is StreamInspectionResult.SingleStream -> {
                        _rawDetectedStreams.update { current ->
                            sortStreams(
                                current.map { item ->
                                    if (item.url == resourceUrl) {
                                        if (result.isDrmProtected) {
                                            item.copy(
                                                formatTag = result.formatTag.ifBlank { item.formatTag },
                                                height = 0,
                                                audioBitrateKbps = 0,
                                                bandwidthBps = 0L,
                                                sizeBytes = 0L,
                                                durationSec = if (result.durationSec > 0.0) result.durationSec else item.durationSec,
                                                qualityLabel = "DRM",
                                                availableAudioTracks = emptyList(),
                                                isMultiVariant = false,
                                                isDrmProtected = true,
                                                drmReason = result.drmReason,
                                                isProbing = false
                                            )
                                        } else {
                                            val finalHeight = if (result.height > 0) result.height else item.height
                                            val finalAudioKbps = if (result.audioBitrateKbps > 0) result.audioBitrateKbps else item.audioBitrateKbps
                                            val finalAudioOnly = result.isAudioOnly || item.isAudioOnly
                                            val finalFmt = result.formatTag.ifBlank { item.formatTag }
                                            val finalLabel = when {
                                                finalAudioOnly && item.audioLanguage.isNotBlank() && finalAudioKbps > 0 ->
                                                    "${item.audioLanguage} • $finalAudioKbps kbps"
                                                finalAudioOnly && item.audioLanguage.isNotBlank() ->
                                                    item.audioLanguage
                                                result.label.isNotBlank() -> result.label
                                                else -> item.qualityLabel
                                            }
                                            val finalAudioTracks = if (result.audioTracks.isNotEmpty()) {
                                                MediaStreamParser.deduplicateAudioTracksByLanguage(result.audioTracks)
                                            } else {
                                                item.availableAudioTracks
                                            }
                                            item.copy(
                                                formatTag = finalFmt,
                                                isAudioOnly = finalAudioOnly,
                                                height = if (finalAudioOnly) 0 else finalHeight,
                                                audioBitrateKbps = finalAudioKbps,
                                                bandwidthBps = if (result.bandwidthBps > 0L) result.bandwidthBps else item.bandwidthBps,
                                                sizeBytes = if (result.sizeBytes > 0L) result.sizeBytes else item.sizeBytes,
                                                durationSec = if (result.durationSec > 0.0) result.durationSec else item.durationSec,
                                                qualityLabel = finalLabel,
                                                availableAudioTracks = finalAudioTracks,
                                                isDrmProtected = false,
                                                isProbing = false
                                            )
                                        }
                                    } else item
                                }
                            )
                        }
                    }

                    is StreamInspectionResult.NotMedia -> {
                        _rawDetectedStreams.update { current ->
                            current.filterNot { it.url == resourceUrl }
                        }
                    }
                }
            }
        }
    }

    fun pauseTask(taskId: Long) = engine.pauseTask(taskId)
    fun resumeTask(taskId: Long) = engine.startTask(taskId)
    fun cancelTask(taskId: Long) = engine.cancelTask(taskId)
    fun pauseAll() = engine.pauseAll()
    fun resumeAll() = engine.resumeAll()

    fun deleteCompletedMedia(item: DownloadTaskEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            item.localFilePath?.let { path ->
                try {
                    File(path).delete()
                } catch (_: Exception) {
                }
            }
            item.mediaStoreUri?.let { uriStr ->
                try {
                    val uri = Uri.parse(uriStr)
                    if (DocumentsContract.isDocumentUri(app, uri)) {
                        DocumentsContract.deleteDocument(app.contentResolver, uri)
                    } else {
                        app.contentResolver.delete(uri, null, null)
                    }
                } catch (_: Exception) {
                }
            }
            dao.deleteTaskById(item.id)
            refreshAvailableSpace()
        }
    }

    fun shareMedia(item: DownloadTaskEntity) {
        val uri = item.mediaStoreUri?.let { Uri.parse(it) } ?: return
        val mime = if (item.outputType == MediaOutputType.AUDIO.name) "audio/*" else "video/*"
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        app.startActivity(Intent.createChooser(intent, "Share ${item.title}").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }

    fun openMediaExternal(item: DownloadTaskEntity) {
        val uri = item.mediaStoreUri?.let { Uri.parse(it) } ?: return
        val mime = when {
            item.outputType == MediaOutputType.AUDIO.name -> "audio/*"
            item.formatTag.equals("mp4", ignoreCase = true) -> "video/mp4"
            item.formatTag.equals("webm", ignoreCase = true) -> "video/webm"
            else -> "video/*"
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            app.startActivity(Intent.createChooser(intent, item.title).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }
    }

    fun toggleIgnoreRule(rule: IgnoreRuleEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            dao.updateIgnoreRule(rule.copy(isEnabled = !rule.isEnabled))
        }
    }

    fun addCustomIgnoreRule(pattern: String) {
        val trimmed = pattern.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            dao.insertIgnoreRule(
                IgnoreRuleEntity(pattern = trimmed, isPredefined = false, isEnabled = true)
            )
        }
    }

    fun deleteCustomIgnoreRule(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            dao.deleteCustomRule(id)
        }
    }

    fun updateLanguage(code: String) {
        viewModelScope.launch { settingsRepo.setLanguageCode(code) }
    }

    fun updateSaveFolder(name: String) {
        viewModelScope.launch {
            settingsRepo.setSaveFolderName(name)
            settingsRepo.setCustomTreeUri(null)
            refreshAvailableSpace()
        }
    }

    fun updateCustomTreeUri(uriString: String?) {
        viewModelScope.launch {
            settingsRepo.setCustomTreeUri(uriString)
            refreshAvailableSpace()
        }
    }

    fun updateAutoClose(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setAutoCloseBrowserOnDetect(enabled) }
    }

    fun updateMaxConnections(count: Int) {
        viewModelScope.launch { settingsRepo.setMaxConnections(count) }
    }

    fun updateSoundNotification(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setSoundNotificationEnabled(enabled) }
    }

    fun updateVibrateNotification(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setVibrateNotificationEnabled(enabled) }
    }

    fun updateAdBlockerEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setAdBlockerEnabled(enabled) }
    }

    fun updateReleaseSourceUrl(rawSource: String) {
        viewModelScope.launch {
            settingsRepo.setUpdateSourceUrl(rawSource.trim())
            _updateState.value = AppUpdateState.Idle
        }
    }

    fun checkForAppUpdate(overrideSource: String? = null) {
        viewModelScope.launch {
            val source = (overrideSource ?: settings.value.updateSourceUrl)
                .trim()
                .ifBlank { AppUpdateChecker.DEFAULT_UPDATE_SOURCE.trim() }
            if (overrideSource != null) {
                settingsRepo.setUpdateSourceUrl(source)
            }
            if (source.isBlank()) {
                _updateState.value = AppUpdateState.NoSourceConfigured
                return@launch
            }
            _updateState.value = AppUpdateState.Checking
            _updateState.value = AppUpdateChecker.checkForUpdates(
                rawSource = source,
                currentVersion = BuildConfig.VERSION_NAME,
                currentVersionCode = BuildConfig.VERSION_CODE
            )
        }
    }

    fun resetUpdateState() {
        _updateState.value = AppUpdateState.Idle
    }

    companion object {
        internal fun matchesMuxedLanguage(variant: StreamQualityOption, audioOpt: StreamQualityOption): Boolean {
            val vLabel = variant.audioLanguageLabel.trim()
            val aLabel = audioOpt.audioLanguageLabel.trim()
            if (vLabel.isNotBlank() && aLabel.isNotBlank()) {
                if (vLabel.equals(aLabel, ignoreCase = true)) return true
            }
            val vCode = variant.languageCode.trim()
            val aCode = audioOpt.languageCode.trim()
            return vCode.isNotBlank() && aCode.isNotBlank() && vCode.equals(aCode, ignoreCase = true)
        }

        internal fun collapseVideoOptionsForDisplay(
            allVariants: List<StreamQualityOption>,
            selectedAudio: StreamQualityOption?
        ): List<StreamQualityOption> {
            if (allVariants.isEmpty()) return emptyList()
            val langMatched = if (selectedAudio != null &&
                (selectedAudio.audioLanguageLabel.isNotBlank() || selectedAudio.languageCode.isNotBlank())
            ) {
                allVariants.filter { matchesMuxedLanguage(it, selectedAudio) }
            } else {
                emptyList()
            }
            val filtered = if (langMatched.isNotEmpty() && selectedAudio != null) {
                val matchedHeights = langMatched.map { it.height }.filter { it > 0 }.toSet()
                val maxMatchedHeight = matchedHeights.maxOrNull() ?: 0
                val extraResolutions = allVariants.filter { opt ->
                    !matchesMuxedLanguage(opt, selectedAudio) &&
                        opt.height > 0 &&
                        opt.height !in matchedHeights &&
                        (opt.height > maxMatchedHeight ||
                            (opt.audioLanguageLabel.isBlank() && opt.languageCode.isBlank()))
                }
                langMatched + extraResolutions
            } else {
                allVariants
            }
            return filtered
                .groupBy { opt ->
                    val cleanTitle = opt.titleLabel.trim().lowercase()
                    if (cleanTitle.isNotBlank()) cleanTitle else "${opt.height}p#${opt.formatTag.lowercase()}"
                }
                .values
                .map { grp -> grp.maxByOrNull { maxOf(it.bandwidthBps, it.contentLengthBytes) }!! }
                .sortedWith(
                    compareByDescending<StreamQualityOption> { it.height }
                        .thenByDescending { it.contentLengthBytes }
                        .thenByDescending { it.bandwidthBps }
                )
        }
    }
}
