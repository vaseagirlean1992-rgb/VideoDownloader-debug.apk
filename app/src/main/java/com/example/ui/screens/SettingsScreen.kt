package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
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
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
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
import com.example.data.local.IgnoreRuleEntity
import com.example.data.settings.DownloaderSettings
import com.example.ui.i18n.AppLanguage
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.DarkBackground
import com.example.ui.theme.DarkOutline
import com.example.ui.theme.MintSection
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.VioletHeaderEnd
import com.example.ui.theme.VioletHeaderStart
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    settings: DownloaderSettings,
    ignoreRules: List<IgnoreRuleEntity>,
    onUpdateLanguage: (String) -> Unit,
    onUpdateSaveFolder: (String) -> Unit,
    onUpdateAutoClose: (Boolean) -> Unit,
    onUpdateMaxConnections: (Int) -> Unit,
    onUpdateSound: (Boolean) -> Unit,
    onUpdateVibrate: (Boolean) -> Unit,
    onToggleIgnoreRule: (IgnoreRuleEntity) -> Unit,
    onAddCustomIgnoreRule: (String) -> Unit,
    onDeleteCustomIgnoreRule: (Long) -> Unit,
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
                        contentDescription = "Back",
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
                SettingsClickItem(
                    title = strings.languageTitle,
                    subtitle = "${activeLanguage.nativeName} (${activeLanguage.englishName})",
                    onClick = { showLanguageDialog = true },
                    testTag = "settings_language"
                )

                HorizontalDivider(color = DarkOutline)

                // Download Section
                SectionHeader(strings.sectionDownload)

                SettingsClickItem(
                    title = strings.saveDirectory,
                    subtitle = settings.saveFolderName,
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

                SettingsClickItem(
                    title = strings.predefinedIgnoreTitle,
                    subtitle = "${ignoreRules.count { it.isPredefined && it.isEnabled }} active filters",
                    onClick = { showPredefinedIgnoreDialog = true },
                    testTag = "settings_predefined_ignore"
                )

                SettingsClickItem(
                    title = strings.customIgnoreTitle,
                    subtitle = "${ignoreRules.count { !it.isPredefined }} custom patterns",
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
                    title = strings.emailTitle,
                    subtitle = strings.emailSubtitle,
                    onClick = {
                        try {
                            val intent = Intent(Intent.ACTION_SENDTO).apply {
                                data = Uri.parse("mailto:")
                                putExtra(Intent.EXTRA_SUBJECT, "Video Downloader Feedback")
                            }
                            context.startActivity(intent)
                        } catch (_: Exception) {
                        }
                    },
                    testTag = "settings_email"
                )
            }
        }
    }

    if (showLanguageDialog) {
        var searchQuery by remember { mutableStateOf("") }
        val filteredLanguages = remember(searchQuery) {
            if (searchQuery.isBlank()) {
                AppLanguage.entries
            } else {
                AppLanguage.entries.filter {
                    it.nativeName.contains(searchQuery, ignoreCase = true) ||
                        it.englishName.contains(searchQuery, ignoreCase = true) ||
                        it.code.contains(searchQuery, ignoreCase = true)
                }
            }
        }
        AlertDialog(
            onDismissRequest = { showLanguageDialog = false },
            icon = { Icon(Icons.Filled.Language, contentDescription = null, tint = MintSection) },
            title = { Text(strings.selectLanguage) },
            text = {
                Column {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text(strings.searchLanguageHint) },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("language_search_input")
                    )
                    Spacer(Modifier.height(10.dp))
                    LazyColumn(modifier = Modifier.heightIn(max = 340.dp)) {
                        items(filteredLanguages, key = { it.code }) { lang ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onUpdateLanguage(lang.code)
                                        showLanguageDialog = false
                                    }
                                    .padding(vertical = 8.dp)
                                    .testTag("language_option_${lang.code}"),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = settings.languageCode == lang.code,
                                    onClick = {
                                        onUpdateLanguage(lang.code)
                                        showLanguageDialog = false
                                    }
                                )
                                Spacer(Modifier.width(8.dp))
                                Column {
                                    Text(
                                        text = lang.nativeName,
                                        style = MaterialTheme.typography.bodyLarge
                                    )
                                    if (lang.nativeName != lang.englishName) {
                                        Text(
                                            text = lang.englishName,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = TextSecondary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showLanguageDialog = false }) {
                    Text(strings.close)
                }
            }
        )
    }

    if (showFolderDialog) {
        val options = listOf("Movies", "Download", "VideoDownloader")
        AlertDialog(
            onDismissRequest = { showFolderDialog = false },
            title = { Text(strings.saveDirectory) },
            text = {
                Column {
                    options.forEach { option ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onUpdateSaveFolder(option)
                                    showFolderDialog = false
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = settings.saveFolderName == option,
                                onClick = {
                                    onUpdateSaveFolder(option)
                                    showFolderDialog = false
                                }
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(option)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showFolderDialog = false }) { Text(strings.close) }
            }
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
                            placeholder = { Text("e.g. adserver.com") },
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
                            Icon(Icons.Filled.Add, contentDescription = "Add pattern")
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    if (custom.isEmpty()) {
                        Text("No custom patterns added yet.", color = TextSecondary)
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
                                        Icon(Icons.Filled.Delete, contentDescription = "Delete rule")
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
