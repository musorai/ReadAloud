// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.savedsearches

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.readaloud.app.R
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.SavedSearch
import org.readaloud.app.domain.model.SavedSearchQuery
import org.readaloud.app.ui.components.GENRE_LABEL_RES

object SavedSearchesTags {
    const val ROW = "savedSearch.row"
    const val RUN = "savedSearch.run"
    const val PIN = "savedSearch.pin"
    const val DELETE = "savedSearch.delete"
    const val RENAME = "savedSearch.rename"
    const val RENAME_FIELD = "savedSearch.renameField"
    const val RENAME_CONFIRM = "savedSearch.renameConfirm"
    const val EMPTY = "savedSearch.empty"
}

/**
 * Phase 12: saved-search management, pushed from Library. Each row runs, pins
 * to Home, or deletes the saved query. Pinning surfaces the query as a Home
 * shelf; it never implies notifications.
 */
@Composable
fun SavedSearchesScreen(
    onRerun: (SavedSearchQuery) -> Unit,
    viewModel: SavedSearchesViewModel = hiltViewModel(),
) {
    val saved by viewModel.saved.collectAsStateWithLifecycle()

    if (saved.isEmpty()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = stringResource(R.string.saved_searches_empty),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.testTag(SavedSearchesTags.EMPTY),
            )
        }
        return
    }

    LazyColumn(modifier = Modifier.fillMaxSize()) {
        items(saved, key = { it.id }) { item ->
            SavedSearchRow(
                item = item,
                onRun = { onRerun(item.query) },
                onTogglePinned = { viewModel.togglePinned(item) },
                onRename = { newName -> viewModel.rename(item.id, newName) },
                onDelete = { viewModel.delete(item.id) },
            )
            HorizontalDivider()
        }
    }
}

@Composable
private fun SavedSearchRow(
    item: SavedSearch,
    onRun: () -> Unit,
    onTogglePinned: () -> Unit,
    onRename: (String) -> Unit,
    onDelete: () -> Unit,
) {
    var showRenameDialog by remember { mutableStateOf(false) }
    var renameText by remember { mutableStateOf(item.name) }

    if (showRenameDialog) {
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text(stringResource(R.string.saved_search_rename_title)) },
            text = {
                TextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    modifier = Modifier.testTag(SavedSearchesTags.RENAME_FIELD),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRenameDialog = false
                        onRename(renameText)
                    },
                    modifier = Modifier.testTag(SavedSearchesTags.RENAME_CONFIRM),
                ) {
                    Text(stringResource(R.string.common_ok))
                }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag("${SavedSearchesTags.ROW}.${item.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = item.name, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = querySummary(item.query),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(
            onClick = onRun,
            modifier = Modifier.testTag("${SavedSearchesTags.RUN}.${item.id}"),
        ) {
            Icon(
                imageVector = Icons.Filled.PlayArrow,
                contentDescription = stringResource(R.string.saved_search_run),
            )
        }
        IconButton(
            onClick = onTogglePinned,
            modifier = Modifier.testTag("${SavedSearchesTags.PIN}.${item.id}"),
        ) {
            Icon(
                imageVector = if (item.pinnedToHome) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                contentDescription = stringResource(
                    if (item.pinnedToHome) R.string.saved_search_unpin else R.string.saved_search_pin,
                ),
                tint = if (item.pinnedToHome) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(
            onClick = {
                renameText = item.name
                showRenameDialog = true
            },
            modifier = Modifier.testTag("${SavedSearchesTags.RENAME}.${item.id}"),
        ) {
            Icon(
                imageVector = Icons.Filled.Edit,
                contentDescription = stringResource(R.string.saved_search_rename),
            )
        }
        IconButton(
            onClick = onDelete,
            modifier = Modifier.testTag("${SavedSearchesTags.DELETE}.${item.id}"),
        ) {
            Icon(
                imageVector = Icons.Filled.Delete,
                contentDescription = stringResource(R.string.saved_search_delete),
            )
        }
    }
}

/** Human-readable summary of what the saved query searches for. */
@Composable
private fun querySummary(query: SavedSearchQuery): String {
    val parts = mutableListOf<String>()
    if (query.text.isNotBlank()) parts.add(query.text)
    query.source?.let { parts.add(stringResource(it.labelRes())) }
    if (query.genres.isNotEmpty()) parts.add(query.genres.joinToString())
    if (query.canonicalGenreIds.isNotEmpty()) {
        val labels = query.canonicalGenreIds.mapNotNull { id ->
            GENRE_LABEL_RES[id]?.let { stringResource(it) }
        }
        if (labels.isNotEmpty()) parts.add(labels.joinToString(", "))
    }
    return parts.joinToString(" · ")
}

private fun BookSource.labelRes(): Int = when (this) {
    BookSource.AKNINGA -> R.string.search_source_akniga
    BookSource.ABS_SERVER -> R.string.search_source_abs
    BookSource.LIBRIVOX -> R.string.search_source_librivox
    BookSource.INTERNET_ARCHIVE -> R.string.search_source_internet_archive
    BookSource.KNIGAVUHE -> R.string.search_source_knigavuhe
    BookSource.YANDEX_BOOKS -> R.string.search_source_yandex_books
    BookSource.LITRES -> R.string.search_source_litres
    BookSource.LIBRO_FM -> R.string.search_source_libro_fm
    BookSource.YOUTUBE -> R.string.search_source_youtube
}