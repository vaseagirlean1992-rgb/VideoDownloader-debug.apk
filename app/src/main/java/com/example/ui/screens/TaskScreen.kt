package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayCircleOutline
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.data.local.MediaOutputType
import com.example.data.settings.DownloaderSettings
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.CyanAccent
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
    val url: String,
    val outputType: MediaOutputType
)

private val VIDEO_SITES = listOf(
    QuickSitePreset("Kinopoisk", "https://hd.kinopoisk.ru", MediaOutputType.VIDEO),
    QuickSitePreset("Ivi.ru", "https://www.ivi.ru", MediaOutputType.VIDEO),
    QuickSitePreset("Megogo", "https://megogo.net", MediaOutputType.VIDEO),
    QuickSitePreset("Wink", "https://wink.ru", MediaOutputType.VIDEO),
    QuickSitePreset("Okko", "https://okko.tv", MediaOutputType.VIDEO),
    QuickSitePreset("Netflix", "https://www.netflix.com", MediaOutputType.VIDEO)
)

private val AUDIO_SITES = listOf(
    QuickSitePreset("OK.ru", "https://m.ok.ru/music", MediaOutputType.AUDIO),
    QuickSitePreset("VK.ru", "https://m.vk.ru/audio", MediaOutputType.AUDIO),
    QuickSitePreset("Yandex Music", "https://music.yandex.ru", MediaOutputType.AUDIO),
    QuickSitePreset("YouTube Music", "https://music.youtube.com", MediaOutputType.AUDIO),
    QuickSitePreset("YouTube", "https://m.youtube.com", MediaOutputType.AUDIO),
    QuickSitePreset("Spotify", "https://open.spotify.com", MediaOutputType.AUDIO),
    QuickSitePreset("Apple Music", "https://music.apple.com", MediaOutputType.AUDIO),
    QuickSitePreset("Deezer", "https://www.deezer.com", MediaOutputType.AUDIO),
    QuickSitePreset("SoundCloud", "https://m.soundcloud.com", MediaOutputType.AUDIO),
    QuickSitePreset("Bandcamp", "https://bandcamp.com", MediaOutputType.AUDIO),
    QuickSitePreset("Audiomack", "https://audiomack.com", MediaOutputType.AUDIO),
    QuickSitePreset("Mixcloud", "https://www.mixcloud.com", MediaOutputType.AUDIO),
    QuickSitePreset("Shazam", "https://www.shazam.com", MediaOutputType.AUDIO),
    QuickSitePreset("Jamendo", "https://www.jamendo.com", MediaOutputType.AUDIO)
)

