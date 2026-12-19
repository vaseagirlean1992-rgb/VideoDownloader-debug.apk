package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import com.example.download.MediaStoreSaver
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.local.MediaOutputType
import com.example.data.settings.DownloaderSettings
import com.example.ui.components.PlatformBrand
import com.example.ui.components.PlatformLogoBadge
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.DarkOutline
import com.example.ui.theme.DarkSurface
import com.example.ui.theme.DarkSurfaceElevated
import com.example.ui.theme.MintSection
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.VioletBright
import com.example.ui.theme.VioletPrimary

data class QuickSitePreset(
    val label: String,
    val subtitle: String,
    val url: String,
    val outputType: MediaOutputType,
    val brand: PlatformBrand
)

private val VIDEO_SITES = listOf(
    QuickSitePreset("Kinopoisk", "hd.kinopoisk.ru", "https://hd.kinopoisk.ru", MediaOutputType.VIDEO, PlatformBrand.KINOPOISK),
    QuickSitePreset("Ivi.ru", "ivi.ru", "https://www.ivi.ru", MediaOutputType.VIDEO, PlatformBrand.IVI),
    QuickSitePreset("Megogo", "megogo.net", "https://megogo.net", MediaOutputType.VIDEO, PlatformBrand.MEGOGO),
    QuickSitePreset("Rutube", "rutube.ru", "https://rutube.ru", MediaOutputType.VIDEO, PlatformBrand.RUTUBE),
    QuickSitePreset("VK Video", "vkvideo.ru", "https://m.vkvideo.ru", MediaOutputType.VIDEO, PlatformBrand.VK_VIDEO),
    QuickSitePreset("viju", "viju.ru", "https://viju.ru", MediaOutputType.VIDEO, PlatformBrand.VIJU),
    QuickSitePreset("Tvigle", "tvigle.ru", "https://www.tvigle.ru", MediaOutputType.VIDEO, PlatformBrand.TVIGLE),
    QuickSitePreset("OK Video", "ok.ru/video", "https://m.ok.ru/video", MediaOutputType.VIDEO, PlatformBrand.OK_VIDEO)
)

