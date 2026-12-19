package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.data.local.IgnoreRuleEntity
import com.example.data.settings.DownloaderSettings
import com.example.download.MediaStoreSaver
import com.example.ui.components.LanguagePickerDialog
import com.example.ui.i18n.AppLanguage
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.CoralCancel
import com.example.ui.theme.DarkBackground
import com.example.ui.theme.DarkOutline
import com.example.ui.theme.MintSection
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.VioletHeaderEnd
import com.example.ui.theme.VioletHeaderStart
import com.example.update.AppUpdateState
import kotlin.math.roundToInt

private const val SUPPORT_EMAIL = "vaseagirlean1992@gmail.com"

@Composable
fun SettingsScreen(
    settings: DownloaderSettings,
    ignoreRules: List<IgnoreRuleEntity>,
    updateState: AppUpdateState = AppUpdateState.Idle,
    onUpdateLanguage: (String) -> Unit,
    onUpdateSaveFolder: (String) -> Unit,
    onUpdateCustomTreeUri: (String?) -> Unit,
    onUpdateAutoClose: (Boolean) -> Unit,
    onUpdateMaxConnections: (Int) -> Unit,
    onUpdateSound: (Boolean) -> Unit,
    onUpdateVibrate: (Boolean) -> Unit,
    onUpdateAdBlocker: (Boolean) -> Unit,
    onToggleIgnoreRule: (IgnoreRuleEntity) -> Unit,
    onAddCustomIgnoreRule: (String) -> Unit,
    onDeleteCustomIgnoreRule: (Long) -> Unit,
    onCheckForUpdate: (String?) -> Unit = {},
    onSaveUpdateSource: (String) -> Unit = {},
    onResetUpdateState: () -> Unit = {},
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)

    val context = LocalContext.current
    val strings = LocalAppStrings.current
    var showLanguageDialog by remember { mutableStateOf(false) }
    var showFolderDialog by remember { mutableStateOf(false) }
    var showConnectionsDialog by remember { mutableStateOf(false) }
    var showPredefinedIgnoreDialog by remember { mutableStateOf(false) }
    var showCustomIgnoreDialog by remember { mutableStateOf(false) }
    var showUpdateDialog by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DarkBackground)
    ) {
        // Purple Top Bar matching Screenshot 4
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
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("settings_back_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = strings.back,
                        tint = Color.White
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = strings.settingsTitle,
                    style = MaterialTheme.typography.titleLarge,
                    color = Color.White
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.navigationBars),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 680.dp)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
            ) {
                // General / Language Section
                SectionHeader(strings.sectionGeneral)

                val activeLanguage = AppLanguage.fromCode(settings.languageCode)
                val activeLanguageSubtitle = if (activeLanguage == AppLanguage.SYSTEM) {
                    strings.systemDefaultLabel
                } else if (activeLanguage.nativeName != activeLanguage.englishName) {
                    "${activeLanguage.nativeName} (${activeLanguage.englishName})"
                } else {
                    activeLanguage.nativeName
                }
                SettingsClickItem(
                    title = strings.languageTitle,
                    subtitle = activeLanguageSubtitle,
                    onClick = { showLanguageDialog = true },
                    testTag = "settings_language"
                )

                HorizontalDivider(color = DarkOutline)

                // Download Section
                SectionHeader(strings.sectionDownload)

                val activeSaveBase = settings.customTreeUri?.let {
                    MediaStoreSaver.formatTreeUriDisplayName(context, it, strings.sdCardDefaultName)
                } ?: "${strings.storagePhoneLabel}: ${settings.saveFolderName}"
                val sdPermMissing = settings.customTreeUri != null &&
                    !MediaStoreSaver.hasPersistedTreePermission(context, settings.customTreeUri)
                val activeSaveSubtitle = if (sdPermMissing) {
                    "$activeSaveBase — ${strings.sdPermissionMissingHint}"
                } else {
                    activeSaveBase
                }

                SettingsClickItem(
                    title = strings.saveDirectory,
                    subtitle = activeSaveSubtitle,
                    onClick = { showFolderDialog = true },
                    testTag = "settings_save_directory"
                )

                SettingsSwitchItem(
                    title = strings.autoCloseTitle,
                    subtitle = strings.autoCloseSubtitle,
                    checked = settings.autoCloseBrowserOnDetect,
                    onCheckedChange = onUpdateAutoClose,
                    testTag = "settings_auto_close"
                )

                SettingsClickItem(
                    title = strings.maxConnectionsTitle,
                    subtitle = "${settings.maxConnections} (1–16)",
                    onClick = { showConnectionsDialog = true },
                    testTag = "settings_max_connections"
                )

                SettingsSwitchItem(
                    title = strings.soundNotifyTitle,
                    subtitle = strings.soundNotifySubtitle,
                    checked = settings.soundNotificationEnabled,
                    onCheckedChange = onUpdateSound,
                    testTag = "settings_sound_notify"
                )

                SettingsSwitchItem(
                    title = strings.vibrateNotifyTitle,
                    subtitle = strings.vibrateNotifySubtitle,
                    checked = settings.vibrateNotificationEnabled,
                    onCheckedChange = onUpdateVibrate,
                    testTag = "settings_vibrate_notify"
                )

                HorizontalDivider(color = DarkOutline)

                // Ignore URL list Section
                SectionHeader(strings.sectionIgnoreUrls)

                SettingsSwitchItem(
                    title = strings.adBlockerTitle,
                    subtitle = strings.adBlockerSubtitle,
                    checked = settings.adBlockerEnabled,
                    onCheckedChange = onUpdateAdBlocker,
                    testTag = "settings_ad_blocker"
                )

                SettingsClickItem(
                    title = strings.predefinedIgnoreTitle,
                    subtitle = "${ignoreRules.count { it.isPredefined && it.isEnabled }} ${strings.activeFiltersCountSuffix}",
                    onClick = { showPredefinedIgnoreDialog = true },
                    testTag = "settings_predefined_ignore"
                )

                SettingsClickItem(
                    title = strings.customIgnoreTitle,
                    subtitle = "${ignoreRules.count { !it.isPredefined }} ${strings.customPatternsCountSuffix}",
                    onClick = { showCustomIgnoreDialog = true },
                    testTag = "settings_custom_ignore"
                )

                HorizontalDivider(color = DarkOutline)

                // Contact us & System Section
                SectionHeader(strings.sectionSupport)

                SettingsClickItem(
                    title = strings.batteryOptTitle,
                    subtitle = strings.batteryOptSubtitle,
                    onClick = {
                        try {
                            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                        } catch (_: Exception) {
                        }
                    },
                    testTag = "settings_battery_optimization"
                )

                SettingsClickItem(
                    title = strings.appUpdatesTitle,
                    subtitle = "${strings.appVersionPrefix} ${BuildConfig.VERSION_NAME}",
                    onClick = {
                        showUpdateDialog = true
                        onCheckForUpdate(null)
                    },
                    testTag = "settings_check_updates"
                )

                SettingsClickItem(
                    title = strings.emailTitle,
                    subtitle = "${strings.emailSubtitle}\n$SUPPORT_EMAIL",
                    onClick = {
                        val subject = "Video Downloader v${BuildConfig.VERSION_NAME} - Feedback"
                        val body = "\n\n---\n" +
                            "App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n" +
                            "Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n" +
                            "Device: ${Build.MANUFACTURER} ${Build.MODEL}"
                        val mailtoUri = Uri.parse(
                            "mailto:${Uri.encode(SUPPORT_EMAIL)}" +
                                "?subject=${Uri.encode(subject)}" +
                                "&body=${Uri.encode(body)}"
                        )
                        val intent = Intent(Intent.ACTION_SENDTO, mailtoUri).apply {
                            putExtra(Intent.EXTRA_EMAIL, arrayOf(SUPPORT_EMAIL))
                            putExtra(Intent.EXTRA_SUBJECT, subject)
                            putExtra(Intent.EXTRA_TEXT, body)
                        }
                        try {
                            context.startActivity(Intent.createChooser(intent, strings.emailTitle))
                        } catch (_: Exception) {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("email", SUPPORT_EMAIL))
                            Toast.makeText(context, SUPPORT_EMAIL, Toast.LENGTH_LONG).show()
                        }
                    },
                    testTag = "settings_email"
                )
            }
        }
    }

    if (showLanguageDialog) {
        LanguagePickerDialog(
            selectedLanguageCode = settings.languageCode,
            onSelectLanguage = onUpdateLanguage,
            onDismiss = { showLanguageDialog = false }
        )
    }

    if (showFolderDialog) {
        SaveFolderPickerDialog(
            settings = settings,
            onSelectInternalFolder = { option ->
                onUpdateSaveFolder(option)
                showFolderDialog = false
            },
            onSelectCustomTreeUri = { uri ->
                onUpdateCustomTreeUri(uri)
                showFolderDialog = false
            },
            onDismiss = { showFolderDialog = false }
        )
    }

    if (showConnectionsDialog) {
        var sliderVal by remember(settings.maxConnections) {
            mutableFloatStateOf(settings.maxConnections.toFloat())
        }
        AlertDialog(
            onDismissRequest = { showConnectionsDialog = false },
            title = { Text(strings.maxConnectionsTitle) },
            text = {
                Column {
                    Text("${sliderVal.roundToInt()}")
                    Spacer(Modifier.height(10.dp))
                    Slider(
                        value = sliderVal,
                        onValueChange = { sliderVal = it },
                        valueRange = 1f..16f,
                        steps = 14
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onUpdateMaxConnections(sliderVal.roundToInt())
                        showConnectionsDialog = false
                    }
                ) {
                    Text(strings.save)
                }
            },
            dismissButton = {
                TextButton(onClick = { showConnectionsDialog = false }) { Text(strings.cancel) }
            }
        )
    }

    if (showPredefinedIgnoreDialog) {
        val predefined = ignoreRules.filter { it.isPredefined }
        AlertDialog(
            onDismissRequest = { showPredefinedIgnoreDialog = false },
            title = { Text(strings.predefinedIgnoreTitle) },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                    items(predefined, key = { it.id }) { rule ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onToggleIgnoreRule(rule) }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = rule.pattern,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(
                                checked = rule.isEnabled,
                                onCheckedChange = { onToggleIgnoreRule(rule) }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showPredefinedIgnoreDialog = false }) { Text(strings.done) }
            }
        )
    }

    if (showCustomIgnoreDialog) {
        val custom = ignoreRules.filter { !it.isPredefined }
        var newPattern by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCustomIgnoreDialog = false },
            title = { Text(strings.customIgnoreTitle) },
            text = {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = newPattern,
                            onValueChange = { newPattern = it },
                            placeholder = { Text(strings.customPatternHint) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = {
                                if (newPattern.isNotBlank()) {
                                    onAddCustomIgnoreRule(newPattern)
                                    newPattern = ""
                                }
                            }
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = strings.addPattern)
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    if (custom.isEmpty()) {
                        Text(strings.noCustomPatterns, color = TextSecondary)
                    } else {
                        LazyColumn(modifier = Modifier.heightIn(max = 220.dp)) {
                            items(custom, key = { it.id }) { rule ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(rule.pattern, modifier = Modifier.weight(1f))
                                    IconButton(onClick = { onDeleteCustomIgnoreRule(rule.id) }) {
                                        Icon(Icons.Filled.Delete, contentDescription = strings.deleteRule)
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showCustomIgnoreDialog = false }) { Text(strings.done) }
            }
        )
    }

    if (showUpdateDialog) {
        AlertDialog(
            onDismissRequest = {
                showUpdateDialog = false
                onResetUpdateState()
            },
            title = { Text(strings.appUpdatesTitle) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "${strings.appVersionPrefix}: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    when (val st = updateState) {
                        is AppUpdateState.Idle -> Unit
                        is AppUpdateState.NoSourceConfigured -> Text(
                            text = strings.updateSourceNotConfigured,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                        is AppUpdateState.Checking -> Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.height(18.dp).width(18.dp))
                            Text(strings.updateChecking, style = MaterialTheme.typography.bodySmall)
                        }
                        is AppUpdateState.UpToDate -> Text(
                            text = "${strings.updateUpToDate} (${st.latestVersion})",
                            style = MaterialTheme.typography.bodySmall,
                            color = MintSection,
                            fontWeight = FontWeight.Medium
                        )
                        is AppUpdateState.UpdateAvailable -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "${strings.updateAvailableTitle}: ${st.latestVersion}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MintSection,
                                fontWeight = FontWeight.SemiBold
                            )
                            if (st.releaseNotes.isNotBlank()) {
                                Text(
                                    text = st.releaseNotes,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextSecondary
                                )
                            }
                        }
                        is AppUpdateState.Error -> {
                            val errMsg = when (st.kind) {
                                AppUpdateState.ErrorKind.INVALID_SOURCE -> strings.updateErrInvalidSource
                                AppUpdateState.ErrorKind.NO_RELEASE_FOUND -> strings.updateErrNoRelease
                                AppUpdateState.ErrorKind.NETWORK ->
                                    if (st.detail.isNotBlank()) "${strings.updateErrNetwork} (${st.detail})"
                                    else strings.updateErrNetwork
                                AppUpdateState.ErrorKind.PARSE -> strings.updateErrParse
                            }
                            Text(
                                text = errMsg,
                                style = MaterialTheme.typography.bodySmall,
                                color = CoralCancel
                            )
                        }
                    }
                }
            },
            confirmButton = {
                val avail = updateState as? AppUpdateState.UpdateAvailable
                if (avail != null) {
                    TextButton(
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(avail.downloadPageUrl)))
                            }
                        },
                        modifier = Modifier.testTag("open_update_download_button")
                    ) {
                        Text(strings.updateOpenDownloadPage)
                    }
                } else {
                    TextButton(
                        onClick = { onCheckForUpdate(null) },
                        enabled = updateState !is AppUpdateState.Checking,
                        modifier = Modifier.testTag("check_updates_now_button")
                    ) {
                        Text(strings.checkUpdatesAction)
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showUpdateDialog = false
                        onResetUpdateState()
                    }
                ) {
                    Text(strings.close)
                }
            }
        )
    }
}

