package org.readaloud.app.ui.screens.library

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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import org.readaloud.app.domain.model.Book
import java.util.concurrent.TimeUnit

// Test tags follow the Phase 7 convention: screen.control
object LibraryTags {
    const val ROW = "library.row"
    const val REMOVE = "library.remove"
    const val TAB_ALL = "library.tabAll"
    const val TAB_DOWNLOADED = "library.tabDownloaded"
    const val EMPTY = "library.empty"
    const val UNDO = "library.undo"
    const val RESUME_INFO = "library.resumeInfo"
}

@Composable
fun LibraryScreen(
    onBookClick: (Book) -> Unit,
    viewModel: LibraryViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    // Undo snackbar
    LaunchedEffect(state.undoItem) {
        val item = state.undoItem ?: return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            message = "Removed \"${item.book.title}\"",
            actionLabel = "Undo",
        )
        if (result == SnackbarResult.ActionPerformed) {
            viewModel.onUndo()
        } else {
            viewModel.onUndoDismissed()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
    Column(modifier = Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = if (state.filter == LibraryFilter.All) 0 else 1) {
            Tab(
                selected = state.filter == LibraryFilter.All,
                onClick = { viewModel.onFilterSelected(LibraryFilter.All) },
                text = { Text("All") },
                modifier = Modifier.testTag(LibraryTags.TAB_ALL),
            )
            Tab(
                selected = state.filter == LibraryFilter.Downloaded,
                onClick = { viewModel.onFilterSelected(LibraryFilter.Downloaded) },
                text = { Text("Downloaded") },
                modifier = Modifier.testTag(LibraryTags.TAB_DOWNLOADED),
            )
        }

        Box(modifier = Modifier.fillMaxSize()) {
            if (state.items.isEmpty()) {
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "No bookmarked books yet",
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.testTag(LibraryTags.EMPTY),
                    )
                    Text(
                        text = "Tap the bookmark icon on any book to save it here",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(state.items, key = { "${it.book.source.name}:${it.book.id}" }) { item ->
                        LibraryRow(
                            item = item,
                            onClick = { onBookClick(item.book) },
                            onRemove = { viewModel.onRemoveBookmark(item) },
                        )
                    }
                }
            }
        }
    }

        // Snackbar host overlays the screen; the default content renders the Undo action
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(16.dp),
        )
    }
}

@Composable
private fun LibraryRow(
    item: LibraryItem,
    onClick: () -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("${LibraryTags.ROW}.${item.book.source.name}.${item.book.id}")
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
            Text(
                text = item.book.author,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            item.position?.let { position ->
                Text(
                    text = "Resume at ${formatMillis(position.positionMs)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag(LibraryTags.RESUME_INFO),
                )
            }
            if (item.isDownloaded) {
                SuggestionChip(
                    onClick = { },
                    label = { Text("Downloaded") },
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
        IconButton(onClick = onRemove, modifier = Modifier.testTag("${LibraryTags.REMOVE}.${item.book.id}")) {
            Icon(Icons.Filled.Delete, contentDescription = "Remove bookmark")
        }
    }
}

private fun formatMillis(millis: Long): String {
    val totalMinutes = TimeUnit.MILLISECONDS.toMinutes(millis)
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60
    return if (hours > 0) "%d:%02d".format(hours, minutes) else "${minutes}m"
}