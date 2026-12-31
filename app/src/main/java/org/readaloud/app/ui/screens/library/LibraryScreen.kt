// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import kotlinx.coroutines.launch
import org.readaloud.app.R
import org.readaloud.app.domain.model.Book
import org.readaloud.app.ui.screens.downloads.DownloadsScreen

object LibraryTags {
    const val SNACKBAR = "library.snackbar"
    const val TRASH = "library.trash"
    const val TRASH_BADGE = "library.trashBadge"
    const val ROW = "library.row"
    const val REMOVE = "library.remove"
    const val TAB_ALL = "library.tabAll"
    const val TAB_DOWNLOADED = "library.tabDownloaded"
    const val EMPTY = "library.empty"
    const val PROGRESS = "library.progress"
    const val CHAPTER_LABEL = "library.chapterLabel"
    const val DOWNLOAD_BADGE = "library.downloadBadge"
    const val SERVER_BADGE = "library.serverBadge"
    const val FOLLOWING = "library.following"
    const val SAVED_SEARCHES = "library.savedSearches"
    const val UPDATES = "library.updates"
    const val SAVED_FILTER = "library.filter.saved"
}

/**
 * Library tab: "All" = everything touched (bookmarked, in-progress, downloaded);
 * "Downloaded" = on-device management (the former Downloads screen).
 */
@Composable
fun LibraryScreen(
    onBookClick: (Book) -> Unit,
    onImportBooks: () -> Unit,
    onMyBooks: () -> Unit,
    onFollowingClick: () -> Unit = {},
    onSavedSearchesClick: () -> Unit = {},
    onUpdatesClick: () -> Unit = {},
    onTrashClick: () -> Unit = {},
    viewModel: LibraryViewModel = hiltViewModel(),
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val trashCount by viewModel.trashCount.collectAsStateWithLifecycle()
    val savedOnly by viewModel.savedOnly.collectAsStateWithLifecycle()
    // Continue-listing removal (design 2.1): LibraryScreen and DownloadsScreen
    // gain the SnackbarHost for the undo snackbar (neither had one).
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val removedMessage = stringResource(R.string.home_removed)
    val undoLabel = stringResource(R.string.home_skip_undo)

    Box(modifier = Modifier.fillMaxSize()) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TextButton(onClick = onImportBooks, modifier = Modifier.testTag("library.importBooks")) {
                Text(stringResource(R.string.library_import_books))
            }
            TextButton(onClick = onMyBooks, modifier = Modifier.testTag("library.myBooks")) {
                Text(stringResource(R.string.library_my_books))
            }
        }
        // Tabs get the full width: sharing one row with the entry buttons
        // squeezed "Downloaded" into multiple lines.
        TabRow(selectedTabIndex = selectedTab) {
            Tab(
                selected = selectedTab == 0,
                onClick = { selectedTab = 0 },
                text = { Text(stringResource(R.string.library_tab_all), maxLines = 1) },
                modifier = Modifier.testTag(LibraryTags.TAB_ALL),
            )
            Tab(
                selected = selectedTab == 1,
                onClick = { selectedTab = 1 },
                text = { Text(stringResource(R.string.library_tab_downloaded), maxLines = 1) },
                modifier = Modifier.testTag(LibraryTags.TAB_DOWNLOADED),
            )
        }
        // Phase 12 entries on their own row (pushed screens with own back
        // arrows); labels stay single-line in every locale.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(
                onClick = onFollowingClick,
                modifier = Modifier.testTag(LibraryTags.FOLLOWING),
            ) {
                Text(stringResource(R.string.library_following), maxLines = 1)
            }
            TextButton(
                onClick = onSavedSearchesClick,
                modifier = Modifier.testTag(LibraryTags.SAVED_SEARCHES),
            ) {
                Text(stringResource(R.string.saved_searches_title), maxLines = 1)
            }
            TextButton(
                onClick = onUpdatesClick,
                modifier = Modifier.testTag(LibraryTags.UPDATES),
            ) {
                Text(stringResource(R.string.library_updates), maxLines = 1)
            }
            val savedLabel = stringResource(R.string.library_saved)
            FilterChip(
                selected = savedOnly,
                onClick = viewModel::toggleSavedOnly,
                label = { Text(savedLabel, maxLines = 1) },
                modifier = Modifier
                    .testTag(LibraryTags.SAVED_FILTER)
                    .semantics { contentDescription = savedLabel },
            )
            // Trash entry (design 2.2): numeric-only badge, hidden at zero -
            // the entry row already fits three entries tightly and once
            // squeezed in another locale.
            TextButton(
                onClick = onTrashClick,
                modifier = Modifier.testTag(LibraryTags.TRASH),
            ) {
                Text(stringResource(R.string.trash_title), maxLines = 1)
                if (trashCount > 0) {
                    Text(
                        text = trashCount.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .padding(start = 4.dp)
                            .testTag(LibraryTags.TRASH_BADGE),
                    )
                }
            }
        }

        if (selectedTab == 0) {
            val rows by viewModel.rows.collectAsStateWithLifecycle()
            if (rows.isEmpty()) {
                // (empty-state branch unchanged)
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
                            onRetryServer = { viewModel.retryCopyFor(row.key) },
                            // Design 2.1: swipe-to-dismiss + long-press menu on
                            // rows with an ACTIVE saved position only (after
                            // the R2 filtering, position != null means active).
                            // Undo semantics: standard Compose replacement -
                            // only the most recent removal is snackbar-undoable.
                            onRemove = if (row.position != null) {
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
        } else {
            val jobs by viewModel.copyQueue.collectAsStateWithLifecycle()
            Column(modifier = Modifier.fillMaxSize()) {
                if (jobs.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.library_copy_jobs),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp),
                    ) {
                        items(jobs, key = { it.copy.bookKey }) { job ->
                            Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp)
                                .testTag("library.copyJob.${job.copy.bookKey}"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = job.copy.title.ifBlank { job.copy.bookKey },
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                // F4.9: the queue NAMES the failure reason,
                                // computed from the job + settings + the live
                                // network flow (Waiting for Wi-Fi included).
                                val statusText = job.labelRes
                                Text(
                                    text = stringResource(statusText),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (job.copy.status == org.readaloud.app.domain.model.CopyStatus.COPYING ||
                                job.copy.status == org.readaloud.app.domain.model.CopyStatus.UPLOAD_SENT
                            ) {
                                IconButton(
                                    onClick = { viewModel.cancelCopy(job.copy) },
                                    modifier = Modifier.testTag("library.copyJobCancel.${job.copy.bookKey}"),
                                ) {
                                    Icon(
                                        Icons.Filled.Delete,
                                        contentDescription = stringResource(R.string.abs_copy_cancel),
                                    )
                                }
                            }
                            if (job.copy.status == org.readaloud.app.domain.model.CopyStatus.COPIED ||
                                job.copy.status == org.readaloud.app.domain.model.CopyStatus.COPIED_CHAPTERS_MISSING
                            ) {
                                IconButton(
                                    // Dismiss only the local copy-outcome row; the
                                    // server item and any device download stay untouched.
                                    onClick = { viewModel.cancelCopy(job.copy) },
                                    modifier = Modifier.testTag("library.copyJobDismiss.${job.copy.bookKey}"),
                                ) {
                                    Icon(
                                        Icons.Filled.Delete,
                                        contentDescription = stringResource(R.string.updates_dismiss),
                                    )
                                }
                            }
                            if (isRetryable(job.copy.status)) {
                                IconButton(
                                    onClick = { viewModel.retryCopy(job.copy) },
                                    modifier = Modifier.testTag("library.copyJobRetry.${job.copy.bookKey}"),
                                ) {
                                    Icon(
                                        Icons.Filled.Delete,
                                        contentDescription = stringResource(R.string.library_retry),
                                    )
                                }
                            }
                        }
                        }
                    }
                    HorizontalDivider()
                }
                Box(modifier = Modifier.weight(1f)) {
                    DownloadsScreen(onBookClick = onBookClick)
                }
            }
        }
    }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .testTag(LibraryTags.SNACKBAR),
        )
    }
}

