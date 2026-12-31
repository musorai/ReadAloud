// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.player

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import org.readaloud.app.R
import java.util.concurrent.TimeUnit

// Test tags follow the Phase 7 convention: screen.control
object PlayerTags {
    const val BACK = "player.back"
    const val PLAY_PAUSE = "player.playPause"
    const val SKIP_BACK = "player.skipBack"
    const val SKIP_FORWARD = "player.skipForward"
    const val SEEK_BAR = "player.seekBar"
    const val SPEED_BUTTON = "player.speedButton"
    const val SPEED_OPTION = "player.speedOption"
    const val CHAPTERS_BUTTON = "player.chaptersButton"
    const val CHAPTER_OPTION = "player.chapterOption"
    const val ERROR = "player.error"
    const val RETRY = "player.retry"
    const val CHAPTER_LABEL = "player.chapterLabel"
    const val BOOK_TITLE = "player.bookTitle"
}

private val SPEEDS = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 3.0f)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(
    onBack: () -> Unit,
    viewModel: PlayerViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showSpeedSheet by remember { mutableStateOf(false) }
    var showChapterSheet by remember { mutableStateOf(false) }
    val sheetState = rememberModalBottomSheetState()

    // Notification permission (Android 13+), requested once when the player opens (Task 3.1)
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    DisposableEffect(Unit) {
        viewModel.startPositionPolling()
        onDispose { viewModel.stopPositionPolling() }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Immersive screen: own back arrow (no scaffold top bar here)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Start,
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag(PlayerTags.BACK),
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.nav_back),
                )
            }
        }

        if (!state.isConnected) {
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(modifier = Modifier.testTag("player.connecting"))
            }
            return@Column
        }

        state.errorKind?.let { kind ->
            // F2.3 banner with Retry: the service classified the error and
            // kept the position, so resume is always offered.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = stringResource(
                        when (kind) {
                            PlayerErrorKind.NETWORK -> R.string.player_error_connection_lost
                            PlayerErrorKind.NO_AUDIO -> R.string.player_no_audio
                            PlayerErrorKind.SERVER -> R.string.player_error_playback
                            PlayerErrorKind.GENERIC -> R.string.player_error_playback
                        }
                    ),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(PlayerTags.ERROR),
                    textAlign = TextAlign.Center,
                )
                TextButton(
                    onClick = viewModel::onRetryClick,
                    modifier = Modifier.testTag(PlayerTags.RETRY),
                ) {
                    Text(stringResource(R.string.player_retry))
                }
            }
        }

        // A previous queue (including a paused store sample) may still exist.
        // Its controls would operate the wrong recording for this request.
        if (state.errorKind == PlayerErrorKind.NO_AUDIO) return@Column

        // Artwork
        AsyncImage(
            model = state.artworkUrl,
            contentDescription = null,
            modifier = Modifier
                .size(240.dp)
                .clip(RoundedCornerShape(12.dp)),
        )

        Text(
            text = state.bookTitle.ifBlank { stringResource(R.string.player_not_playing) },
            style = MaterialTheme.typography.titleLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .padding(top = 16.dp)
                .testTag(PlayerTags.BOOK_TITLE),
        )
        if (state.author.isNotBlank()) {
            Text(
                text = state.author,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.chapterCount > 0) {
            Text(
                text = stringResource(
                    R.string.player_chapter_label,
                    state.chapterIndex + 1,
                    state.chapterCount,
                    state.chapterTitle,
                ),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(top = 4.dp)
                    .testTag(PlayerTags.CHAPTER_LABEL),
            )
        }

        // Seek bar (F2.7, H1): the drag keeps a LOCAL value - the poll would
        // otherwise fight the user's finger - and seeks to it once, in
        // onValueChangeFinished.
        val duration = state.durationMs
        val position = state.currentPositionMs
        val durationF = duration.toFloat()
        var dragPosition by remember { mutableStateOf<Float?>(null) }
        val shownPosition = dragPosition ?: position.toFloat().coerceIn(0f, if (duration > 0) durationF else 0f)
        Slider(
            value = if (duration > 0) shownPosition else 0f,
            onValueChange = { dragPosition = it },
            onValueChangeFinished = {
                dragPosition?.let { viewModel.onSeek(it.toLong()) }
                dragPosition = null
            },
            valueRange = 0f..(if (duration > 0) durationF else 1f),
            enabled = duration > 0,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 16.dp)
                .testTag(PlayerTags.SEEK_BAR),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(formatMillis(shownPosition.toLong()), style = MaterialTheme.typography.bodySmall)
            Text(
                text = if (duration > 0) "-${formatMillis(duration - shownPosition.toLong())}" else "--:--",
                style = MaterialTheme.typography.bodySmall,
            )
        }

        // Transport controls
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = viewModel::onSkipBackClick,
                modifier = Modifier.testTag(PlayerTags.SKIP_BACK),
            ) {
                Icon(
                    Icons.Filled.Replay10,
                    contentDescription = stringResource(R.string.player_skip_back, state.skipIntervalSeconds),
                )
            }
            Button(
                onClick = viewModel::onPlayPauseClick,
                modifier = Modifier
                    .size(72.dp)
                    .testTag(PlayerTags.PLAY_PAUSE),
                shape = RoundedCornerShape(36.dp),
            ) {
                if (state.isBuffering) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp), color = MaterialTheme.colorScheme.onPrimary)
                } else {
                    Icon(
                        imageVector = if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = stringResource(
                            if (state.isPlaying) R.string.player_pause else R.string.player_play
                        ),
                        modifier = Modifier.size(36.dp),
                    )
                }
            }
            IconButton(
                onClick = viewModel::onSkipForwardClick,
                modifier = Modifier.testTag(PlayerTags.SKIP_FORWARD),
            ) {
                Icon(
                    Icons.Filled.Forward10,
                    contentDescription = stringResource(R.string.player_skip_forward, state.skipIntervalSeconds),
                )
            }
        }

        // Speed + chapters row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 16.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            FilterChip(
                selected = state.speed != 1.0f,
                onClick = { showSpeedSheet = true },
                label = { Text(stringResource(R.string.settings_speed_x, state.speed.toString())) },
                leadingIcon = { Icon(Icons.Filled.Speed, contentDescription = null) },
                modifier = Modifier.testTag(PlayerTags.SPEED_BUTTON),
            )
            FilterChip(
                selected = false,
                onClick = { showChapterSheet = true },
                label = { Text(stringResource(R.string.player_chapters)) },
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null) },
                modifier = Modifier.testTag(PlayerTags.CHAPTERS_BUTTON),
            )
        }
    }

    if (showSpeedSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSpeedSheet = false },
            sheetState = sheetState,
        ) {
            Text(
                text = stringResource(R.string.player_speed),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            SPEEDS.forEach { speed ->
                FilterChip(
                    selected = state.speed == speed,
                    onClick = {
                        viewModel.onSpeedSelected(speed)
                        showSpeedSheet = false
                    },
                    label = { Text(stringResource(R.string.settings_speed_x, speed.toString())) },
                    modifier = Modifier
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .testTag("${PlayerTags.SPEED_OPTION}.$speed"),
                )
            }
        }
    }

    if (showChapterSheet) {
        ModalBottomSheet(
            onDismissRequest = { showChapterSheet = false },
            sheetState = sheetState,
        ) {
            Text(
                text = stringResource(R.string.player_chapters),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            LazyColumn(modifier = Modifier.fillMaxWidth()) {
                items(state.chapters, key = { it.index }) { chapter ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            // F2.7 (H2): rows are clickable, select the
                            // chapter, then close the sheet. useUnmergedTree
                            // tests: the tag sits on the clickable Row, not
                            // the merged-away inner Text.
                            .clickable {
                                viewModel.onChapterSelected(chapter.index)
                                showChapterSheet = false
                            }
                            .testTag("${PlayerTags.CHAPTER_OPTION}.${chapter.index}")
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${chapter.index + 1}.",
                            modifier = Modifier.padding(end = 12.dp),
                        )
                        Text(
                            text = chapter.title ?: stringResource(R.string.player_chapter_fallback, chapter.index + 1),
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (chapter.index == state.chapterIndex) {
                            Text(
                                text = stringResource(R.string.player_now_playing),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(start = 8.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatMillis(millis: Long): String {
    val totalSeconds = TimeUnit.MILLISECONDS.toSeconds(millis)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}