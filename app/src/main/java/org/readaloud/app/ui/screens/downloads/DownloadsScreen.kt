// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import kotlinx.coroutines.launch
import org.readaloud.app.R
import org.readaloud.app.domain.model.Book
import java.util.Locale

// Test tags follow the Phase 7 convention: screen.control
object DownloadsTags {
    const val SNACKBAR = "downloads.snackbar"
    const val ROW = "downloads.row"
    const val DELETE = "downloads.delete"
    const val PIN = "downloads.pin"
    const val STORAGE_LABEL = "downloads.storageLabel"
    const val EMPTY = "downloads.empty"
    const val PROGRESS = "downloads.progress"
    const val WORK_STATE = "downloads.workState"
    const val RETRY = "downloads.retry"
    const val CANCEL = "downloads.cancel"
    const val RECLAIMED = "downloads.reclaimed"
}

@Composable
fun DownloadsScreen(
    onBookClick: (Book) -> Unit,
    viewModel: DownloadsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    // Continue-listing removal (design 2.1): the undo snackbar host.
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val removedMessage = stringResource(R.string.home_removed)
    val undoLabel = stringResource(R.string.home_skip_undo)
    // F4.6: the reconciler's freed-space report, shown once.
    val reclaimed = state.reclaimedBytes
    val reclaimedMessage = stringResource(R.string.downloads_reclaimed, formatBytes(reclaimed ?: 0))
    LaunchedEffect(reclaimed) {
        if (reclaimed != null && reclaimed > 0) {
            snackbarHostState.showSnackbar(reclaimedMessage)
            viewModel.onReclaimedShown()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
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
                        onCancel = { viewModel.onCancelDownload(row.book) },
                        onRetry = { viewModel.onRetryDownload(row) },
                        // Design 2.1/4.2: removal offered only while the row
                        // carries an ACTIVE position (the VM join filters
                        // removedAt). The row stays listed after removal - the
                        // download remains - only the continue membership goes.
                        onRemove = if (row.hasActivePosition) {
                            {
                                viewModel.removeFromContinue(row.book)
                                scope.launch {
                                    val result = snackbarHostState.showSnackbar(
                                        message = removedMessage,
                                        actionLabel = undoLabel,
                                    )
                                    if (result == SnackbarResult.ActionPerformed) {
                                        viewModel.undoRemoval(row.book)
                                    }
                                }
                            }
                        } else {
                            null
                        },
                    )
                }
            }
        }
    }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .testTag(DownloadsTags.SNACKBAR),
        )
    }
}

@Composable
private fun DownloadRowItem(
    row: DownloadRow,
    onClick: () -> Unit,
    onDelete: () -> Unit,
    onTogglePin: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onRemove: (() -> Unit)? = null,
) {
    var removeMenuVisible by remember { mutableStateOf(false) }
    val removeLabel = stringResource(R.string.home_remove_from_continue)
    val rowModifier = Modifier
        .fillMaxWidth()
        .then(
            if (onRemove != null) {
                Modifier.combinedClickable(
                    onClick = onClick,
                    onLongClick = { removeMenuVisible = true },
                )
            } else {
                Modifier.clickable(onClick = onClick)
            },
        )
        .testTag("${DownloadsTags.ROW}.${row.book.source.name}.${row.book.id}")
        .padding(horizontal = 16.dp, vertical = 8.dp)
    val rowContent: @Composable () -> Unit = {
        Row(
            modifier = rowModifier,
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
                if (row.work == null || row.downloadedChapters > 0) {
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
                }
                if (row.isPinned) {
                    Icon(
                        imageVector = Icons.Filled.Lock,
                        contentDescription = stringResource(R.string.downloads_pinned),
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            // F4.3: the download chain's live state - progress while running
            // or queued, Retry and Cancel when it failed.
            row.work?.let { work ->
                val workKey = "${row.book.source.name}.${row.book.id}"
                if (work.failed) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .padding(top = 4.dp)
                            .testTag("${DownloadsTags.WORK_STATE}.$workKey"),
                    ) {
                        Text(
                            text = stringResource(R.string.downloads_failed),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        TextButton(
                            onClick = onRetry,
                            modifier = Modifier.testTag("${DownloadsTags.RETRY}.${row.book.id}"),
                        ) { Text(stringResource(R.string.downloads_retry)) }
                        TextButton(
                            onClick = onCancel,
                            modifier = Modifier.testTag("${DownloadsTags.CANCEL}.${row.book.id}"),
                        ) { Text(stringResource(R.string.downloads_cancel)) }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp)
                            .testTag("${DownloadsTags.WORK_STATE}.$workKey"),
                    ) {
                        Text(
                            text = if (work.progressPercent == null) {
                                stringResource(R.string.downloads_queued)
                            } else {
                                stringResource(R.string.downloads_downloading, work.progressPercent)
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )
                        LinearProgressIndicator(
                            progress = { (work.progressPercent ?: 0) / 100f },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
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
            if (row.work != null) {
                // Cancel for in-flight work; the failed row carries its own
                // Cancel next to Retry above.
                if (!row.work.failed) {
                    IconButton(onClick = onCancel, modifier = Modifier.testTag("${DownloadsTags.CANCEL}.${row.book.id}")) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.downloads_cancel),
                        )
                    }
                }
            }
            IconButton(onClick = onDelete, modifier = Modifier.testTag("${DownloadsTags.DELETE}.${row.book.id}")) {
                Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.downloads_delete))
            }
        }
    }
    if (onRemove == null) {
        rowContent()
    } else {
        val dismissState = rememberSwipeToDismissBoxState()
        SwipeToDismissBox(
            state = dismissState,
            backgroundContent = { SwipeRemoveBackground() },
            onDismiss = { onRemove() },
        ) {
            rowContent()
        }
    }
    if (onRemove != null) {
        DropdownMenu(
            expanded = removeMenuVisible,
            onDismissRequest = { removeMenuVisible = false },
        ) {
            DropdownMenuItem(
                text = { Text(removeLabel) },
                modifier = Modifier.testTag(
                    "${DownloadsTags.ROW}.${row.book.source.name}.${row.book.id}.removeMenu",
                ),
                onClick = {
                    removeMenuVisible = false
                    onRemove()
                },
            )
        }
    }
}

/** The swipe-to-dismiss reveal: a delete affordance behind the row. */
@Composable
private fun SwipeRemoveBackground() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.errorContainer),
        contentAlignment = Alignment.CenterEnd,
    ) {
        Icon(
            Icons.Filled.Delete,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.padding(end = 24.dp),
        )
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1_000_000_000L -> String.format(Locale.US, "%.1f GB", bytes / 1_000_000_000.0)
    bytes >= 1_000_000L -> String.format(Locale.US, "%.1f MB", bytes / 1_000_000.0)
    bytes >= 1_000L -> String.format(Locale.US, "%.0f KB", bytes / 1_000.0)
    else -> "$bytes B"
}