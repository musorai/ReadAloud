// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.miniplayer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import org.readaloud.app.R

object MiniPlayerTags {
    const val BAR = "miniPlayer.bar"
    const val TITLE = "miniPlayer.title"
    const val PLAY_PAUSE = "miniPlayer.playPause"
    const val ERROR = "miniPlayer.error"
    const val RETRY = "miniPlayer.retry"
}

/**
 * Slim persistent player bar above the bottom navigation. Shows the current
 * book with play/pause and a thin progress line; tapping the bar (anywhere
 * but play/pause) opens the full player. A service-published playback error
 * (F2.3) shows a one-line banner with Retry above the bar.
 */
@Composable
fun MiniPlayer(
    state: MiniPlayerViewModel.MiniPlayerState,
    onPlayPause: () -> Unit,
    onClick: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        if (state.errorKind != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(
                        when (state.errorKind) {
                            org.readaloud.app.service.PlaybackErrorHolder.Kind.NETWORK ->
                                R.string.player_error_connection_lost
                            else -> R.string.player_error_playback
                        }
                    ),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .testTag(MiniPlayerTags.ERROR),
                )
                TextButton(
                    onClick = onRetry,
                    modifier = Modifier.testTag(MiniPlayerTags.RETRY),
                ) {
                    Text(stringResource(R.string.player_retry))
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .testTag(MiniPlayerTags.BAR)
                .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AsyncImage(
                model = state.coverUrl,
                contentDescription = null,
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(6.dp)),
            )
            Text(
                text = state.title,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp)
                    .testTag(MiniPlayerTags.TITLE),
            )
            IconButton(
                onClick = onPlayPause,
                modifier = Modifier.testTag(MiniPlayerTags.PLAY_PAUSE),
            ) {
                Icon(
                    imageVector = if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = stringResource(
                        if (state.isPlaying) R.string.mini_player_pause else R.string.mini_player_play
                    ),
                )
            }
        }
        val fraction = if (state.durationMs > 0) {
            (state.positionMs.toFloat() / state.durationMs).coerceIn(0f, 1f)
        } else {
            0f
        }
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier
                .fillMaxWidth()
                .height(2.dp),
        )
    }
}