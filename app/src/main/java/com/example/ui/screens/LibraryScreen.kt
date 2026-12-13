package com.example.ui.screens

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.local.DownloadTaskEntity
import com.example.data.local.MediaOutputType
import com.example.data.settings.DownloaderSettings
import com.example.download.MediaStoreSaver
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun LibraryScreen(
    items: List<DownloadTaskEntity>,
    settings: DownloaderSettings,
    onRefresh: () -> Unit,
    onPlayMedia: (DownloadTaskEntity) -> Unit,
    onOpenExternal: (DownloadTaskEntity) -> Unit = {},
    onShareMedia: (DownloadTaskEntity) -> Unit,
    onDeleteMedia: (DownloadTaskEntity) -> Unit,
    modifier: Modifier = Modifier
) {
    val strings = LocalAppStrings.current
    var selectedFilter by remember { mutableIntStateOf(0) } // 0 = All, 1 = Movies (MP4), 2 = Music (MP3/M4A)

    val filtered = remember(items, selectedFilter) {
        when (selectedFilter) {
            1 -> items.filter { it.outputType == MediaOutputType.VIDEO.name }
            2 -> items.filter { it.outputType == MediaOutputType.AUDIO.name }
            else -> items
        }
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 720.dp)
                .fillMaxSize()
        ) {
            // Folder header + Refresh button matching Screenshot 3
            Surface(
                color = DarkSurface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val libContext = androidx.compose.ui.platform.LocalContext.current
                    val customSdFolder = settings.customTreeUri?.let {
                        MediaStoreSaver.formatTreeUriDisplayName(libContext, it, strings.sdCardDefaultName)
                    }
                    val folderHeader = customSdFolder ?: "${settings.saveFolderName}/"
                    Text(
                        text = folderHeader,
                        style = MaterialTheme.typography.titleSmall,
                        color = TextSecondary,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = onRefresh,
                        modifier = Modifier.testTag("library_refresh_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = strings.refreshLibrary,
                            tint = TextSecondary
                        )
                    }
                }
            }

            // Filter Chips: All / Video MP4
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = selectedFilter == 0,
                    onClick = { selectedFilter = 0 },
                    label = { Text("${strings.allFilter} (${items.size})") }
                )
                FilterChip(
                    selected = selectedFilter == 1,
                    onClick = { selectedFilter = 1 },
                    label = { Text(strings.formatVideoMp4) },
                    leadingIcon = {
                        Icon(Icons.Filled.Movie, null, modifier = Modifier.size(16.dp))
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = VioletPrimary.copy(alpha = 0.25f),
                        selectedLabelColor = VioletBright
                    )
                )
            }

            HorizontalDivider(color = DarkOutline.copy(alpha = 0.5f))

            if (filtered.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Filled.Movie,
                            contentDescription = null,
                            tint = TextMuted,
                            modifier = Modifier.size(56.dp)
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = strings.noLibraryFiles,
                            style = MaterialTheme.typography.titleMedium,
                            color = TextSecondary
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = strings.noLibraryFilesDesc,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextMuted
                        )
                    }
                }
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(filtered, key = { it.id }) { item ->
                        LibraryMediaRow(
                            item = item,
                            onPlay = { onPlayMedia(item) },
                            onOpenExternal = { onOpenExternal(item) },
                            onShare = { onShareMedia(item) },
                            onDelete = { onDeleteMedia(item) }
                        )
                        HorizontalDivider(color = DarkOutline.copy(alpha = 0.45f))
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryMediaRow(
    item: DownloadTaskEntity,
    onPlay: () -> Unit,
    onOpenExternal: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    val strings = LocalAppStrings.current
    val isAudio = item.outputType == MediaOutputType.AUDIO.name
    val context = androidx.compose.ui.platform.LocalContext.current
    var thumbnail by remember(item.localFilePath, item.mediaStoreUri) { mutableStateOf<Bitmap?>(null) }
    var menuExpanded by remember { mutableStateOf(false) }

    LaunchedEffect(item.localFilePath, item.mediaStoreUri, isAudio) {
        if (!isAudio && (!item.localFilePath.isNullOrBlank() || !item.mediaStoreUri.isNullOrBlank())) {
            thumbnail = withContext(Dispatchers.IO) {
                val retriever = MediaMetadataRetriever()
                try {
                    val filePath = item.localFilePath
                    val localFile = filePath?.let { File(it) }?.takeIf { it.exists() }
                    when {
                        localFile != null -> retriever.setDataSource(localFile.absolutePath)
                        !item.mediaStoreUri.isNullOrBlank() -> retriever.setDataSource(context, android.net.Uri.parse(item.mediaStoreUri))
                        else -> return@withContext null
                    }
                    retriever.getFrameAtTime(1_500_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                } catch (_: Exception) {
                    null
                } finally {
                    try {
                        retriever.release()
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    val dateFormatted = remember(item.completedAt, item.createdAt) {
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        sdf.format(Date(item.completedAt ?: item.createdAt))
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onPlay)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("library_item_${item.id}"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Thumbnail box matching Screenshot 3
        Box(
            modifier = Modifier
                .width(108.dp)
                .height(64.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(
                    if (isAudio) {
                        Brush.linearGradient(listOf(Color(0xFF1F4E5B), VioletPrimary))
                    } else {
                        Brush.linearGradient(listOf(DarkSurfaceElevated, Color(0xFF1A1A22)))
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            if (thumbnail != null) {
                Image(
                    bitmap = thumbnail!!.asImageBitmap(),
                    contentDescription = item.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = if (isAudio) Icons.Filled.MusicNote else Icons.Filled.PlayArrow,
                    contentDescription = null,
                    tint = if (isAudio) CyanAccent else Color.White.copy(alpha = 0.85f),
                    modifier = Modifier.size(30.dp)
                )
            }
        }

        Spacer(Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(6.dp))
            val isExternal = remember(item.localFilePath, item.mediaStoreUri) {
                MediaStoreSaver.isExternalStorageUri(item.localFilePath, item.mediaStoreUri)
            }
            val storageTag = if (isExternal) strings.storageSdLabel else strings.storagePhoneLabel
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${MediaStoreSaver.formatFileSize(item.totalBytes)} • ${MediaStoreSaver.formatDuration(item.durationMs)} • $storageTag",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isExternal) MintSection else TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = dateFormatted,
                    style = MaterialTheme.typography.labelSmall,
                    color = TextMuted,
                    maxLines = 1
                )
            }
            if (!item.errorMessage.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = item.errorMessage,
                    style = MaterialTheme.typography.labelSmall,
                    color = CyanAccent,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Box {
            IconButton(onClick = { menuExpanded = true }) {
                Icon(Icons.Filled.MoreVert, contentDescription = strings.moreOptions, tint = TextSecondary)
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false }
            ) {
                DropdownMenuItem(
                    text = { Text(strings.play) },
                    leadingIcon = { Icon(Icons.Filled.PlayArrow, null) },
                    onClick = {
                        menuExpanded = false
                        onPlay()
                    }
                )
                if (item.mediaStoreUri != null) {
                    DropdownMenuItem(
                        text = { Text(strings.openWithExternalPlayer) },
                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.OpenInNew, null) },
                        onClick = {
                            menuExpanded = false
                            onOpenExternal()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(strings.share) },
                        leadingIcon = { Icon(Icons.Filled.Share, null) },
                        onClick = {
                            menuExpanded = false
                            onShare()
                        }
                    )
                }
                DropdownMenuItem(
                    text = { Text(strings.delete) },
                    leadingIcon = { Icon(Icons.Filled.Delete, null) },
                    onClick = {
                        menuExpanded = false
                        onDelete()
                    }
                )
            }
        }
    }
}
