package com.example.ui.screens

import android.net.Uri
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
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Tv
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.annotation.OptIn
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import com.example.cast.CastUiState
import com.example.cast.DlnaCastManager
import com.example.data.local.DownloadTaskEntity
import com.example.data.local.MediaOutputType
import com.example.download.MediaStoreSaver
import com.example.ui.components.CastDeviceDialog
import com.example.ui.i18n.LocalAppStrings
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
import kotlinx.coroutines.launch
import java.io.File

@OptIn(UnstableApi::class)
@Composable
fun MediaPlayerScreen(
    media: DownloadTaskEntity,
    onOpenExternal: () -> Unit = {},
    onShare: () -> Unit,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)

    val context = androidx.compose.ui.platform.LocalContext.current
    val strings = LocalAppStrings.current
    val scope = rememberCoroutineScope()
    val castManager = remember(context) { DlnaCastManager(context.applicationContext) }
    var showCastDialog by remember { mutableStateOf(false) }
    var castState by remember { mutableStateOf<CastUiState>(CastUiState.Idle) }
    val isAudio = media.outputType == MediaOutputType.AUDIO.name
    val exoPlayer = remember(media.id) {
        val extractorsFactory = DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(context, extractorsFactory))
            .build()
    }
    var isPrepared by remember { mutableStateOf(false) }
    var isPlaying by remember { mutableStateOf(false) }
    var durationMs by remember { mutableLongStateOf(media.durationMs.coerceAtLeast(1L)) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var speed by remember { mutableFloatStateOf(1.0f) }
    var videoAspectRatio by remember { mutableFloatStateOf(16f / 9f) }
    var playerError by remember { mutableStateOf<String?>(null) }

    fun scanCastDevices() {
        castState = CastUiState.Scanning
        scope.launch {
            val found = castManager.discoverDevices()
            castState = CastUiState.DevicesReady(found)
        }
    }

    LaunchedEffect(isPlaying, isPrepared) {
        while (isPlaying && isPrepared) {
            positionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
            val d = exoPlayer.duration
            if (d > 0L && d != androidx.media3.common.C.TIME_UNSET) {
                durationMs = d
            }
            delay(250L)
        }
    }

    DisposableEffect(media.id) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    isPrepared = true
                    val d = exoPlayer.duration
                    if (d > 0L && d != androidx.media3.common.C.TIME_UNSET) {
                        durationMs = d
                    }
                } else if (playbackState == Player.STATE_ENDED) {
                    isPlaying = false
                    positionMs = durationMs
                }
            }

            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    val ratio = (videoSize.width * videoSize.pixelWidthHeightRatio) / videoSize.height.toFloat()
                    if (ratio in 0.3f..3.5f) {
                        videoAspectRatio = ratio
                    }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                playerError = "${strings.playerInvalidFilePrefix} (${error.errorCodeName}) — ${MediaStoreSaver.formatFileSize(media.totalBytes)}."
            }
        }
        exoPlayer.addListener(listener)

        try {
            if (media.totalBytes in 1L..2048L && media.durationMs == 0L) {
                playerError = "${strings.playerCorruptFile} (${MediaStoreSaver.formatFileSize(media.totalBytes)})."
            } else {
                val localPath = media.localFilePath?.takeIf { File(it).exists() }
                val mediaUri = when {
                    localPath != null -> Uri.fromFile(File(localPath))
                    !media.mediaStoreUri.isNullOrBlank() -> Uri.parse(media.mediaStoreUri)
                    else -> throw IllegalStateException(strings.playerFileNotFound)
                }
                exoPlayer.setMediaItem(MediaItem.fromUri(mediaUri))
                exoPlayer.playWhenReady = true
                exoPlayer.prepare()
            }
        } catch (e: Exception) {
            playerError = e.message ?: strings.playerUnableToOpen
        }

        onDispose {
            runCatching { castManager.stopServer() }
            runCatching { exoPlayer.removeListener(listener) }
            runCatching { exoPlayer.stop() }
            runCatching { exoPlayer.release() }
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
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = strings.back, tint = Color.White)
            }
            Text(
                text = media.title,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            val isCastingActive = castState is CastUiState.Casting
            IconButton(
                onClick = {
                    showCastDialog = true
                    if (castState !is CastUiState.Casting && castState !is CastUiState.Connecting) {
                        scanCastDevices()
                    }
                },
                modifier = Modifier.testTag("player_cast_button")
            ) {
                Icon(
                    imageVector = if (isCastingActive) Icons.Filled.CastConnected else Icons.Filled.Cast,
                    contentDescription = strings.castToTv,
                    tint = if (isCastingActive) MintSection else Color.White
                )
            }
            if (media.mediaStoreUri != null) {
                IconButton(
                    onClick = onOpenExternal,
                    modifier = Modifier.testTag("player_open_external_button")
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = strings.openWithExternalPlayer,
                        tint = Color.White
                    )
                }
                IconButton(onClick = onShare) {
                    Icon(Icons.Filled.Share, contentDescription = strings.share, tint = Color.White)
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
            val activeCast = castState as? CastUiState.Casting
            if (activeCast != null) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Tv,
                        contentDescription = null,
                        tint = MintSection,
                        modifier = Modifier.size(72.dp)
                    )
                    Text(
                        text = "${strings.castPlayingOnPrefix} ${activeCast.device.name}",
                        color = MintSection,
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center
                    )
                    androidx.compose.material3.OutlinedButton(
                        onClick = { showCastDialog = true }
                    ) {
                        Text(strings.castDialogTitle)
                    }
                }
            } else if (playerError != null) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = playerError!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = strings.playerDeleteAndRedownloadHint,
                        color = TextSecondary,
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center
                    )
                    if (media.mediaStoreUri != null) {
                        androidx.compose.material3.OutlinedButton(
                            onClick = onOpenExternal,
                            modifier = Modifier.testTag("player_error_open_external_button")
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(strings.openWithExternalPlayer)
                        }
                    }
                }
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
                        SurfaceView(ctx).also { sv ->
                            exoPlayer.setVideoSurfaceView(sv)
                        }
                    },
                    onRelease = { sv ->
                        runCatching { exoPlayer.clearVideoSurfaceView(sv) }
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
                        positionMs = newPos.toLong()
                        if (isPrepared) {
                            exoPlayer.seekTo(positionMs)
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
                        text = MediaStoreSaver.formatDuration(positionMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary
                    )
                    Text(
                        text = MediaStoreSaver.formatDuration(durationMs),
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
                                exoPlayer.setPlaybackSpeed(nextSpeed)
                            }
                        }
                    ) {
                        Text("${speed}x", color = TextSecondary)
                    }

                    IconButton(
                        onClick = {
                            if (isPrepared) {
                                val target = (positionMs - 10_000L).coerceAtLeast(0L)
                                exoPlayer.seekTo(target)
                                positionMs = target
                            }
                        }
                    ) {
                        Icon(Icons.Filled.Replay10, contentDescription = strings.playbackBack10s, tint = Color.White)
                    }

                    Surface(
                        color = if (isAudio) MintSection else VioletPrimary,
                        shape = CircleShape,
                        modifier = Modifier.size(56.dp)
                    ) {
                        IconButton(
                            onClick = {
                                val curCast = castState as? CastUiState.Casting
                                if (curCast != null) {
                                    scope.launch {
                                        val res = if (curCast.isPaused) {
                                            castManager.resumeDevice(curCast.device)
                                        } else {
                                            castManager.pauseDevice(curCast.device)
                                        }
                                        if (res.isSuccess) {
                                            castState = curCast.copy(isPaused = !curCast.isPaused)
                                        }
                                    }
                                    return@IconButton
                                }
                                if (!isPrepared) return@IconButton
                                if (exoPlayer.isPlaying) {
                                    exoPlayer.pause()
                                } else {
                                    if (exoPlayer.playbackState == Player.STATE_ENDED) {
                                        exoPlayer.seekTo(0L)
                                    }
                                    exoPlayer.play()
                                }
                            },
                            modifier = Modifier.testTag("player_play_pause_button")
                        ) {
                            val showPause = when (val cs = castState) {
                                is CastUiState.Casting -> !cs.isPaused
                                else -> isPlaying
                            }
                            Icon(
                                imageVector = if (showPause) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = if (showPause) strings.pause else strings.play,
                                tint = Color.White,
                                modifier = Modifier.size(32.dp)
                            )
                        }
                    }

                    IconButton(
                        onClick = {
                            if (isPrepared) {
                                val target = (positionMs + 10_000L).coerceAtMost(durationMs)
                                exoPlayer.seekTo(target)
                                positionMs = target
                            }
                        }
                    ) {
                        Icon(Icons.Filled.Forward10, contentDescription = strings.playbackForward10s, tint = Color.White)
                    }

                    Spacer(Modifier.width(48.dp))
                }
            }
        }
    }

    if (showCastDialog) {
        CastDeviceDialog(
            state = castState,
            onRescan = { scanCastDevices() },
            onSelectDevice = { device ->
                castState = CastUiState.Connecting(device)
                runCatching { exoPlayer.pause() }
                scope.launch {
                    val localFile = media.localFilePath?.let { File(it) }?.takeIf { it.exists() }
                    val contentUri = media.mediaStoreUri?.takeIf { it.isNotBlank() }?.let { Uri.parse(it) }
                    val res = castManager.castMediaToDevice(
                        device = device,
                        localFile = localFile,
                        contentUri = contentUri,
                        title = media.title,
                        isAudio = isAudio
                    )
                    castState = if (res.isSuccess) {
                        CastUiState.Casting(device = device, isPaused = false)
                    } else {
                        CastUiState.Error(res.exceptionOrNull()?.message ?: "Cast failed")
                    }
                }
            },
            onTogglePause = {
                val cur = castState as? CastUiState.Casting ?: return@CastDeviceDialog
                scope.launch {
                    val res = if (cur.isPaused) castManager.resumeDevice(cur.device) else castManager.pauseDevice(cur.device)
                    if (res.isSuccess) {
                        castState = cur.copy(isPaused = !cur.isPaused)
                    }
                }
            },
            onStopCast = {
                val cur = castState as? CastUiState.Casting
                scope.launch {
                    castManager.stopDevice(cur?.device)
                    scanCastDevices()
                }
            },
            onDismiss = { showCastDialog = false }
        )
    }
}

