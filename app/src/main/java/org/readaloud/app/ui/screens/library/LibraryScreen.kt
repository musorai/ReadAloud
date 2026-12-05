package org.readaloud.app.ui.screens.library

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
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import org.readaloud.app.ui.screens.downloads.DownloadsScreen

object LibraryTags {
    const val ROW = "library.row"
    const val REMOVE = "library.remove"
    const val TAB_ALL = "library.tabAll"
    const val TAB_DOWNLOADED = "library.tabDownloaded"
    const val EMPTY = "library.empty"
    const val PROGRESS = "library.progress"
    const val CHAPTER_LABEL = "library.chapterLabel"
    const val DOWNLOAD_BADGE = "library.downloadBadge"
}

/**
 * Library tab: "All" = everything touched (bookmarked, in-progress, downloaded);
 * "Downloaded" = on-device management (the former Downloads screen).
 */
@Composable
fun LibraryScreen(
    onBookClick: (Book) -> Unit,
    viewModel: LibraryViewModel = hiltViewModel(),
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }

    Column(modifier = Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = selectedTab) {
            Tab(
                selected = selectedTab == 0,
                onClick = { selectedTab = 0 },
                text = { Text(stringResource(R.string.library_tab_all)) },
                modifier = Modifier.testTag(LibraryTags.TAB_ALL),
            )
            Tab(
                selected = selectedTab == 1,
                onClick = { selectedTab = 1 },
                text = { Text(stringResource(R.string.library_tab_downloaded)) },
                modifier = Modifier.testTag(LibraryTags.TAB_DOWNLOADED),
            )
        }

        if (selectedTab == 0) {
            val rows by viewModel.rows.collectAsStateWithLifecycle()
            if (rows.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = stringResource(R.string.library_empty_title),
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.testTag(LibraryTags.EMPTY),
                        )
                        Text(
                            text = stringResource(R.string.library_empty_subtitle),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(rows, key = { it.key }) { row ->
                        LibraryRowItem(
                            row = row,
                            onClick = { onBookClick(row.book) },
                            onRemoveBookmark = { viewModel.removeBookmark(row.book) },
                        )
                    }
                }
            }
        } else {
            DownloadsScreen(onBookClick = onBookClick)
        }
    }
}

@Composable
private fun LibraryRowItem(
    row: LibraryRow,
    onClick: () -> Unit,
    onRemoveBookmark: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .testTag("${LibraryTags.ROW}.${row.book.source.name}.${row.book.id}")
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = row.book.coverUrl,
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
                text = row.book.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = row.book.author,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val chapterIndex = row.chapterIndex
            if (chapterIndex != null && row.chapterCount > 0) {
                Text(
                    text = stringResource(
                        R.string.home_chapter_of,
                        chapterIndex + 1,
                        row.chapterCount,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag(LibraryTags.CHAPTER_LABEL),
                )
            }
            val fraction = row.progressFraction
            if (fraction != null) {
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                        .testTag(LibraryTags.PROGRESS),
                )
            }
            if (row.downloadedChapters > 0) {
                SuggestionChip(
                    onClick = { },
                    label = {
                        Text(
                            text = stringResource(R.string.library_downloaded_badge),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    },
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .testTag(LibraryTags.DOWNLOAD_BADGE),
                )
            }
        }
        if (row.isBookmarked) {
            IconButton(
                onClick = onRemoveBookmark,
                modifier = Modifier.testTag("${LibraryTags.REMOVE}.${row.book.id}"),
            ) {
                Icon(
                    Icons.Filled.Delete,
                    contentDescription = stringResource(R.string.library_remove_bookmark),
                )
            }
        }
    }
}