package com.example.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.VideoDownloaderApp
import com.example.data.local.DownloadTaskEntity
import com.example.data.local.IgnoreRuleEntity
import com.example.data.local.MediaOutputType
import com.example.data.settings.DownloaderSettings
import com.example.download.DetectedStream
import com.example.download.MediaStoreSaver
import com.example.download.MediaStreamParser
import com.example.download.StreamInspectionResult
import com.example.download.StreamQualityOption
import com.example.ui.components.QualityPickerUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

    val completedMedia: StateFlow<List<DownloadTaskEntity>> = dao.observeCompletedDownloads()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val ignoreRules: StateFlow<List<IgnoreRuleEntity>> = dao.observeIgnoreRules()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val settings: StateFlow<DownloaderSettings> = settingsRepo.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), DownloaderSettings())

    private val _urlInput = MutableStateFlow("")
    val urlInput: StateFlow<String> = _urlInput.asStateFlow()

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

    private val _detectedStreams = MutableStateFlow<List<DetectedStream>>(emptyList())
    val detectedStreams: StateFlow<List<DetectedStream>> = _detectedStreams.asStateFlow()

    private val _browserTitle = MutableStateFlow("")
    val browserTitle: StateFlow<String> = _browserTitle.asStateFlow()

    private val _qualityPickerState = MutableStateFlow(QualityPickerUiState())
    val qualityPickerState: StateFlow<QualityPickerUiState> = _qualityPickerState.asStateFlow()

    private val seenStreamUrls = ConcurrentHashMap.newKeySet<String>()
    private val expandedMasterUrls = ConcurrentHashMap.newKeySet<String>()
    private val variantMetadataMap = ConcurrentHashMap<String, StreamQualityOption>()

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
        _selectedOutputType.value = type
    }

    fun refreshAvailableSpace() {
        viewModelScope.launch(Dispatchers.IO) {
            _availableSpaceText.value = MediaStoreSaver.formatFileSize(MediaStoreSaver.getAvailableStorageBytes())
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

    /**
     * Starts download directly when the clicked row already represents a specific quality
     * (e.g. 1080p / 720p / 480p / 320p / 240p), or opens the quality picker if multi-variant/unprobed.
     * Returns true if download started immediately without opening the modal picker.
     */
    fun startDetectedStreamDownload(stream: DetectedStream, outputType: MediaOutputType): Boolean {
        if (stream.isMultiVariant || (stream.isProbing && stream.height == 0 && !stream.isAudioOnly)) {
            requestStreamQualityPicker(stream, outputType)
            return false
        }
        val resolvedTitle = _customTitleInput.value.trim().ifBlank { stream.title }
        val resolvedFormatTag = when {
            outputType == MediaOutputType.AUDIO -> "mp3"
            stream.height > 0 -> "${stream.height}p • ${stream.formatTag}"
            else -> stream.formatTag
        }
        engine.enqueueDownload(
            title = resolvedTitle,
            sourceUrl = stream.refererUrl ?: stream.url,
            streamUrl = stream.url,
            formatTag = resolvedFormatTag,
            outputType = outputType,
            refererUrl = stream.refererUrl,
            userAgent = stream.userAgent
        )
        _customTitleInput.value = ""
        return true
    }

    fun requestStreamQualityPicker(stream: DetectedStream, outputType: MediaOutputType) {
        val resolvedTitle = _customTitleInput.value.trim().ifBlank { stream.title }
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
            val probed = try {
                engine.parser.probeAvailableQualities(
                    streamUrl = stream.url,
                    referer = stream.refererUrl,
                    userAgent = stream.userAgent,
                    preferAudio = outputType == MediaOutputType.AUDIO
                )
            } catch (_: Exception) {
                emptyList()
            }
            val options = probed.ifEmpty {
                listOf(
                    StreamQualityOption(
                        height = stream.height,
                        titleLabel = stream.qualityLabel.ifBlank {
                            if (outputType == MediaOutputType.AUDIO) "Audio" else "Original"
                        },
                        bandwidthBps = stream.bandwidthBps,
                        targetUrl = stream.url,
                        formatTag = stream.formatTag,
                        isRecommended = true
                    )
                )
            }
            _qualityPickerState.value = _qualityPickerState.value.copy(
                isLoading = false,
                options = options,
                selectedIndex = 0
            )
        }
    }

    fun selectQualityOption(index: Int) {
        _qualityPickerState.value = _qualityPickerState.value.copy(selectedIndex = index)
    }

    fun confirmQualityDownload(option: StreamQualityOption) {
        val state = _qualityPickerState.value
        engine.enqueueDownload(
            title = state.title,
            sourceUrl = state.sourceUrl,
            streamUrl = option.targetUrl,
            formatTag = option.formatTag,
            outputType = state.outputType,
            refererUrl = state.refererUrl,
            userAgent = state.userAgent
        )
        _customTitleInput.value = ""
        _qualityPickerState.value = QualityPickerUiState()
    }

    fun dismissQualityPicker() {
        _qualityPickerState.value = QualityPickerUiState()
    }

    fun clearDetectedStreams() {
        seenStreamUrls.clear()
        expandedMasterUrls.clear()
        variantMetadataMap.clear()
        _detectedStreams.value = emptyList()
        _browserTitle.value = ""
    }

    fun updateBrowserPageTitle(title: String) {
        if (title.isNotBlank()) {
            _browserTitle.value = title
        }
    }

    private fun sortStreams(list: List<DetectedStream>): List<DetectedStream> {
        return list.sortedWith(
            compareByDescending<DetectedStream> { if (it.isAudioOnly) 0 else 1 }
                .thenByDescending { it.height }
                .thenByDescending { it.bandwidthBps }
                .thenByDescending { it.sizeBytes }
                .thenBy { it.detectedAt }
        )
    }

    fun onWebResourceSeen(
        resourceUrl: String,
        pageUrl: String,
        pageTitle: String,
        userAgent: String?
    ) {
        val lower = resourceUrl.lowercase()
        val looksLikeMedia = lower.contains(".m3u8") ||
            lower.contains(".mpd") ||
            lower.contains(".mp4") ||
            lower.contains(".mp3") ||
            lower.contains(".m4a") ||
            lower.contains(".webm") ||
            lower.contains(".aac") ||
            lower.contains(".ogg")
        if (!looksLikeMedia) return

        // Skip individual .ts/.m4s segments (handled inside playlists)
        if (lower.contains(".ts?") || lower.endsWith(".ts") || lower.contains(".m4s?") || lower.endsWith(".m4s")) return

        val rules = ignoreRules.value.filter { it.isEnabled }
        if (rules.any { it.pattern.isNotBlank() && lower.contains(it.pattern.lowercase()) }) {
            return
        }

        if (expandedMasterUrls.contains(resourceUrl) || !seenStreamUrls.add(resourceUrl)) {
            return
        }

        val fmt = MediaStreamParser.detectFormatFromUrl(resourceUrl)
        val isAudio = MediaStreamParser.isAudioFormat(fmt)
        val cleanTitle = pageTitle.ifBlank { _browserTitle.value }
            .ifBlank { Uri.parse(pageUrl).host ?: "Captured Media" }

        val mapped = variantMetadataMap[resourceUrl]
        val inferredH = mapped?.height ?: MediaStreamParser.inferHeightFromUrl(resourceUrl)
        val initialLabel = when {
            mapped != null -> mapped.titleLabel
            isAudio -> "Audio ${fmt.uppercase()}"
            inferredH > 0 -> "${inferredH}p"
            else -> fmt.uppercase()
        }

        val newItem = DetectedStream(
            url = resourceUrl,
            title = cleanTitle,
            formatTag = fmt,
            qualityLabel = initialLabel,
            height = inferredH,
            bandwidthBps = mapped?.bandwidthBps ?: 0L,
            sizeBytes = mapped?.contentLengthBytes ?: 0L,
            isProbing = mapped == null && (fmt == "m3u8" || fmt == "mpd" || (fmt == "mp4" && inferredH == 0)),
            isAudioOnly = isAudio,
            refererUrl = pageUrl,
            userAgent = userAgent
        )
        _detectedStreams.update { current ->
            if (current.any { it.url == resourceUrl }) current else sortStreams(current + newItem)
        }

        // Probe in background so every stream button shows its real resolution (1080p, 720p, 480p, 320p, 240p)
        if (newItem.isProbing || fmt == "m3u8" || fmt == "mpd") {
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
                    _detectedStreams.update { current ->
                        current.map { item ->
                            if (item.url == resourceUrl) item.copy(isProbing = false) else item
                        }
                    }
                    return@launch
                }

                when (result) {
                    is StreamInspectionResult.MasterVariants -> {
                        result.variants.forEach { variant ->
                            variantMetadataMap[variant.targetUrl] = variant
                        }
                        if (result.variants.size > 1) {
                            expandedMasterUrls.add(resourceUrl)
                            _detectedStreams.update { current ->
                                val withoutMaster = current.filterNot { it.url == resourceUrl }.toMutableList()
                                result.variants.forEach { variant ->
                                    seenStreamUrls.add(variant.targetUrl)
                                    val variantFormat = MediaStreamParser.detectFormatFromUrl(variant.targetUrl)
                                    val existingIdx = withoutMaster.indexOfFirst { it.url == variant.targetUrl }
                                    val updatedStream = DetectedStream(
                                        url = variant.targetUrl,
                                        title = cleanTitle,
                                        formatTag = variantFormat,
                                        qualityLabel = variant.titleLabel,
                                        height = variant.height,
                                        bandwidthBps = variant.bandwidthBps,
                                        sizeBytes = variant.contentLengthBytes,
                                        isProbing = false,
                                        isMultiVariant = false,
                                        isAudioOnly = isAudio,
                                        refererUrl = pageUrl,
                                        userAgent = userAgent
                                    )
                                    if (existingIdx >= 0) {
                                        withoutMaster[existingIdx] = updatedStream
                                    } else {
                                        withoutMaster.add(updatedStream)
                                    }
                                }
                                sortStreams(withoutMaster)
                            }
                        } else {
                            val only = result.variants.firstOrNull()
                            _detectedStreams.update { current ->
                                sortStreams(
                                    current.map { item ->
                                        if (item.url == resourceUrl) {
                                            item.copy(
                                                height = only?.height ?: item.height,
                                                bandwidthBps = only?.bandwidthBps ?: item.bandwidthBps,
                                                qualityLabel = only?.titleLabel ?: item.qualityLabel,
                                                isProbing = false
                                            )
                                        } else item
                                    }
                                )
                            }
                        }
                    }

                    is StreamInspectionResult.SingleStream -> {
                        _detectedStreams.update { current ->
                            sortStreams(
                                current.map { item ->
                                    if (item.url == resourceUrl) {
                                        val finalHeight = if (result.height > 0) result.height else item.height
                                        val finalLabel = if (result.label.isNotBlank()) result.label else item.qualityLabel
                                        item.copy(
                                            height = finalHeight,
                                            bandwidthBps = if (result.bandwidthBps > 0L) result.bandwidthBps else item.bandwidthBps,
                                            sizeBytes = if (result.sizeBytes > 0L) result.sizeBytes else item.sizeBytes,
                                            qualityLabel = finalLabel,
                                            isProbing = false
                                        )
                                    } else item
                                }
                            )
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
                    app.contentResolver.delete(Uri.parse(uriStr), null, null)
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
        viewModelScope.launch { settingsRepo.setSaveFolderName(name) }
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
}
