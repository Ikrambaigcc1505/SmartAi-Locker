package com.example.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.NavigateBefore
import androidx.compose.material.icons.automirrored.filled.NavigateNext
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.example.data.VaultItemEntity
import com.example.viewmodel.PreviewPayload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
fun VaultMediaViewerDialog(
    payload: PreviewPayload,
    backgroundAudioPlay: Boolean,
    keepUnlockedDuringPlayback: Boolean = true,
    onToggleKeepUnlockedDuringPlayback: (Boolean) -> Unit = {},
    onNavigateImage: (Int) -> Unit = {},
    onOpenDocumentExternally: (VaultItemEntity) -> Unit = {},
    onPlaybackActiveChanged: (Boolean) -> Unit,
    onClose: () -> Unit
) {
    if (payload is PreviewPayload.None) return

    var isVideoFullscreen by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false
        )
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            val title = when (payload) {
                is PreviewPayload.Loading -> payload.item.originalName
                is PreviewPayload.ImageBytes -> payload.item.originalName
                is PreviewPayload.VideoFile -> payload.item.originalName
                is PreviewPayload.AudioFile -> payload.item.originalName
                is PreviewPayload.PdfFile -> payload.item.originalName
                is PreviewPayload.TextContent -> payload.item.originalName
                is PreviewPayload.ArchiveOrBinary -> payload.item.originalName
                is PreviewPayload.Error -> payload.item.originalName
                PreviewPayload.None -> ""
            }
            val showPlaybackLockToggle = payload is PreviewPayload.VideoFile || payload is PreviewPayload.AudioFile

            Column(modifier = Modifier.fillMaxSize()) {
                if (!(payload is PreviewPayload.VideoFile && isVideoFullscreen)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surface)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = "Encrypted viewer",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (showPlaybackLockToggle) {
                            PlaybackLockPauseTogglePill(
                                enabled = keepUnlockedDuringPlayback,
                                onToggle = { onToggleKeepUnlockedDuringPlayback(!keepUnlockedDuringPlayback) },
                                modifier = Modifier.padding(end = 4.dp)
                            )
                        }
                        IconButton(
                            onClick = onClose,
                            modifier = Modifier.testTag("viewer_close_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Close viewer"
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    when (payload) {
                        is PreviewPayload.Loading -> {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator()
                                Spacer(modifier = Modifier.height(12.dp))
                                Text(
                                    "Decrypting in sandbox...",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                        }

                        is PreviewPayload.ImageBytes -> {
                            ZoomableImageViewer(
                                bytes = payload.bytes,
                                currentIndex = payload.currentIndex,
                                totalCount = payload.siblingImages.size,
                                onNavigateImage = onNavigateImage
                            )
                        }

                        is PreviewPayload.VideoFile -> {
                            InAppVideoPlayer(
                                file = payload.tempFile,
                                isFullscreen = isVideoFullscreen,
                                onFullscreenChange = { isVideoFullscreen = it },
                                keepUnlockedDuringPlayback = keepUnlockedDuringPlayback,
                                onToggleKeepUnlockedDuringPlayback = onToggleKeepUnlockedDuringPlayback,
                                onPlaybackActiveChanged = onPlaybackActiveChanged,
                                onOpenExternally = { onOpenDocumentExternally(payload.item) },
                                onClose = onClose
                            )
                        }

                        is PreviewPayload.AudioFile -> {
                            InAppAudioPlayer(
                                item = payload.item,
                                file = payload.tempFile,
                                backgroundAudioPlay = backgroundAudioPlay,
                                onPlaybackActiveChanged = onPlaybackActiveChanged,
                                onOpenExternally = { onOpenDocumentExternally(payload.item) }
                            )
                        }

                        is PreviewPayload.PdfFile -> {
                            InAppPdfViewer(
                                file = payload.tempFile,
                                onOpenExternally = { onOpenDocumentExternally(payload.item) }
                            )
                        }

                        is PreviewPayload.TextContent -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .padding(16.dp)
                            ) {
                                Text(
                                    text = payload.text,
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }

                        is PreviewPayload.ArchiveOrBinary -> {
                            ArchiveSummaryViewer(
                                item = payload.item,
                                entries = payload.entries,
                                summary = payload.infoSummary,
                                canOpenExternally = payload.canOpenExternally,
                                onOpenExternally = { onOpenDocumentExternally(payload.item) }
                            )
                        }

                        is PreviewPayload.Error -> {
                            Text(
                                text = payload.message,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(24.dp)
                            )
                        }

                        PreviewPayload.None -> Unit
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaybackLockPauseTogglePill(
    enabled: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    FilterChip(
        selected = enabled,
        onClick = onToggle,
        leadingIcon = {
            Icon(
                imageVector = if (enabled) Icons.Default.LockOpen else Icons.Default.Lock,
                contentDescription = "Toggle Video Playback Lock Pause",
                modifier = Modifier.size(16.dp)
            )
        },
        label = {
            Text(
                text = if (enabled) "Lock Pause: ON" else "Lock Pause: OFF",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f),
            selectedLabelColor = MaterialTheme.colorScheme.primary,
            selectedLeadingIconColor = MaterialTheme.colorScheme.primary
        ),
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .testTag("video_player_lock_pause_toggle")
    )
}

@Composable
private fun ZoomableImageViewer(
    bytes: ByteArray,
    currentIndex: Int,
    totalCount: Int,
    onNavigateImage: (Int) -> Unit
) {
    var decodedFailed by remember(bytes) { mutableStateOf(false) }
    val bitmap by produceState<Bitmap?>(initialValue = null, key1 = bytes) {
        decodedFailed = false
        val decoded = withContext(Dispatchers.Default) {
            runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var sampleSize = 1
                val maxDim = 2048
                while (bounds.outWidth / sampleSize > maxDim || bounds.outHeight / sampleSize > maxDim) {
                    sampleSize *= 2
                }
                val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            }.getOrNull()
        }
        if (decoded == null) {
            decodedFailed = true
        }
        value = decoded
    }
    var scale by remember(bytes) { mutableFloatStateOf(1f) }
    var offsetX by remember(bytes) { mutableFloatStateOf(0f) }
    var offsetY by remember(bytes) { mutableFloatStateOf(0f) }
    var swipeAccumulator by remember(bytes) { mutableFloatStateOf(0f) }

    if (decodedFailed) {
        Text("Unable to decode image.")
        return
    }
    val resolvedBitmap = bitmap
    if (resolvedBitmap == null) {
        CircularProgressIndicator()
        return
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(bytes) {
                detectTapGestures(
                    onDoubleTap = {
                        if (scale > 1.05f) {
                            scale = 1f
                            offsetX = 0f
                            offsetY = 0f
                        } else {
                            scale = 2.2f
                        }
                    }
                )
            }
            .pointerInput(bytes, currentIndex, totalCount) {
                detectHorizontalDragGestures(
                    onDragStart = { swipeAccumulator = 0f },
                    onHorizontalDrag = { _, dragAmount ->
                        if (scale <= 1.05f && totalCount > 1) {
                            swipeAccumulator += dragAmount
                        }
                    },
                    onDragEnd = {
                        if (scale <= 1.05f && totalCount > 1) {
                            if (swipeAccumulator < -95f && currentIndex < totalCount - 1) {
                                onNavigateImage(currentIndex + 1)
                            } else if (swipeAccumulator > 95f && currentIndex > 0) {
                                onNavigateImage(currentIndex - 1)
                            }
                        }
                        swipeAccumulator = 0f
                    }
                )
            }
            .pointerInput(bytes) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val nextScale = (scale * zoom).coerceIn(1f, 4.5f)
                    scale = nextScale
                    if (nextScale > 1.02f) {
                        offsetX += pan.x
                        offsetY += pan.y
                    } else {
                        offsetX = 0f
                        offsetY = 0f
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Image(
            bitmap = resolvedBitmap.asImageBitmap(),
            contentDescription = "Encrypted vault photo",
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(
                    scaleX = scale,
                    scaleY = scale,
                    translationX = offsetX,
                    translationY = offsetY
                )
        )

        if (totalCount > 1) {
            Surface(
                shape = RoundedCornerShape(50),
                color = Color.Black.copy(alpha = 0.65f),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 18.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    IconButton(
                        onClick = { if (currentIndex > 0) onNavigateImage(currentIndex - 1) },
                        enabled = currentIndex > 0,
                        modifier = Modifier.testTag("image_prev_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.NavigateBefore,
                            contentDescription = "Previous photo",
                            tint = if (currentIndex > 0) Color.White else Color.Gray
                        )
                    }
                    Text(
                        text = "${currentIndex + 1} / $totalCount",
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(horizontal = 10.dp)
                    )
                    IconButton(
                        onClick = { if (currentIndex < totalCount - 1) onNavigateImage(currentIndex + 1) },
                        enabled = currentIndex < totalCount - 1,
                        modifier = Modifier.testTag("image_next_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.NavigateNext,
                            contentDescription = "Next photo",
                            tint = if (currentIndex < totalCount - 1) Color.White else Color.Gray
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InAppVideoPlayer(
    file: File,
    isFullscreen: Boolean,
    onFullscreenChange: (Boolean) -> Unit,
    keepUnlockedDuringPlayback: Boolean,
    onToggleKeepUnlockedDuringPlayback: (Boolean) -> Unit,
    onPlaybackActiveChanged: (Boolean) -> Unit,
    onOpenExternally: () -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    var isPlaying by remember { mutableStateOf(true) }
    var isMuted by remember { mutableStateOf(false) }
    var showFullscreenControls by remember { mutableStateOf(true) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var playbackError by remember(file) { mutableStateOf<String?>(null) }

    val exoPlayer = remember(file) {
        if (!file.exists()) {
            null
        } else {
            runCatching {
                ExoPlayer.Builder(context).build().apply {
                    setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
                    prepare()
                    playWhenReady = true
                }
            }.getOrNull()
        }
    }

    if (exoPlayer == null || playbackError != null) {
        LaunchedEffect(file, playbackError) {
            onPlaybackActiveChanged(false)
        }
        DisposableEffect(exoPlayer) {
            onDispose {
                runCatching { exoPlayer?.release() }
            }
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = playbackError ?: "Unable to initialize video player for this file.",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(modifier = Modifier.height(14.dp))
            Button(
                onClick = onOpenExternally,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Open with External Player")
            }
            Spacer(modifier = Modifier.height(8.dp))
            Button(
                onClick = onClose,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Close")
            }
        }
        return
    }

    LaunchedEffect(isFullscreen) {
        activity?.requestedOrientation = if (isFullscreen) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    DisposableEffect(exoPlayer) {
        onPlaybackActiveChanged(true)
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                onPlaybackActiveChanged(playing)
            }

            override fun onPlayerError(error: PlaybackException) {
                isPlaying = false
                onPlaybackActiveChanged(false)
                playbackError = "Playback failed for this video format (${error.errorCodeName}). Open externally or unhide to play."
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            onPlaybackActiveChanged(false)
            exoPlayer.removeListener(listener)
            runCatching {
                exoPlayer.stop()
                exoPlayer.release()
            }
        }
    }

    LaunchedEffect(exoPlayer, isMuted) {
        exoPlayer.volume = if (isMuted) 0f else 1f
    }

    LaunchedEffect(exoPlayer) {
        while (true) {
            durationMs = exoPlayer.duration.coerceAtLeast(0L)
            positionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
            delay(350L)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .pointerInput(isFullscreen) {
                    if (isFullscreen) {
                        detectTapGestures(onTap = { showFullscreenControls = !showFullscreenControls })
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        player = exoPlayer
                        useController = false
                    }
                }
            )

            // Fullscreen Top Overlay Controls
            if (isFullscreen) {
                androidx.compose.animation.AnimatedVisibility(
                    visible = showFullscreenControls,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color.Black.copy(alpha = 0.55f))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        PlaybackLockPauseTogglePill(
                            enabled = keepUnlockedDuringPlayback,
                            onToggle = { onToggleKeepUnlockedDuringPlayback(!keepUnlockedDuringPlayback) }
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            IconButton(
                                onClick = { isMuted = !isMuted },
                                modifier = Modifier
                                    .background(Color.Black.copy(alpha = 0.5f), CircleShape)
                                    .testTag("video_mute_button")
                            ) {
                                Icon(
                                    imageVector = if (isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                                    contentDescription = if (isMuted) "Unmute video" else "Mute video",
                                    tint = Color.White
                                )
                            }
                            IconButton(
                                onClick = { onFullscreenChange(false) },
                                modifier = Modifier
                                    .background(Color.Black.copy(alpha = 0.5f), CircleShape)
                                    .testTag("video_fullscreen_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.FullscreenExit,
                                    contentDescription = "Exit fullscreen",
                                    tint = Color.White
                                )
                            }
                            IconButton(
                                onClick = onClose,
                                modifier = Modifier.background(Color.Black.copy(alpha = 0.5f), CircleShape)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Close video",
                                    tint = Color.White
                                )
                            }
                        }
                    }
                }

                androidx.compose.animation.AnimatedVisibility(
                    visible = showFullscreenControls,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                ) {
                    VideoTransportControls(
                        isPlaying = isPlaying,
                        isMuted = isMuted,
                        isFullscreen = true,
                        positionMs = positionMs,
                        durationMs = durationMs,
                        onSeek = { exoPlayer.seekTo(it) },
                        onRewind = { exoPlayer.seekTo((exoPlayer.currentPosition - 10_000L).coerceAtLeast(0L)) },
                        onTogglePlay = { if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play() },
                        onStop = {
                            exoPlayer.pause()
                            exoPlayer.seekTo(0L)
                            positionMs = 0L
                            isPlaying = false
                            onPlaybackActiveChanged(false)
                        },
                        onForward = { exoPlayer.seekTo(exoPlayer.currentPosition + 10_000L) },
                        onToggleMute = { isMuted = !isMuted },
                        onToggleFullscreen = { onFullscreenChange(false) },
                        darkOverlay = true
                    )
                }
            } else {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IconButton(
                        onClick = { isMuted = !isMuted },
                        modifier = Modifier
                            .background(Color.Black.copy(alpha = 0.5f), CircleShape)
                            .testTag("video_mute_button")
                    ) {
                        Icon(
                            imageVector = if (isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = if (isMuted) "Unmute video" else "Mute video",
                            tint = Color.White
                        )
                    }
                    IconButton(
                        onClick = { onFullscreenChange(true) },
                        modifier = Modifier
                            .background(Color.Black.copy(alpha = 0.5f), CircleShape)
                            .testTag("video_fullscreen_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Fullscreen,
                            contentDescription = "Enter landscape fullscreen",
                            tint = Color.White
                        )
                    }
                }
            }
        }

        if (!isFullscreen) {
            VideoTransportControls(
                isPlaying = isPlaying,
                isMuted = isMuted,
                isFullscreen = false,
                positionMs = positionMs,
                durationMs = durationMs,
                onSeek = { exoPlayer.seekTo(it) },
                onRewind = { exoPlayer.seekTo((exoPlayer.currentPosition - 10_000L).coerceAtLeast(0L)) },
                onTogglePlay = { if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play() },
                onStop = {
                    exoPlayer.pause()
                    exoPlayer.seekTo(0L)
                    positionMs = 0L
                    isPlaying = false
                    onPlaybackActiveChanged(false)
                },
                onForward = { exoPlayer.seekTo(exoPlayer.currentPosition + 10_000L) },
                onToggleMute = { isMuted = !isMuted },
                onToggleFullscreen = { onFullscreenChange(true) },
                darkOverlay = false
            )
        }
    }
}

@Composable
private fun VideoTransportControls(
    isPlaying: Boolean,
    isMuted: Boolean,
    isFullscreen: Boolean,
    positionMs: Long,
    durationMs: Long,
    onSeek: (Long) -> Unit,
    onRewind: () -> Unit,
    onTogglePlay: () -> Unit,
    onStop: () -> Unit,
    onForward: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleFullscreen: () -> Unit,
    darkOverlay: Boolean
) {
    val bgColor = if (darkOverlay) Color.Black.copy(alpha = 0.72f) else MaterialTheme.colorScheme.surface
    val textColor = if (darkOverlay) Color.White else MaterialTheme.colorScheme.onSurface

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(bgColor)
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Slider(
            value = if (durationMs > 0) positionMs.toFloat() / durationMs.toFloat() else 0f,
            onValueChange = { fraction ->
                if (durationMs > 0) onSeek((fraction * durationMs).toLong())
            }
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(formatMillis(positionMs), style = MaterialTheme.typography.labelSmall, color = textColor)
            Text(formatMillis(durationMs), style = MaterialTheme.typography.labelSmall, color = textColor)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onToggleMute) {
                Icon(
                    imageVector = if (isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = if (isMuted) "Unmute" else "Mute",
                    tint = textColor
                )
            }
            IconButton(onClick = onRewind) {
                Icon(Icons.Default.Replay10, contentDescription = "Rewind 10s", tint = textColor)
            }
            FilledIconButton(
                onClick = onTogglePlay,
                modifier = Modifier
                    .size(54.dp)
                    .testTag("video_play_pause_button")
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = if (isPlaying) "Pause" else "Play"
                )
            }
            IconButton(onClick = onStop, modifier = Modifier.testTag("video_stop_button")) {
                Icon(Icons.Default.Stop, contentDescription = "Stop video", tint = textColor)
            }
            IconButton(onClick = onForward) {
                Icon(Icons.Default.Forward10, contentDescription = "Forward 10s", tint = textColor)
            }
            IconButton(onClick = onToggleFullscreen) {
                Icon(
                    imageVector = if (isFullscreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                    contentDescription = if (isFullscreen) "Exit fullscreen" else "Fullscreen",
                    tint = textColor
                )
            }
        }
    }
}

@Composable
private fun InAppAudioPlayer(
    item: VaultItemEntity,
    file: File,
    backgroundAudioPlay: Boolean,
    onPlaybackActiveChanged: (Boolean) -> Unit,
    onOpenExternally: () -> Unit
) {
    val context = LocalContext.current
    var isPlaying by remember { mutableStateOf(true) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var playbackError by remember(file) { mutableStateOf<String?>(null) }

    val exoPlayer = remember(file) {
        if (!file.exists()) {
            null
        } else {
            runCatching {
                ExoPlayer.Builder(context).build().apply {
                    setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
                    prepare()
                    playWhenReady = true
                }
            }.getOrNull()
        }
    }

    if (exoPlayer == null || playbackError != null) {
        LaunchedEffect(file, playbackError) {
            onPlaybackActiveChanged(false)
        }
        DisposableEffect(exoPlayer) {
            onDispose {
                runCatching { exoPlayer?.release() }
            }
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = playbackError ?: "Unable to initialize audio player for this file.",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(modifier = Modifier.height(14.dp))
            Button(
                onClick = onOpenExternally,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Open with External Player")
            }
        }
        return
    }

    DisposableEffect(exoPlayer) {
        onPlaybackActiveChanged(true)
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                onPlaybackActiveChanged(playing)
            }

            override fun onPlayerError(error: PlaybackException) {
                isPlaying = false
                onPlaybackActiveChanged(false)
                playbackError = "Audio playback failed (${error.errorCodeName}). Open externally or unhide to play."
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            onPlaybackActiveChanged(false)
            exoPlayer.removeListener(listener)
            runCatching {
                exoPlayer.stop()
                exoPlayer.release()
            }
        }
    }

    LaunchedEffect(exoPlayer) {
        while (true) {
            durationMs = exoPlayer.duration.coerceAtLeast(0L)
            positionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
            delay(350L)
        }
    }

    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(24.dp),
        highlightBorder = true
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(96.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.AudioFile,
                    contentDescription = "Audio vault player",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(48.dp)
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = item.originalName,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "${formatFileSize(item.sizeBytes)} • Sandboxed Audio",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(20.dp))
            Slider(
                value = if (durationMs > 0) positionMs.toFloat() / durationMs.toFloat() else 0f,
                onValueChange = { fraction ->
                    if (durationMs > 0) exoPlayer.seekTo((fraction * durationMs).toLong())
                }
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(formatMillis(positionMs), style = MaterialTheme.typography.labelSmall)
                Text(formatMillis(durationMs), style = MaterialTheme.typography.labelSmall)
            }
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = {
                    exoPlayer.seekTo((exoPlayer.currentPosition - 10_000L).coerceAtLeast(0L))
                }) {
                    Icon(Icons.Default.Replay10, contentDescription = "Rewind 10s")
                }
                FilledIconButton(
                    onClick = {
                        if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
                    },
                    modifier = Modifier.size(64.dp)
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (isPlaying) "Pause audio" else "Play audio",
                        modifier = Modifier.size(32.dp)
                    )
                }
                IconButton(
                    onClick = {
                        exoPlayer.pause()
                        exoPlayer.seekTo(0L)
                        positionMs = 0L
                        isPlaying = false
                        onPlaybackActiveChanged(false)
                    },
                    modifier = Modifier.testTag("audio_stop_button")
                ) {
                    Icon(Icons.Default.Stop, contentDescription = "Stop audio")
                }
                IconButton(onClick = {
                    exoPlayer.seekTo(exoPlayer.currentPosition + 10_000L)
                }) {
                    Icon(Icons.Default.Forward10, contentDescription = "Forward 10s")
                }
            }
        }
    }
}

@Composable
private fun InAppPdfViewer(
    file: File,
    onOpenExternally: () -> Unit = {}
) {
    var pageIndex by remember { mutableIntStateOf(0) }
    var pageCount by remember { mutableIntStateOf(0) }
    var renderedBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var openFailed by remember(file) { mutableStateOf(false) }
    var rendererHolder by remember(file) { mutableStateOf<Pair<ParcelFileDescriptor, PdfRenderer>?>(null) }

    LaunchedEffect(file) {
        openFailed = false
        val opened = withContext(Dispatchers.IO) {
            runCatching {
                val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                val renderer = PdfRenderer(pfd)
                pfd to renderer
            }.getOrNull()
        }
        if (opened == null || opened.second.pageCount <= 0) {
            runCatching {
                opened?.second?.close()
                opened?.first?.close()
            }
            openFailed = true
        } else {
            rendererHolder = opened
            pageCount = opened.second.pageCount
        }
    }

    DisposableEffect(rendererHolder) {
        val current = rendererHolder
        onDispose {
            runCatching {
                current?.second?.close()
                current?.first?.close()
            }
        }
    }

    LaunchedEffect(rendererHolder, pageIndex) {
        val renderer = rendererHolder?.second ?: return@LaunchedEffect
        if (pageCount <= 0) return@LaunchedEffect
        val safeIdx = pageIndex.coerceIn(0, pageCount - 1)
        renderedBitmap = null
        val bmp = withContext(Dispatchers.IO) {
            runCatching {
                val page = renderer.openPage(safeIdx)
                try {
                    val bitmap = Bitmap.createBitmap(
                        (page.width * 2).coerceIn(1, 1600),
                        (page.height * 2).coerceIn(1, 2400),
                        Bitmap.Config.ARGB_8888
                    )
                    bitmap.eraseColor(android.graphics.Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmap
                } finally {
                    page.close()
                }
            }.getOrNull()
        }
        renderedBitmap = bmp
    }

    if (openFailed) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "Unable to render PDF document inside the sandbox (it may be password-protected).",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(modifier = Modifier.height(14.dp))
            Button(
                onClick = onOpenExternally,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Open with PDF Viewer")
            }
        }
        return
    }
    if (rendererHolder == null || pageCount == 0) {
        CircularProgressIndicator()
        return
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(12.dp),
            contentAlignment = Alignment.Center
        ) {
            renderedBitmap?.let { bmp ->
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "PDF page ${pageIndex + 1}",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(12.dp))
                )
            } ?: CircularProgressIndicator()
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = { if (pageIndex > 0) pageIndex-- },
                enabled = pageIndex > 0
            ) {
                Icon(Icons.AutoMirrored.Filled.NavigateBefore, contentDescription = "Previous page")
            }
            Text(
                text = "Page ${pageIndex + 1} of $pageCount",
                style = MaterialTheme.typography.labelLarge
            )
            IconButton(
                onClick = { if (pageIndex < pageCount - 1) pageIndex++ },
                enabled = pageIndex < pageCount - 1
            ) {
                Icon(Icons.AutoMirrored.Filled.NavigateNext, contentDescription = "Next page")
            }
        }
    }
}

@Composable
private fun ArchiveSummaryViewer(
    item: VaultItemEntity,
    entries: List<String>,
    summary: String,
    canOpenExternally: Boolean,
    onOpenExternally: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp)
    ) {
        GlassCard(modifier = Modifier.fillMaxWidth(), highlightBorder = true) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.FolderZip,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(32.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(item.originalName, style = MaterialTheme.typography.titleMedium)
                    Text(
                        "${formatFileSize(item.sizeBytes)} • ${item.aiCategoryTag}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text(summary, style = MaterialTheme.typography.bodyMedium)
            if (canOpenExternally) {
                Spacer(modifier = Modifier.height(14.dp))
                Button(
                    onClick = onOpenExternally,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("open_document_external_button")
                ) {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Open with Document App (Temp Sandbox)")
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Decrypted temp cache is wiped automatically when you close this viewer or lock the vault.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (entries.isNotEmpty()) {
            Spacer(modifier = Modifier.height(14.dp))
            Text("Contained Entries", style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(8.dp))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(entries) { entry ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = entry,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            }
        }
    }
}

private fun formatMillis(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return String.format(Locale.US, "%02d:%02d", min, sec)
}
