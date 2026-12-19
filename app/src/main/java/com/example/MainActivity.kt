package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.DownloadTaskEntity
import com.example.ui.MainViewModel
import com.example.ui.components.LanguagePickerDialog
import com.example.ui.components.QualityPickerDialog
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.i18n.StringsProvider
import com.example.ui.screens.DownloadScreen
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.MediaPlayerScreen
import com.example.ui.screens.SaveFolderPickerDialog
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.TaskScreen
import com.example.ui.screens.WebBrowserExtractorScreen
import com.example.ui.theme.DarkBackground
import com.example.ui.theme.DarkSurface
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.VideoDownloaderTheme
import com.example.ui.theme.VioletBright
import com.example.ui.theme.VioletHeaderEnd
import com.example.ui.theme.VioletHeaderStart
import com.example.ui.theme.VioletSubtle

private sealed interface OverlayRoute {
    data object None : OverlayRoute
    data class WebBrowser(val url: String) : OverlayRoute
    data object Settings : OverlayRoute
    data class Player(val media: DownloadTaskEntity) : OverlayRoute
}

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIncomingShareIntent(intent)

        setContent {
            VideoDownloaderTheme {
                VideoDownloaderRoot(viewModel = viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingShareIntent(intent)
    }

    private fun handleIncomingShareIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
            if (!sharedText.isNullOrBlank()) {
                val urlMatch = Regex("https?://\\S+").find(sharedText)?.value ?: sharedText.trim()
                viewModel.setUrlInput(urlMatch)
            }
        }
    }
}

