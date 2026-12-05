package org.readaloud.app.ui.screens.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import org.readaloud.app.R
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.ContinueItem
import java.util.concurrent.TimeUnit

object HomeTags {
    const val HERO = "home.hero"
    const val HERO_TITLE = "home.heroTitle"
    const val HERO_CHAPTER_LABEL = "home.heroChapterLabel"
    const val HERO_SEEK = "home.heroSeek"
    const val HERO_SKIP_BACK = "home.heroSkipBack"
    const val HERO_SKIP_FORWARD = "home.heroSkipForward"
    const val HERO_PLAY_PAUSE = "home.heroPlayPause"
    const val EMPTY = "home.empty"
    const val BROWSE_BUTTON = "home.browseButton"
    const val CONTINUE_SECTION = "home.continueSection"
    const val CONTINUE_ROW = "home.continueRow"
    const val NEW_RELEASES_SECTION = "home.newReleasesSection"
    const val NEW_RELEASE_CARD = "home.newReleaseCard"
}

/**
 * Home tab: hero card for the current/last-played book with lock-screen-style
 * controls, then "Continue listening" and "New releases" sections.
 */
@Composable
fun HomeScreen(
    onBookClick: (Book) -> Unit,
    onResumeBook: (ContinueItem) -> Unit,
    onOpenPlayer: (bookId: String, source: String) -> Unit,
    onBrowseClick: () -> Unit,
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(vertical = 8.dp),
    ) {
        // --- Hero card / empty state ---
        item(key = "hero") {
            val hero = state.heroBook
            if (hero == null) {
                EmptyHero(onBrowseClick = onBrowseClick)
            } else {
                HeroCard(
                    state = state,
                    onPlayPause = viewModel::onPlayPause,
                    onSeek = viewModel::onSeek,
                    onSkipBack = viewModel::onSkipBack,
                    onSkipForward = viewModel::onSkipForward,
                    onOpenPlayer = {
                        onOpenPlayer(hero.id, hero.source.name)
                    },
                )
            }
        }

        // --- Continue listening ---
        if (state.continueItems.isNotEmpty()) {
            item(key = "continue_header") {
                SectionHeader(stringResource(R.string.home_continue_listening))
            }
            items(state.continueItems, key = { "${it.book.source.name}:${it.book.id}" }) { item ->
                ContinueRow(
                    item = item,
                    onClick = { onResumeBook(item) },
                )
            }
        }

        // --- New releases ---
        item(key = "new_releases_header") {
            SectionHeader(stringResource(R.string.home_new_releases))
        }
        item(key = "new_releases") {
            if (state.newReleasesLoading && state.newReleases.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    androidx.compose.material3.CircularProgressIndicator(
                        modifier = Modifier.testTag("home.newReleasesLoading"),
                    )
                }
            } else {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(HomeTags.NEW_RELEASES_SECTION),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(state.newReleases, key = { "${it.source.name}:${it.id}" }) { book ->
                        NewReleaseCard(
                            book = book,
                            onClick = { onBookClick(book) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyHero(onBrowseClick: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag(HomeTags.EMPTY),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(R.string.home_nothing_playing),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(R.string.home_pick_book),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
            Button(
                onClick = onBrowseClick,
                modifier = Modifier
                    .padding(top = 12.dp)
                    .testTag(HomeTags.BROWSE_BUTTON),
            ) {
                Text(stringResource(R.string.home_browse_books))
            }
        }
    }
}

@Composable
private fun HeroCard(
    state: HomeViewModel.HomeUiState,
    onPlayPause: () -> Unit,
    onSeek: (Long) -> Unit,
    onSkipBack: () -> Unit,
    onSkipForward: () -> Unit,
    onOpenPlayer: () -> Unit,
) {
    val hero = state.heroBook ?: return
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag(HomeTags.HERO),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AsyncImage(
                    model = hero.coverUrl,
                    contentDescription = null,
                    modifier = Modifier
                        .size(72.dp)
                        .clip(RoundedCornerShape(8.dp)),
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 12.dp)
                        .clickable(onClick = onOpenPlayer),
                ) {
                    Text(
                        text = hero.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag(HomeTags.HERO_TITLE),
                    )
                    Text(
                        text = hero.author,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val chapterIndex = state.heroChapterIndex
                    if (chapterIndex != null && state.heroChapterCount > 0) {
                        Text(
                            text = stringResource(
                                R.string.home_chapter_of,
                                chapterIndex + 1,
                                state.heroChapterCount,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.testTag(HomeTags.HERO_CHAPTER_LABEL),
                        )
                    }
                }
            }

            // Seek slider with times
            val duration = state.heroDurationMs
            val position = state.heroPositionMs
            val durationF = duration.toFloat()
            Slider(
                value = if (duration > 0) position.toFloat().coerceIn(0f, durationF) else 0f,
                onValueChange = { },
                onValueChangeFinished = { onSeek(position) },
                valueRange = 0f..(if (duration > 0) durationF else 1f),
                enabled = duration > 0,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .testTag(HomeTags.HERO_SEEK),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(formatTime(position), style = MaterialTheme.typography.bodySmall)
                Text(
                    text = if (duration > 0) "-${formatTime(duration - position)}" else "--:--",
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            // Transport row: skip / play / skip
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onSkipBack,
                    modifier = Modifier.testTag(HomeTags.HERO_SKIP_BACK),
                ) {
                    Icon(
                        Icons.Filled.Replay10,
                        contentDescription = stringResource(
                            R.string.player_skip_back,
                            state.skipIntervalSeconds,
                        ),
                    )
                }
                IconButton(
                    onClick = onPlayPause,
                    modifier = Modifier
                        .size(64.dp)
                        .testTag(HomeTags.HERO_PLAY_PAUSE),
                ) {
                    Icon(
                        imageVector = if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = stringResource(
                            if (state.isPlaying) R.string.player_pause else R.string.player_play
                        ),
                        modifier = Modifier.size(40.dp),
                    )
                }
                IconButton(
                    onClick = onSkipForward,
                    modifier = Modifier.testTag(HomeTags.HERO_SKIP_FORWARD),
                ) {
                    Icon(
                        Icons.Filled.Forward10,
                        contentDescription = stringResource(
                            R.string.player_skip_forward,
                            state.skipIntervalSeconds,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun ContinueRow(
    item: ContinueItem,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .testTag("${HomeTags.CONTINUE_ROW}.${item.book.source.name}.${item.book.id}")
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = item.book.coverUrl,
            contentDescription = null,
            modifier = Modifier
                .size(56.dp)
                .clip(RoundedCornerShape(6.dp)),
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp),
        ) {
            Text(
                text = item.book.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.chapterCount > 0) {
                Text(
                    text = stringResource(
                        R.string.home_chapter_of,
                        item.chapterIndex + 1,
                        item.chapterCount,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val fraction = item.progressFraction
            if (fraction != null) {
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun NewReleaseCard(
    book: Book,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(120.dp)
            .clickable(onClick = onClick)
            .testTag("${HomeTags.NEW_RELEASE_CARD}.${book.source.name}.${book.id}"),
    ) {
        AsyncImage(
            model = book.coverUrl,
            contentDescription = null,
            modifier = Modifier
                .size(120.dp)
                .clip(RoundedCornerShape(8.dp)),
        )
        Text(
            text = book.title,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
        Text(
            text = book.author,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

private fun formatTime(millis: Long): String {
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