@Composable
fun TaskScreen(
    urlInput: String,
    customTitleInput: String,
    selectedSubTab: Int,
    selectedOutputType: MediaOutputType,
    settings: DownloaderSettings,
    availableSpaceText: String,
    onUrlChange: (String) -> Unit,
    onCustomTitleChange: (String) -> Unit,
    onSubTabSelect: (Int) -> Unit,
    onOutputTypeSelect: (MediaOutputType) -> Unit,
    onOpenWebExtractor: (String) -> Unit,
    onStartDirectDownload: () -> Unit,
    onChooseSaveFolder: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val strings = LocalAppStrings.current
    var showHelpDialog by remember { mutableStateOf(false) }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 640.dp)
                .fillMaxSize()
        ) {
            // Sub-tabs matching Screenshot 1 (Webpage URL | Stream / Link)
            TabRow(
                selectedTabIndex = selectedSubTab,
                containerColor = DarkSurface,
                contentColor = VioletBright,
                indicator = { tabPositions ->
                    TabRowDefaults.SecondaryIndicator(
                        modifier = Modifier.tabIndicatorOffset(tabPositions[selectedSubTab]),
                        color = VioletBright,
                        height = 2.5.dp
                    )
                },
                divider = { HorizontalDivider(color = DarkOutline) }
            ) {
                Tab(
                    selected = selectedSubTab == 0,
                    onClick = { onSubTabSelect(0) },
                    modifier = Modifier.testTag("subtab_webpage_url"),
                    text = {
                        Text(
                            text = strings.subtabWebpage,
                            fontWeight = if (selectedSubTab == 0) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selectedSubTab == 0) VioletBright else TextSecondary
                        )
                    }
                )
                Tab(
                    selected = selectedSubTab == 1,
                    onClick = { onSubTabSelect(1) },
                    modifier = Modifier.testTag("subtab_stream_link"),
                    text = {
                        Text(
                            text = strings.subtabStreamLink,
                            fontWeight = if (selectedSubTab == 1) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selectedSubTab == 1) VioletBright else TextSecondary
                        )
                    }
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 20.dp)
            ) {
                // Main URL input field
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = onUrlChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("url_input_field"),
                    singleLine = true,
                    placeholder = {
                        Text(
                            text = if (selectedSubTab == 0) {
                                strings.webpageOrSearchHint
                            } else {
                                strings.directUrlPlaceholder
                            },
                            color = TextMuted
                        )
                    },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                        fontFamily = com.example.ui.theme.JetBrainsMono
                    ),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (selectedSubTab == 0) KeyboardType.Text else KeyboardType.Uri,
                        imeAction = ImeAction.Go
                    ),
                    keyboardActions = KeyboardActions(
                        onGo = {
                            if (urlInput.isNotBlank()) {
                                if (selectedSubTab == 0) onOpenWebExtractor(urlInput)
                                else onStartDirectDownload()
                            }
                        }
                    ),
                    trailingIcon = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(end = 4.dp)
                        ) {
                            if (urlInput.isNotEmpty()) {
                                IconButton(
                                    onClick = { onUrlChange("") },
                                    modifier = Modifier.testTag("clear_url_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Clear,
                                        contentDescription = strings.clearUrl,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            } else {
                                IconButton(
                                    onClick = {
                                        clipboard.getText()?.text?.let { pasted ->
                                            onUrlChange(pasted.trim())
                                        }
                                    },
                                    modifier = Modifier.testTag("paste_url_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.ContentPaste,
                                        contentDescription = strings.pasteUrl,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            if (selectedSubTab == 0) {
                                IconButton(
                                    onClick = { onOpenWebExtractor(urlInput) },
                                    enabled = urlInput.isNotBlank(),
                                    modifier = Modifier.testTag("primary_action_button")
                                ) {
                                    Surface(
                                        modifier = Modifier.size(38.dp),
                                        shape = RoundedCornerShape(9.dp),
                                        color = if (urlInput.isNotBlank()) {
                                            VioletPrimary
                                        } else {
                                            DarkOutline.copy(alpha = 0.55f)
                                        }
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = Icons.Filled.Search,
                                                contentDescription = strings.btnOpenExtract,
                                                tint = if (urlInput.isNotBlank()) {
                                                    MaterialTheme.colorScheme.onPrimary
                                                } else {
                                                    TextMuted
                                                },
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = VioletBright,
                        unfocusedBorderColor = DarkOutline,
                        focusedContainerColor = DarkSurfaceElevated,
                        unfocusedContainerColor = DarkSurfaceElevated
                    ),
                    shape = RoundedCornerShape(10.dp)
                )

                if (selectedSubTab == 1) {
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = customTitleInput,
                        onValueChange = onCustomTitleChange,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("custom_title_field"),
                        singleLine = true,
                        placeholder = {
                            Text(strings.filenameHint, color = TextMuted)
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = VioletBright,
                            unfocusedBorderColor = DarkOutline,
                            focusedContainerColor = DarkSurfaceElevated,
                            unfocusedContainerColor = DarkSurfaceElevated
                        ),
                        shape = RoundedCornerShape(10.dp)
                    )
                }

                if (selectedSubTab == 1) {
                    Spacer(Modifier.height(20.dp))

                    // Primary Action Button for direct stream download
                    Button(
                        onClick = { onStartDirectDownload() },
                        enabled = urlInput.isNotBlank(),
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .height(48.dp)
                            .testTag("primary_action_button"),
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = VioletPrimary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Download,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = strings.btnStartDownload,
                            style = MaterialTheme.typography.labelLarge
                        )
                    }

                    Spacer(Modifier.height(28.dp))
                } else {
                    Spacer(Modifier.height(24.dp))
                }

                // Quick-Launch Video Site Presets (MP4)
                Text(
                    text = strings.videoPlatformsTitle,
                    style = MaterialTheme.typography.titleSmall,
                    color = TextSecondary
                )
                Spacer(Modifier.height(12.dp))
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    val columns = if (maxWidth >= 520.dp) 3 else 2
                    val rows = VIDEO_SITES.chunked(columns)
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        rows.forEach { rowSites ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                rowSites.forEach { site ->
                                    Surface(
                                        onClick = {
                                            onOutputTypeSelect(MediaOutputType.VIDEO)
                                            onUrlChange(site.url)
                                            onSubTabSelect(0)
                                            onOpenWebExtractor(site.url)
                                        },
                                        shape = RoundedCornerShape(14.dp),
                                        color = DarkSurfaceElevated,
                                        border = BorderStroke(1.dp, DarkOutline.copy(alpha = 0.7f)),
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 58.dp)
                                            .testTag("preset_${site.label.lowercase().replace(' ', '_')}")
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 10.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            PlatformLogoBadge(brand = site.brand)
                                            Spacer(Modifier.width(10.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = site.label,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = site.subtitle,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = TextMuted,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                }
                                repeat(columns - rowSites.size) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }

            // Bottom status footer matching Screenshot 1
            Surface(
                color = DarkSurface.copy(alpha = 0.7f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clickable { showHelpDialog = true }
                            .padding(vertical = 4.dp)
                            .testTag("why_failed_help_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.HelpOutline,
                            contentDescription = strings.whyDownloadFailed,
                            tint = VioletBright,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = strings.whyDownloadFailed,
                            color = VioletBright,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    val customSdFolder = settings.customTreeUri?.let {
                        MediaStoreSaver.formatTreeUriDisplayName(context, it, strings.sdCardDefaultName)
                    }
                    val activeFolder = customSdFolder ?: "${settings.saveFolderName}/VideoDownloader"
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onChooseSaveFolder)
                            .padding(vertical = 4.dp)
                            .testTag("task_save_location_row")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SdStorage,
                            contentDescription = strings.saveDirectory,
                            tint = if (customSdFolder != null) MintSection else TextSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "${strings.saveToLabel} $activeFolder",
                            color = if (customSdFolder != null) MintSection else TextSecondary,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = strings.changeFolderShort,
                            color = VioletBright,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    val sdPermMissing = settings.customTreeUri != null &&
                        !MediaStoreSaver.hasPersistedTreePermission(context, settings.customTreeUri)
                    if (sdPermMissing) {
                        Text(
                            text = strings.sdPermissionMissingHint,
                            color = com.example.ui.theme.CoralCancel,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Text(
                        text = "${strings.availableSpaceLabel} $availableSpaceText",
                        color = TextSecondary,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }

    if (showHelpDialog) {
        AlertDialog(
            onDismissRequest = { showHelpDialog = false },
            title = { Text(strings.whyDownloadFailed) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        strings.helpStep1,
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        strings.helpStep2,
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        strings.helpStep3,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showHelpDialog = false }) {
                    Text(strings.gotIt)
                }
            }
        )
    }
}