@Composable
fun SaveFolderPickerDialog(
    settings: DownloaderSettings,
    onSelectInternalFolder: (String) -> Unit,
    onSelectCustomTreeUri: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val strings = LocalAppStrings.current
    val folderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            try {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                context.contentResolver.takePersistableUriPermission(treeUri, flags)
            } catch (_: Exception) {
            }
            onSelectCustomTreeUri(treeUri.toString())
        }
    }
    val customDisplayName = settings.customTreeUri?.let {
        MediaStoreSaver.formatTreeUriDisplayName(context, it, strings.sdCardDefaultName)
    }
    val options = listOf("Movies", "Download", "VideoDownloader")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(strings.saveDirectory) },
        text = {
            Column {
                options.forEach { option ->
                    val isSelected = settings.customTreeUri == null && settings.saveFolderName == option
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectInternalFolder(option) }
                            .padding(vertical = 8.dp)
                            .testTag("folder_option_${option.lowercase()}"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = isSelected,
                            onClick = { onSelectInternalFolder(option) }
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(option)
                    }
                }
                HorizontalDivider(
                    color = DarkOutline,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { folderLauncher.launch(null) }
                        .padding(vertical = 8.dp)
                        .testTag("folder_option_sd_card"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(
                        selected = settings.customTreeUri != null,
                        onClick = { folderLauncher.launch(null) }
                    )
                    Spacer(Modifier.width(8.dp))
                    Icon(
                        imageVector = Icons.Filled.SdStorage,
                        contentDescription = null,
                        tint = MintSection
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = strings.chooseCustomFolderSd,
                            fontWeight = FontWeight.Medium
                        )
                        if (!customDisplayName.isNullOrBlank()) {
                            Text(
                                text = customDisplayName,
                                style = MaterialTheme.typography.bodySmall,
                                color = MintSection
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(strings.close) }
        }
    )
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        color = MintSection,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 8.dp)
    )
}

@Composable
private fun SettingsClickItem(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    testTag: String
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp)
            .testTag(testTag)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary
        )
    }
}

@Composable
private fun SettingsSwitchItem(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onBackground
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = MintSection,
                checkedTrackColor = MintSection.copy(alpha = 0.45f)
            )
        )
    }
}