@OptIn(ExperimentalLayoutApi::class)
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
    modifier: Modifier = Modifier
) {
    val clipboard = LocalClipboardManager.current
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
                // Format mode selector: Video MP4 vs Audio MP3/M4A
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FilterChip(
                        selected = selectedOutputType == MediaOutputType.VIDEO,
                        onClick = { onOutputTypeSelect(MediaOutputType.VIDEO) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("mode_video_mp4"),
                        label = { Text(strings.formatVideoMp4) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Filled.VideoFile,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = VioletPrimary.copy(alpha = 0.25f),
                            selectedLabelColor = VioletBright,
                            selectedLeadingIconColor = VioletBright
                        )
                    )
                    FilterChip(
                        selected = selectedOutputType == MediaOutputType.AUDIO,
                        onClick = { onOutputTypeSelect(MediaOutputType.AUDIO) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("mode_audio_mp3"),
                        label = { Text(strings.formatAudioMp3) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Filled.AudioFile,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MintSection.copy(alpha = 0.22f),
                            selectedLabelColor = MintSection,
                            selectedLeadingIconColor = MintSection
                        )
                    )
                }

                Spacer(Modifier.height(16.dp))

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
                                "https://hd.kinopoisk.ru/..."
                            } else {
                                "https://.../playlist.m3u8 or .mp4 / .mp3"
                            },
                            color = TextMuted
                        )
                    },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                        fontFamily = com.example.ui.theme.JetBrainsMono
                    ),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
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
                        Row {
                            if (urlInput.isNotEmpty()) {
                                IconButton(
                                    onClick = { onUrlChange("") },
                                    modifier = Modifier.testTag("clear_url_button")
                                ) {
                                    Icon(Icons.Filled.Clear, contentDescription = "Clear URL")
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
                                    Icon(Icons.Filled.ContentPaste, contentDescription = "Paste URL")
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

                Spacer(Modifier.height(20.dp))

                // Primary Action Button centered like Screenshot 1
                Button(
                    onClick = {
                        if (selectedSubTab == 0) {
                            onOpenWebExtractor(urlInput)
                        } else {
                            onStartDirectDownload()
                        }
                    },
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
                        imageVector = if (selectedSubTab == 0) Icons.Filled.Language else Icons.Filled.Download,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (selectedSubTab == 0) {
                            strings.btnOpenExtract
                        } else {
                            strings.btnStartDownload
                        },
                        style = MaterialTheme.typography.labelLarge
                    )
                }

                Spacer(Modifier.height(28.dp))

                // Quick-Launch Site Presets (Video MP4 & Audio MP3 platforms)
                Text(
                    text = strings.videoPlatformsTitle,
                    style = MaterialTheme.typography.titleSmall,
                    color = TextSecondary
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    VIDEO_SITES.forEach { site ->
                        AssistChip(
                            onClick = {
                                onOutputTypeSelect(site.outputType)
                                onUrlChange(site.url)
                                onSubTabSelect(0)
                                onOpenWebExtractor(site.url)
                            },
                            label = { Text(site.label) },
                            leadingIcon = {
                                Icon(
                                    Icons.Filled.PlayCircleOutline,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = VioletBright
                                )
                            },
                            colors = AssistChipDefaults.assistChipColors(
                                containerColor = DarkSurfaceElevated,
                                labelColor = MaterialTheme.colorScheme.onSurface
                            ),
                            modifier = Modifier.testTag("preset_${site.label.lowercase()}")
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))

                Text(
                    text = strings.audioPlatformsTitle,
                    style = MaterialTheme.typography.titleSmall,
                    color = TextSecondary
                )
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AUDIO_SITES.forEach { site ->
                        AssistChip(
                            onClick = {
                                onOutputTypeSelect(site.outputType)
                                onUrlChange(site.url)
                                onSubTabSelect(0)
                                onOpenWebExtractor(site.url)
                            },
                            label = { Text(site.label) },
                            leadingIcon = {
                                Icon(
                                    Icons.Filled.MusicNote,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = CyanAccent
                                )
                            },
                            colors = AssistChipDefaults.assistChipColors(
                                containerColor = DarkSurfaceElevated,
                                labelColor = MaterialTheme.colorScheme.onSurface
                            ),
                            modifier = Modifier.testTag("preset_${site.label.lowercase()}")
                        )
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
                    val activeFolder = if (selectedOutputType == MediaOutputType.AUDIO) {
                        "${settings.audioFolderName}/VideoDownloader"
                    } else {
                        "${settings.saveFolderName}/VideoDownloader"
                    }
                    Text(
                        text = "${strings.saveToLabel} $activeFolder",
                        color = TextSecondary,
                        style = MaterialTheme.typography.bodySmall
                    )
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
                        "1. Press Play inside the In-App Browser: Many websites only load the .m3u8, .mp4, or .mp3 stream URL after you tap Play on the video or track.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "2. DRM-Protected Streaming Services: Paid platforms such as Netflix, Kinopoisk HD, Ivi, Okko, Wink, Megogo, and Spotify often encrypt streams with Widevine/CENC DRM. DRM-protected streams cannot be decrypted or saved offline, while non-DRM trailers, open streams, podcasts, and direct links download normally.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "3. Expired Token Links: If an .m3u8 link expired, re-open the webpage in the browser extractor to capture a fresh stream link.",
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