@Composable
private fun VideoDownloaderRoot(viewModel: MainViewModel) {
    val context = LocalContext.current
    val activeTasks by viewModel.activeTasks.collectAsStateWithLifecycle()
    val liveDownloadStats by viewModel.liveDownloadStats.collectAsStateWithLifecycle()
    val completedMedia by viewModel.completedMedia.collectAsStateWithLifecycle()
    val ignoreRules by viewModel.ignoreRules.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val urlInput by viewModel.urlInput.collectAsStateWithLifecycle()
    val customTitleInput by viewModel.customTitleInput.collectAsStateWithLifecycle()
    val selectedTaskSubTab by viewModel.selectedTaskSubTab.collectAsStateWithLifecycle()
    val selectedOutputType by viewModel.selectedOutputType.collectAsStateWithLifecycle()
    val availableSpaceText by viewModel.availableSpaceText.collectAsStateWithLifecycle()
    val detectedStreams by viewModel.detectedStreams.collectAsStateWithLifecycle()
    val qualityPickerState by viewModel.qualityPickerState.collectAsStateWithLifecycle()

    var currentMainTab by rememberSaveable { mutableIntStateOf(0) } // 0 = Task, 1 = Download, 2 = Library
    var overlayRoute by remember { mutableStateOf<OverlayRoute>(OverlayRoute.None) }
    var showQuickLanguageDialog by remember { mutableStateOf(false) }
    var showSaveFolderDialog by remember { mutableStateOf(false) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
        onResult = { }
    )

    fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    LaunchedEffect(currentMainTab, settings.customTreeUri) {
        if (currentMainTab == 0 || currentMainTab == 2) {
            viewModel.refreshAvailableSpace()
        }
    }

    val effectiveLangCode = remember(settings.languageCode) {
        val code = StringsProvider.effectiveLanguageCode(settings.languageCode)
        val locales = when {
            code.startsWith("ru") -> LocaleList.forLanguageTags("ru-RU,ru,ro-RO,ro")
            code.startsWith("ro") -> LocaleList.forLanguageTags("ro-RO,ro,ru-RU,ru")
            code.startsWith("en") -> LocaleList.forLanguageTags("en-US,en")
            else -> LocaleList.forLanguageTags("$code,ru,en")
        }
        LocaleList.setDefault(locales)
        code
    }

    val appStrings = remember(settings.languageCode) {
        StringsProvider.resolve(settings.languageCode)
    }

    CompositionLocalProvider(LocalAppStrings provides appStrings) {
        val strings = LocalAppStrings.current
        Box(modifier = Modifier.fillMaxSize()) {
        when (val route = overlayRoute) {
        is OverlayRoute.WebBrowser -> {
            val blockedPatterns = remember(ignoreRules) {
                ignoreRules.filter { it.isEnabled }.map { it.pattern }
            }
            WebBrowserExtractorScreen(
                initialUrl = com.example.download.MediaStreamParser.resolveBrowserInputUrl(route.url),
                preferredLanguageCode = effectiveLangCode,
                preferredOutputType = selectedOutputType,
                detectedStreams = detectedStreams,
                autoCloseOnDetect = settings.autoCloseBrowserOnDetect,
                blockedUrlPatterns = blockedPatterns,
                adBlockerEnabled = settings.adBlockerEnabled,
                onToggleAdBlocker = viewModel::updateAdBlockerEnabled,
                onResourceSeen = { resUrl, pageUrl, pageTitle, ua, hintIsAudio, hintLang ->
                    viewModel.onWebResourceSeen(resUrl, pageUrl, pageTitle, ua, hintIsAudio, hintLang)
                },
                onPageChanged = { newUrl -> viewModel.onBrowserPageChanged(newUrl) },
                onPageTitleChanged = { viewModel.updateBrowserPageTitle(it) },
                onDownloadStream = { stream, outType ->
                    ensureNotificationPermission()
                    val startedImmediately = viewModel.startDetectedStreamDownload(stream, outType)
                    if (startedImmediately) {
                        val qLabel = stream.qualityLabel.ifBlank { outType.name }
                        android.widget.Toast.makeText(
                            context,
                            "${strings.downloadNow}: $qLabel",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                        if (settings.autoCloseBrowserOnDetect) {
                            overlayRoute = OverlayRoute.None
                            currentMainTab = 1
                        }
                    }
                },
                onClose = {
                    overlayRoute = OverlayRoute.None
                }
            )
        }

        is OverlayRoute.Settings -> {
            val updateState by viewModel.updateState.collectAsStateWithLifecycle()
            SettingsScreen(
                settings = settings,
                ignoreRules = ignoreRules,
                updateState = updateState,
                onUpdateLanguage = viewModel::updateLanguage,
                onUpdateSaveFolder = viewModel::updateSaveFolder,
                onUpdateCustomTreeUri = viewModel::updateCustomTreeUri,
                onUpdateAutoClose = viewModel::updateAutoClose,
                onUpdateMaxConnections = viewModel::updateMaxConnections,
                onUpdateSound = viewModel::updateSoundNotification,
                onUpdateVibrate = viewModel::updateVibrateNotification,
                onUpdateAdBlocker = viewModel::updateAdBlockerEnabled,
                onToggleIgnoreRule = viewModel::toggleIgnoreRule,
                onAddCustomIgnoreRule = viewModel::addCustomIgnoreRule,
                onDeleteCustomIgnoreRule = viewModel::deleteCustomIgnoreRule,
                onCheckForUpdate = viewModel::checkForAppUpdate,
                onSaveUpdateSource = viewModel::updateReleaseSourceUrl,
                onResetUpdateState = viewModel::resetUpdateState,
                onBack = { overlayRoute = OverlayRoute.None }
            )
        }

        is OverlayRoute.Player -> {
            MediaPlayerScreen(
                media = route.media,
                onOpenExternal = { viewModel.openMediaExternal(route.media) },
                onShare = { viewModel.shareMedia(route.media) },
                onBack = { overlayRoute = OverlayRoute.None }
            )
        }

        OverlayRoute.None -> {

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(DarkBackground)
    ) {
        val useNavigationRail = maxWidth >= 600.dp

        Scaffold(
            containerColor = DarkBackground,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Brush.horizontalGradient(listOf(VioletHeaderStart, VioletHeaderEnd)))
                        .windowInsetsPadding(WindowInsets.statusBars)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(56.dp)
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.titleLarge,
                            color = Color.White,
                            modifier = Modifier.weight(1f)
                        )
                        val activeLangBadge = remember(settings.languageCode) {
                            StringsProvider.effectiveLanguageCode(settings.languageCode)
                                .take(2)
                                .uppercase()
                                .ifBlank { "EN" }
                        }
                        Surface(
                            color = Color.White.copy(alpha = 0.16f),
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clickable { showQuickLanguageDialog = true }
                                .testTag("topbar_language_button")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Language,
                                    contentDescription = strings.selectLanguage,
                                    tint = Color.White,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = activeLangBadge,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                            }
                        }
                        Spacer(Modifier.width(4.dp))
                        IconButton(
                            onClick = { overlayRoute = OverlayRoute.Settings },
                            modifier = Modifier.testTag("settings_gear_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Settings,
                                contentDescription = strings.settingsTitle,
                                tint = Color.White
                            )
                        }
                    }
                }
            },
            bottomBar = {
                if (!useNavigationRail) {
                    NavigationBar(
                        containerColor = DarkSurface,
                        tonalElevation = 4.dp
                    ) {
                        NavigationBarItem(
                            selected = currentMainTab == 0,
                            onClick = { currentMainTab = 0 },
                            icon = {
                                Icon(
                                    imageVector = if (currentMainTab == 0) Icons.Filled.AddCircle else Icons.Outlined.AddCircleOutline,
                                    contentDescription = strings.tabTask
                                )
                            },
                            label = { Text(strings.tabTask) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = VioletBright,
                                selectedTextColor = VioletBright,
                                indicatorColor = VioletSubtle,
                                unselectedIconColor = TextSecondary,
                                unselectedTextColor = TextSecondary
                            ),
                            modifier = Modifier.testTag("nav_tab_task")
                        )
                        NavigationBarItem(
                            selected = currentMainTab == 1,
                            onClick = { currentMainTab = 1 },
                            icon = {
                                BadgedBox(
                                    badge = {
                                        if (activeTasks.isNotEmpty()) {
                                            Badge(containerColor = VioletBright) {
                                                Text("${activeTasks.size}", color = Color.Black)
                                            }
                                        }
                                    }
                                ) {
                                    Icon(
                                        imageVector = if (currentMainTab == 1) Icons.Filled.Download else Icons.Outlined.Download,
                                        contentDescription = strings.tabDownload
                                    )
                                }
                            },
                            label = { Text(strings.tabDownload) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = VioletBright,
                                selectedTextColor = VioletBright,
                                indicatorColor = VioletSubtle,
                                unselectedIconColor = TextSecondary,
                                unselectedTextColor = TextSecondary
                            ),
                            modifier = Modifier.testTag("nav_tab_download")
                        )
                        NavigationBarItem(
                            selected = currentMainTab == 2,
                            onClick = { currentMainTab = 2 },
                            icon = {
                                Icon(
                                    imageVector = if (currentMainTab == 2) Icons.Filled.Movie else Icons.Outlined.Movie,
                                    contentDescription = strings.tabLibrary
                                )
                            },
                            label = { Text(strings.tabLibrary) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = VioletBright,
                                selectedTextColor = VioletBright,
                                indicatorColor = VioletSubtle,
                                unselectedIconColor = TextSecondary,
                                unselectedTextColor = TextSecondary
                            ),
                            modifier = Modifier.testTag("nav_tab_library")
                        )
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavigationRail) {
                    NavigationRail(containerColor = DarkSurface) {
                        NavigationRailItem(
                            selected = currentMainTab == 0,
                            onClick = { currentMainTab = 0 },
                            icon = {
                                Icon(
                                    if (currentMainTab == 0) Icons.Filled.AddCircle else Icons.Outlined.AddCircleOutline,
                                    contentDescription = strings.tabTask
                                )
                            },
                            label = { Text(strings.tabTask) },
                            colors = NavigationRailItemDefaults.colors(
                                selectedIconColor = VioletBright,
                                selectedTextColor = VioletBright,
                                indicatorColor = VioletSubtle
                            )
                        )
                        NavigationRailItem(
                            selected = currentMainTab == 1,
                            onClick = { currentMainTab = 1 },
                            icon = {
                                BadgedBox(
                                    badge = {
                                        if (activeTasks.isNotEmpty()) {
                                            Badge(containerColor = VioletBright) {
                                                Text("${activeTasks.size}", color = Color.Black)
                                            }
                                        }
                                    }
                                ) {
                                    Icon(
                                        if (currentMainTab == 1) Icons.Filled.Download else Icons.Outlined.Download,
                                        contentDescription = strings.tabDownload
                                    )
                                }
                            },
                            label = { Text(strings.tabDownload) },
                            colors = NavigationRailItemDefaults.colors(
                                selectedIconColor = VioletBright,
                                selectedTextColor = VioletBright,
                                indicatorColor = VioletSubtle
                            )
                        )
                        NavigationRailItem(
                            selected = currentMainTab == 2,
                            onClick = { currentMainTab = 2 },
                            icon = {
                                Icon(
                                    if (currentMainTab == 2) Icons.Filled.Movie else Icons.Outlined.Movie,
                                    contentDescription = strings.tabLibrary
                                )
                            },
                            label = { Text(strings.tabLibrary) },
                            colors = NavigationRailItemDefaults.colors(
                                selectedIconColor = VioletBright,
                                selectedTextColor = VioletBright,
                                indicatorColor = VioletSubtle
                            )
                        )
                    }
                }

                Box(modifier = Modifier.weight(1f)) {
                    when (currentMainTab) {
                        0 -> TaskScreen(
                            urlInput = urlInput,
                            customTitleInput = customTitleInput,
                            selectedSubTab = selectedTaskSubTab,
                            selectedOutputType = selectedOutputType,
                            settings = settings,
                            availableSpaceText = availableSpaceText,
                            onUrlChange = viewModel::setUrlInput,
                            onCustomTitleChange = viewModel::setCustomTitleInput,
                            onSubTabSelect = viewModel::setTaskSubTab,
                            onOutputTypeSelect = viewModel::setOutputType,
                            onOpenWebExtractor = { targetUrl ->
                                viewModel.clearDetectedStreams()
                                overlayRoute = OverlayRoute.WebBrowser(targetUrl)
                            },
                            onStartDirectDownload = {
                                ensureNotificationPermission()
                                viewModel.requestDirectLinkQualityPicker(urlInput, customTitleInput, selectedOutputType)
                            },
                            onChooseSaveFolder = { showSaveFolderDialog = true }
                        )

                        1 -> DownloadScreen(
                            tasks = activeTasks,
                            liveStats = liveDownloadStats,
                            onPauseTask = viewModel::pauseTask,
                            onResumeTask = { id ->
                                ensureNotificationPermission()
                                viewModel.resumeTask(id)
                            },
                            onCancelTask = viewModel::cancelTask,
                            onPauseAll = viewModel::pauseAll,
                            onResumeAll = {
                                ensureNotificationPermission()
                                viewModel.resumeAll()
                            }
                        )

                        2 -> LibraryScreen(
                            items = completedMedia,
                            settings = settings,
                            onRefresh = viewModel::refreshAvailableSpace,
                            onPlayMedia = { media ->
                                overlayRoute = OverlayRoute.Player(media)
                            },
                            onOpenExternal = viewModel::openMediaExternal,
                            onShareMedia = viewModel::shareMedia,
                            onDeleteMedia = viewModel::deleteCompletedMedia
                        )
                    }
                }
            }
        }
    }
        } // end OverlayRoute.None
        } // end when

        QualityPickerDialog(
            state = qualityPickerState,
            onSelectOption = viewModel::selectQualityOption,
            onSelectAudioOption = viewModel::selectAudioOption,
            onConfirmOption = { option, audioOption ->
                viewModel.confirmQualityDownload(option, audioOption)
                if (overlayRoute is OverlayRoute.WebBrowser && settings.autoCloseBrowserOnDetect) {
                    overlayRoute = OverlayRoute.None
                }
                if (overlayRoute == OverlayRoute.None || settings.autoCloseBrowserOnDetect) {
                    currentMainTab = 1
                }
            },
            onDismiss = viewModel::dismissQualityPicker
        )

        if (showQuickLanguageDialog) {
            LanguagePickerDialog(
                selectedLanguageCode = settings.languageCode,
                onSelectLanguage = viewModel::updateLanguage,
                onDismiss = { showQuickLanguageDialog = false }
            )
        }

        if (showSaveFolderDialog) {
            SaveFolderPickerDialog(
                settings = settings,
                onSelectInternalFolder = { option ->
                    viewModel.updateSaveFolder(option)
                    showSaveFolderDialog = false
                },
                onSelectCustomTreeUri = { uri ->
                    viewModel.updateCustomTreeUri(uri)
                    showSaveFolderDialog = false
                },
                onDismiss = { showSaveFolderDialog = false }
            )
        }
        } // end Box
    }
}