/**
 * Server badge on library rows: copying (progress dot), copied (server glyph),
 * failed (alert glyph, tap retries). Played server books carry the copied glyph
 * per the settled decision. Not the M3 Badge component (that targets navigation
 * counts); a small chip with a contentDescription for TalkBack.
 */
@Composable
private fun ServerBadge(
    row: LibraryRow,
    onRetry: () -> Unit,
) {
    val status = row.serverStatus
    val res = when {
        status == org.readaloud.app.domain.model.CopyStatus.COPYING ||
            status == org.readaloud.app.domain.model.CopyStatus.UPLOAD_SENT -> R.string.library_server_badge_copying
        status == org.readaloud.app.domain.model.CopyStatus.FAILED ||
            status == org.readaloud.app.domain.model.CopyStatus.FAILED_FORBIDDEN ||
            status == org.readaloud.app.domain.model.CopyStatus.FAILED_NOT_FOUND ||
            status == org.readaloud.app.domain.model.CopyStatus.FAILED_AUTH ||
            status == org.readaloud.app.domain.model.CopyStatus.FAILED_INCONCLUSIVE ||
            status == org.readaloud.app.domain.model.CopyStatus.FAILED_PENDING_SCAN -> R.string.library_server_badge_failed
        status == org.readaloud.app.domain.model.CopyStatus.COPIED ||
            status == org.readaloud.app.domain.model.CopyStatus.COPIED_CHAPTERS_MISSING ||
            row.isServerSource -> R.string.library_server_badge_copied
        else -> null
    } ?: return
    val desc = stringResource(res)
    val retryable = status != null && isRetryable(status)
    SuggestionChip(
        onClick = { if (retryable) onRetry() },
        label = {
            Text(
                text = stringResource(res),
                style = MaterialTheme.typography.labelSmall,
            )
        },
        modifier = Modifier
            .padding(top = 4.dp)
            .semantics { contentDescription = desc }
            .testTag("${LibraryTags.SERVER_BADGE}.${row.key}"),
    )
}

@Composable
private fun LibraryRowItem(
    row: LibraryRow,
    onClick: () -> Unit,
    onRemoveBookmark: () -> Unit,
    onRetryServer: () -> Unit,
    onRemove: (() -> Unit)? = null,
) {
    var removeMenuVisible by remember { mutableStateOf(false) }
    val removeLabel = stringResource(R.string.home_remove_from_continue)
    val rowModifier = Modifier
        .fillMaxWidth()
        .then(
            if (onRemove != null) {
                // Decision 7: the long-press menu mirrors Home; swipe stays
                // the fast path. Row click (navigation) is untouched.
                Modifier.combinedClickable(
                    onClick = onClick,
                    onLongClick = { removeMenuVisible = true },
                )
            } else {
                Modifier.clickable(onClick = onClick)
            },
        )
        .testTag("${LibraryTags.ROW}.${row.book.source.name}.${row.book.id}")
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
            ServerBadge(row = row, onRetry = onRetryServer)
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
    if (onRemove == null) {
        rowContent()
    } else {
        // Design 2.1: standard swipe-to-dismiss (either horizontal direction;
        // right-swipe is the canonical one, no custom direction gating).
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
                    "${LibraryTags.ROW}.${row.book.source.name}.${row.book.id}.removeMenu",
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