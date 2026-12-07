package com.example.ui.screens

import android.media.MediaPlayer
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.data.local.DownloadTaskEntity
import com.example.data.local.MediaOutputType
import com.example.download.MediaStoreSaver
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.DarkBackground
import com.example.ui.theme.DarkSurfaceElevated
import com.example.ui.theme.MintSection
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.VioletBright
import com.example.ui.theme.VioletHeaderEnd
import com.example.ui.theme.VioletHeaderStart
import com.example.ui.theme.VioletPrimary
import kotlinx.coroutines.delay

@Composable
fun MediaPlayerScreen(
    media: DownloadTaskEntity,
    onShare: () -> Unit,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)

    val context = androidx.compose.ui.platform.LocalContext.current
    val isAudio = media.outputType == MediaOutputType.AUDIO.name
    val player = remember(media.id) { MediaPlayer() }
    var isPrepared by remember { mutableStateOf(false) }
    var isPlaying by remember { mutableStateOf(false) }
    var durationMs by remember { mutableIntStateOf(media.durationMs.toInt().coerceAtLeast(1)) }
    var positionMs by remember { mutableIntStateOf(0) }
    var speed by remember { mutableFloatStateOf(1.0f) }
    var videoAspectRatio by remember { mutableFloatStateOf(16f / 9f) }
    var playerError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(isPlaying, isPrepared) {
        while (isPlaying && isPrepared) {
            try {
                positionMs = player.currentPosition
            } catch (_: Exception) {
            }
            delay(350L)
        }
    }

    DisposableEffect(media.id) {
        try {
            if (media.totalBytes in 1L..2048L && media.durationMs == 0L) {
                playerError = "Fișierul este corupt sau incomplet (${MediaStoreSaver.formatFileSize(media.totalBytes)}). Șterge-l și descarcă din nou după ce pornești redarea în browser."
            } else {
                val localPath = media.localFilePath?.takeIf { java.io.File(it).exists() }
                if (localPath != null) {
                    player.setDataSource(localPath)
                } else if (!media.mediaStoreUri.isNullOrBlank()) {
                    player.setDataSource(context, android.net.Uri.parse(media.mediaStoreUri))
                } else {
                    throw IllegalStateException("Media file path not found")
                }
                player.setOnPreparedListener { mp ->
                    isPrepared = true
                    durationMs = mp.duration.coerceAtLeast(1)
                    if (mp.videoWidth > 0 && mp.videoHeight > 0) {
                        videoAspectRatio = mp.videoWidth.toFloat() / mp.videoHeight.toFloat()
                    }
                    mp.start()
                    isPlaying = true
                }
                player.setOnCompletionListener {
                    isPlaying = false
                    positionMs = durationMs
                }
                player.setOnErrorListener { _, what, extra ->
                    playerError = "Playback error ($what/$extra) — fișier invalid (${MediaStoreSaver.formatFileSize(media.totalBytes)})."
                    true
                }
                if (isAudio) {
                    player.prepareAsync()
                }
            }
        } catch (e: Exception) {
            playerError = e.message ?: "Unable to open media file"
        }

        onDispose {
            try {
                player.stop()
            } catch (_: Exception) {
            }
            try {
                player.release()
            } catch (_: Exception) {
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DarkBackground)
    ) {
        // Top Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Brush.horizontalGradient(listOf(VioletHeaderStart, VioletHeaderEnd)))
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("player_back_button")
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
            }
            Text(
                text = media.title,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (media.mediaStoreUri != null) {
                IconButton(onClick = onShare) {
                    Icon(Icons.Filled.Share, contentDescription = "Share media", tint = Color.White)
                }
            }
        }

        // Video Surface or Audio Cover Art
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            if (playerError != null) {
                Text(
                    text = playerError!!,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(24.dp)
                )
            } else if (isAudio) {
                Box(
                    modifier = Modifier
                        .size(210.dp)
                        .clip(RoundedCornerShape(28.dp))
                        .background(
                            Brush.linearGradient(listOf(VioletPrimary, CyanAccent.copy(alpha = 0.7f)))
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.MusicNote,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(96.dp)
                    )
                }
            } else {
                AndroidView(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(videoAspectRatio.coerceIn(0.5f, 2.5f)),
                    factory = { ctx ->
                        SurfaceView(ctx).apply {
                            holder.addCallback(object : SurfaceHolder.Callback {
                                override fun surfaceCreated(holder: SurfaceHolder) {
                                    try {
                                        player.setDisplay(holder)
                                        if (!isPrepared) player.prepareAsync()
                                    } catch (_: Exception) {
                                    }
                                }

                                override fun surfaceChanged(
                                    holder: SurfaceHolder,
                                    format: Int,
                                    width: Int,
                                    height: Int
                                ) {
                                }

                                override fun surfaceDestroyed(holder: SurfaceHolder) {
                                    try {
                                        player.setDisplay(null)
                                    } catch (_: Exception) {
                                    }
                                }
                            })
                        }
                    }
                )
            }
        }

        // Playback Controls
        Surface(
            color = DarkSurfaceElevated,
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars)
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp)
            ) {
                Slider(
                    value = positionMs.toFloat().coerceIn(0f, durationMs.toFloat()),
                    onValueChange = { newPos ->
                        positionMs = newPos.toInt()
                        if (isPrepared) {
                            try {
                                player.seekTo(positionMs)
                            } catch (_: Exception) {
                            }
                        }
                    },
                    valueRange = 0f..durationMs.toFloat().coerceAtLeast(1f),
                    colors = SliderDefaults.colors(
                        thumbColor = if (isAudio) MintSection else VioletBright,
                        activeTrackColor = if (isAudio) MintSection else VioletBright
                    )
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = MediaStoreSaver.formatDuration(positionMs.toLong()),
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary
                    )
                    Text(
                        text = MediaStoreSaver.formatDuration(durationMs.toLong()),
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary
                    )
                }

                Spacer(Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = {
                            val nextSpeed = when (speed) {
                                1.0f -> 1.25f
                                1.25f -> 1.5f
                                1.5f -> 2.0f
                                else -> 1.0f
                            }
                            speed = nextSpeed
                            if (isPrepared) {
                                try {
                                    player.playbackParams = player.playbackParams.setSpeed(nextSpeed)
                                } catch (_: Exception) {
                                }
                            }
                        }
                    ) {
                        Text("${speed}x", color = TextSecondary)
                    }

                    IconButton(
                        onClick = {
                            if (isPrepared) {
                                val target = (positionMs - 10_000).coerceAtLeast(0)
                                player.seekTo(target)
                                positionMs = target
                            }
                        }
                    ) {
                        Icon(Icons.Filled.Replay10, contentDescription = "Back 10s", tint = Color.White)
                    }

                    Surface(
                        color = if (isAudio) MintSection else VioletPrimary,
                        shape = CircleShape,
                        modifier = Modifier.size(56.dp)
                    ) {
                        IconButton(
                            onClick = {
                                if (!isPrepared) return@IconButton
                                if (isPlaying) {
                                    player.pause()
                                    isPlaying = false
                                } else {
                                    player.start()
                                    isPlaying = true
                                }
                            },
                            modifier = Modifier.testTag("player_play_pause_button")
                        ) {
                            Icon(
                                imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = if (isPlaying) "Pause" else "Play",
                                tint = Color.White,
                                modifier = Modifier.size(32.dp)
                            )
                        }
                    }

                    IconButton(
                        onClick = {
                            if (isPrepared) {
                                val target = (positionMs + 10_000).coerceAtMost(durationMs)
                                player.seekTo(target)
                                positionMs = target
                            }
                        }
                    ) {
                        Icon(Icons.Filled.Forward10, contentDescription = "Forward 10s", tint = Color.White)
                    }

                    Spacer(Modifier.width(48.dp))
                }
            }
        }
    }
}
