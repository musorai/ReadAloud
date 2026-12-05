package org.readaloud.app.ui.screens.downloads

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
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import java.util.Locale

// Test tags follow the Phase 7 convention: screen.control
object DownloadsTags {
    const val ROW = "downloads.row"
    const val DELETE = "downloads.delete"
    const val PIN = "downloads.pin"
    const val STORAGE_LABEL = "downloads.storageLabel"
    const val EMPTY = "downloads.empty"
    const val PROGRESS = "downloads.progress"
}

@Composable
fun DownloadsScreen(
    onBookClick: (Book) -> Unit,
    viewModel: DownloadsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    Column(modifier = Modifier.fillMaxSize()) {
        // Storage usage header
        Text(
            text = stringResource(
                R.string.downloads_storage_used,
                formatBytes(state.usedBytes),
                formatBytes(state.limitBytes),
            ),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag(DownloadsTags.STORAGE_LABEL),
        )
        if (state.limitBytes > 0) {
            LinearProgressIndicator(
                progress = { (state.usedBytes.toFloat() / state.limitBytes).coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            )
        }

        if (state.items.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = stringResource(R.string.downloads_empty),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.testTag(DownloadsTags.EMPTY),
                )
            }
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(state.items, key = { "${it.book.source.name}:${it.book.id}" }) { row ->
                    DownloadRowItem(
                        row = row,
                        onClick = { onBookClick(row.book) },
                        onDelete = { viewModel.onDelete(row.book) },
                        onTogglePin = { viewModel.onTogglePin(row.book, !row.isPinned) },
                    )
                }
            }
        }
    }
}

@Composable
private fun DownloadRowItem(
    row: DownloadRow,
    onClick: () -> Unit,
    onDelete: () -> Unit,
    onTogglePin: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("${DownloadsTags.ROW}.${row.book.source.name}.${row.book.id}")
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(
                        R.string.downloads_chapters_progress,
                        row.downloadedChapters,
                        row.totalChapters,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag(DownloadsTags.PROGRESS),
                )
                Text(
                    text = formatBytes(row.sizeBytes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (row.isPinned) {
                    Icon(
                        imageVector = Icons.Filled.Lock,
                        contentDescription = stringResource(R.string.downloads_pinned),
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
        IconButton(onClick = onTogglePin, modifier = Modifier.testTag("${DownloadsTags.PIN}.${row.book.id}")) {
            Icon(
                imageVector = Icons.Filled.Lock,
                contentDescription = stringResource(
                    if (row.isPinned) R.string.downloads_unpin else R.string.downloads_pin
                ),
                tint = if (row.isPinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = onDelete, modifier = Modifier.testTag("${DownloadsTags.DELETE}.${row.book.id}")) {
            Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.downloads_delete))
        }
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1_000_000_000L -> String.format(Locale.US, "%.1f GB", bytes / 1_000_000_000.0)
    bytes >= 1_000_000L -> String.format(Locale.US, "%.1f MB", bytes / 1_000_000.0)
    bytes >= 1_000L -> String.format(Locale.US, "%.0f KB", bytes / 1_000.0)
    else -> "$bytes B"
}