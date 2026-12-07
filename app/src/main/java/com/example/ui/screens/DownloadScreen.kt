package com.example.ui.screens

import android.content.Intent
import android.provider.Settings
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
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.local.DownloadStatus
import com.example.data.local.DownloadTaskEntity
import com.example.data.local.MediaOutputType
import com.example.download.DownloadLiveStats
import com.example.download.MediaStoreSaver
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.AmberOnPause
import com.example.ui.theme.AmberPause
import com.example.ui.theme.CoralCancel
import com.example.ui.theme.DarkOutline
import com.example.ui.theme.DarkSurfaceElevated
import com.example.ui.theme.MintSection
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.VioletBright
import com.example.ui.theme.VioletPrimary
import com.example.ui.theme.WarningOrange

@Composable
fun DownloadScreen(
    tasks: List<DownloadTaskEntity>,
    liveStats: Map<Long, DownloadLiveStats> = emptyMap(),
    onPauseTask: (Long) -> Unit,
    onResumeTask: (Long) -> Unit,
    onCancelTask: (Long) -> Unit,
    onPauseAll: () -> Unit,
    onResumeAll: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val strings = LocalAppStrings.current
    var showBatteryHelpDialog by remember { mutableStateOf(false) }

    val hasRunning = tasks.any {
        it.status in setOf(
            DownloadStatus.QUEUED.name,
            DownloadStatus.EXTRACTING.name,
            DownloadStatus.DOWNLOADING.name,
            DownloadStatus.MUXING.name
        )
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxSize()
        ) {
            // Warning banner matching Screenshot 2
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = strings.downloadWarning,
                    color = WarningOrange,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = { showBatteryHelpDialog = true },
                    modifier = Modifier.testTag("battery_help_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.HelpOutline,
                        contentDescription = "Battery optimization info",
                        tint = WarningOrange
                    )
                }
            }

            // Header row: Download list | Pause / Resume button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = strings.downloadList,
                    style = MaterialTheme.typography.titleMedium,
                    color = TextSecondary
                )

                if (tasks.isNotEmpty()) {
                    Button(
                        onClick = { if (hasRunning) onPauseAll() else onResumeAll() },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (hasRunning) AmberPause else MintSection,
                            contentColor = AmberOnPause
                        ),
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier
                            .height(40.dp)
                            .testTag("pause_resume_all_button")
                    ) {
                        Text(
                            text = if (hasRunning) strings.pauseAll else strings.resumeAll,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            HorizontalDivider(color = DarkOutline.copy(alpha = 0.6f))

            if (tasks.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Filled.CloudDownload,
                            contentDescription = null,
                            tint = TextMuted,
                            modifier = Modifier.size(56.dp)
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = strings.noActiveDownloads,
                            style = MaterialTheme.typography.titleMedium,
                            color = TextSecondary
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = strings.noActiveDownloadsDesc,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextMuted
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(tasks, key = { it.id }) { task ->
                        DownloadTaskRow(
                            task = task,
                            stats = liveStats[task.id],
                            onPause = { onPauseTask(task.id) },
                            onResume = { onResumeTask(task.id) },
                            onCancel = { onCancelTask(task.id) }
                        )
                        HorizontalDivider(color = DarkOutline.copy(alpha = 0.5f))
                    }
                }
            }
        }
    }

    if (showBatteryHelpDialog) {
        AlertDialog(
            onDismissRequest = { showBatteryHelpDialog = false },
            title = { Text("Background Downloads & Battery") },
            text = {
                Text(
                    "Android may throttle background network connections when battery optimization is strict. You can exempt Video Downloader in system battery settings for uninterrupted large downloads."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showBatteryHelpDialog = false
                        try {
                            context.startActivity(
                                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                            )
                        } catch (_: Exception) {
                        }
                    }
                ) {
                    Text("Open Battery Settings")
                }
            },
            dismissButton = {
                TextButton(onClick = { showBatteryHelpDialog = false }) {
                    Text("Close")
                }
            }
        )
    }
}

