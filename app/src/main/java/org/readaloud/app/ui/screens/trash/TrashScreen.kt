// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.trash

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Undo
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import org.readaloud.app.R
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.ContinueItem
import org.readaloud.app.ui.screens.search.sourceLabelRes

// Test tags follow the screen.control convention.
object TrashTags {
    const val ROW = "trash.row"
    const val RESTORE = "trash.restore"
    const val DELETE = "trash.delete"
    const val META = "trash.meta"
    const val SOURCE = "trash.source"
    const val EMPTY = "trash.empty"
    const val EMPTY_TRASH = "trash.emptyTrash"
    const val COUNT = "trash.count"
    const val SNACKBAR = "trash.snackbar"
    const val DELETE_CONFIRM = "trash.deleteConfirm"
    const val EMPTY_CONFIRM = "trash.emptyConfirm"
}

/**
 * The trash (continue-listing removal design 2.2): removed books with their
 * saved position, LIVE progress, source/recording identity and removal time.
 * Tapping a row opens the book detail - the play affordance for exactly the
 * books the trash exists for (playing from the detail restores via the R1
 * choke point). Per-book restore / permanent delete, plus empty trash; both
 * destructive paths confirm with the irreversibility wording (decision 6 adds
 * the session-holds block and the kept-report).
 */
@Composable
fun TrashScreen(
    onBookClick: (Book) -> Unit,
    viewModel: TrashViewModel = hiltViewModel(),
) {
    val items by viewModel.items.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var pendingDelete by remember { mutableStateOf<ContinueItem?>(null) }
    var confirmEmpty by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val blockedMessage = stringResource(R.string.trash_blocked)
    val keptNotice = stringResource(R.string.trash_kept_notice)

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // The badge counts position rows, matching the list (finding 16).
                Text(
                    text = stringResource(R.string.trash_count, items.size),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .weight(1f)
                        .testTag(TrashTags.COUNT),
                )
                if (items.isNotEmpty()) {
                    Button(
                        onClick = { confirmEmpty = true },
                        modifier = Modifier.testTag(TrashTags.EMPTY_TRASH),
                    ) {
                        Text(stringResource(R.string.trash_empty_trash), maxLines = 1)
                    }
                }
            }
            if (items.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(R.string.trash_empty),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.testTag(TrashTags.EMPTY),
                    )
                }
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(items, key = { "${it.book.source.name}:${it.book.id}" }) { item ->
                        TrashRowItem(
                            item = item,
                            onClick = { onBookClick(item.book) },
                            onRestore = { viewModel.restore(item.book) },
                            onDelete = { pendingDelete = item },
                        )
                    }
                }
            }
        }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .testTag(TrashTags.SNACKBAR),
        )
    }

    // Per-book permanent deletion: irreversibility confirmation (no undo).
    pendingDelete?.let { item ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.trash_delete_confirm_title)) },
            text = { Text(stringResource(R.string.trash_delete_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDelete = null
                        if (viewModel.deletePermanently(item.book)) {
                            // Decision 6: the loaded session's book is blocked
                            // with a message; the snackbar carries it.
                            scope.launch { snackbarHostState.showSnackbar(blockedMessage) }
                        }
                    },
                    modifier = Modifier.testTag(TrashTags.DELETE_CONFIRM),
                ) {
                    Text(stringResource(R.string.trash_delete_permanently))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text(stringResource(R.string.trash_cancel))
                }
            },
        )
    }

    // Empty trash: states the count AND, when the session's book is kept,
    // that it was kept (decision 6 wording: "still loaded in the player").
    if (confirmEmpty) {
        val held = items.firstOrNull { viewModel.isSessionHeld(it.book) }
        val body = if (held != null) {
            pluralStringResource(R.plurals.trash_empty_confirm_count, items.size - 1, items.size - 1) +
                "\n" + keptNotice
        } else {
            pluralStringResource(R.plurals.trash_empty_confirm_count, items.size, items.size)
        }
        AlertDialog(
            onDismissRequest = { confirmEmpty = false },
            title = { Text(stringResource(R.string.trash_empty_trash)) },
            text = { Text(body) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmEmpty = false
                        val kept = viewModel.emptyTrash()
                        if (kept != null) {
                            scope.launch { snackbarHostState.showSnackbar(keptNotice) }
                        }
                    },
                    modifier = Modifier.testTag(TrashTags.EMPTY_CONFIRM),
                ) {
                    Text(stringResource(R.string.trash_empty_trash))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmEmpty = false }) {
                    Text(stringResource(R.string.trash_cancel))
                }
            },
        )
    }
}

@Composable
private fun TrashRowItem(
    item: ContinueItem,
    onClick: () -> Unit,
    onRestore: () -> Unit,
    onDelete: () -> Unit,
) {
    val rowTag = "${TrashTags.ROW}.${item.book.source.name}.${item.book.id}"
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .testTag(rowTag)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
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
            // Source/recording identity: positions are per recording.
            Text(
                text = stringResource(sourceLabelRes(item.book.source)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                modifier = Modifier.testTag("$rowTag.${TrashTags.SOURCE}"),
            )
            // Live progress + removal time.
            val fraction = item.progressFraction
            Text(
                text = buildString {
                    if (fraction != null) {
                        append("${(fraction * 100).roundToInt()}%")
                        append(" · ")
                    }
                    append(
                        stringResource(
                            R.string.trash_removed_at,
                            DateFormat.getDateInstance(DateFormat.MEDIUM)
                                .format(Date(item.position.removedAt ?: 0L)),
                        ),
                    )
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.testTag("$rowTag.${TrashTags.META}"),
            )
            if (fraction != null) {
                LinearProgressIndicator(
                    progress = { fraction.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                )
            }
        }
        IconButton(
            onClick = onRestore,
            modifier = Modifier.testTag("$rowTag.${TrashTags.RESTORE}"),
        ) {
            Icon(
                Icons.Filled.Undo,
                contentDescription = stringResource(R.string.trash_restore),
            )
        }
        IconButton(
            onClick = onDelete,
            modifier = Modifier.testTag("$rowTag.${TrashTags.DELETE}"),
        ) {
            Icon(
                Icons.Filled.Delete,
                contentDescription = stringResource(R.string.trash_delete_permanently),
            )
        }
    }
}