@Composable
private fun DownloadTaskRow(
    task: DownloadTaskEntity,
    stats: DownloadLiveStats?,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit
) {
    val strings = LocalAppStrings.current
    val isAudio = task.outputType == MediaOutputType.AUDIO.name
    val isRunning = task.status in setOf(
        DownloadStatus.QUEUED.name,
        DownloadStatus.EXTRACTING.name,
        DownloadStatus.DOWNLOADING.name,
        DownloadStatus.MUXING.name
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .testTag("download_item_${task.id}")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top
        ) {
            Text(
                text = task.title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(10.dp))
            Surface(
                color = DarkSurfaceElevated,
                shape = RoundedCornerShape(4.dp)
            ) {
                Text(
                    text = task.formatTag,
                    style = MaterialTheme.typography.labelMedium,
                    color = TextSecondary,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }
        }

        Spacer(Modifier.height(4.dp))

        Text(
            text = task.sourceUrl,
            style = MaterialTheme.typography.labelSmall,
            color = TextMuted,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )

        Spacer(Modifier.height(8.dp))

        val statusLabel = when (task.status) {
            DownloadStatus.QUEUED.name -> strings.statusQueued
            DownloadStatus.EXTRACTING.name -> strings.statusExtracting
            DownloadStatus.MUXING.name -> {
                val base = if (isAudio) strings.statusMuxingAudio else strings.statusMuxingVideo
                val muxPct = stats?.muxProgressPercent
                if (muxPct != null) "$base ($muxPct%)" else base
            }
            DownloadStatus.PAUSED.name -> "${strings.statusPaused} (${task.progressPercent}%)"
            DownloadStatus.FAILED.name -> strings.statusFailed
            else -> if (isAudio) {
                "${strings.statusDownloadingAudio}: ${task.progressPercent}%"
            } else {
                "${strings.statusDownloadingVideo}: ${task.progressPercent}%"
            }
        }

        Text(
            text = statusLabel,
            style = MaterialTheme.typography.bodyMedium,
            color = if (task.status == DownloadStatus.FAILED.name) CoralCancel else MaterialTheme.colorScheme.onBackground,
            fontWeight = FontWeight.Medium
        )

        if (task.totalSegments > 0) {
            Text(
                text = "${strings.downloadedLabel} ${MediaStoreSaver.formatFileSize(task.downloadedBytes)} • ${task.completedSegments}/${task.totalSegments} ${strings.segmentsLabel}",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
        } else if (task.downloadedBytes > 0) {
            val totalPart = if (task.totalBytes > 0) " / ${MediaStoreSaver.formatFileSize(task.totalBytes)}" else ""
            Text(
                text = "${strings.downloadedLabel} ${MediaStoreSaver.formatFileSize(task.downloadedBytes)}$totalPart",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
        }

        val showLiveStats = (task.status == DownloadStatus.DOWNLOADING.name || task.status == DownloadStatus.MUXING.name) && stats != null
        if (showLiveStats && stats != null) {
            val speedText = MediaStoreSaver.formatSpeed(stats.bytesPerSecond)
            val etaText = stats.etaSeconds?.let { MediaStoreSaver.formatRemainingDuration(it) }.orEmpty()
            val detailParts = buildList {
                if (etaText.isNotEmpty()) add("${strings.remainingTimeLabel} $etaText")
                if (speedText.isNotEmpty()) add(speedText)
            }
            if (detailParts.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = detailParts.joinToString(" • "),
                    style = MaterialTheme.typography.bodySmall,
                    color = VioletBright,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        if (!task.errorMessage.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = task.errorMessage,
                style = MaterialTheme.typography.bodySmall,
                color = CoralCancel
            )
        }

        Spacer(Modifier.height(8.dp))

        val effectiveProgress = if (task.status == DownloadStatus.MUXING.name && stats?.muxProgressPercent != null) {
            (95f + (stats.muxProgressPercent * 0.049f)) / 100f
        } else {
            (task.progressPercent.coerceIn(0, 100)) / 100f
        }
        LinearProgressIndicator(
            progress = { effectiveProgress.coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp),
            color = if (task.status == DownloadStatus.FAILED.name) CoralCancel else VioletBright,
            trackColor = DarkSurfaceElevated
        )

        Spacer(Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isRunning) {
                Button(
                    onClick = onPause,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AmberPause,
                        contentColor = AmberOnPause
                    ),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.height(38.dp)
                ) {
                    Text(strings.pause)
                }
            } else {
                Button(
                    onClick = onResume,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VioletPrimary,
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.height(38.dp)
                ) {
                    Icon(
                        imageVector = if (task.status == DownloadStatus.FAILED.name) Icons.Filled.Refresh else Icons.Filled.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        if (task.status == DownloadStatus.FAILED.name) strings.retry else strings.resume
                    )
                }
            }

            Spacer(Modifier.width(10.dp))

            Button(
                onClick = onCancel,
                colors = ButtonDefaults.buttonColors(
                    containerColor = CoralCancel,
                    contentColor = Color.White
                ),
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier
                    .height(38.dp)
                    .testTag("cancel_task_${task.id}")
            ) {
                Text(strings.cancel)
            }
        }
    }
}
