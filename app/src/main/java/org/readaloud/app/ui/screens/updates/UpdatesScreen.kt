// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.updates

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.readaloud.app.R
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.UpdateEvent

object UpdatesTags {
    const val ROW = "updates.row"
    const val DISMISS = "updates.dismiss"
    const val MARK_ALL = "updates.markAll"
    const val EMPTY = "updates.empty"
    const val REASON = "updates.reason"
}

/**
 * Phase 15: the Your Updates feed. Every row carries its grounded reason (a
 * real follow, provider-scoped); tapping opens the book and marks the event
 * seen; dismissing hides it. The feed stays useful with notifications off.
 */
@Composable
fun UpdatesScreen(
    onBookClick: (org.readaloud.app.domain.model.Book) -> Unit,
    viewModel: UpdatesViewModel = hiltViewModel(),
) {
    val events by viewModel.events.collectAsStateWithLifecycle()
    val unseen by viewModel.unseenCount.collectAsStateWithLifecycle()

    Column(modifier = Modifier.fillMaxSize()) {
        if (unseen > 0) {
            TextButton(
                onClick = viewModel::markAllSeen,
                modifier = Modifier
                    .align(Alignment.End)
                    .padding(end = 8.dp)
                    .testTag(UpdatesTags.MARK_ALL),
            ) {
                Text(stringResource(R.string.updates_mark_all))
            }
        }
        if (events.isEmpty()) {
            Column(
                modifier = Modifier.fillMaxSize().padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = stringResource(R.string.updates_empty),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.testTag(UpdatesTags.EMPTY),
                )
            }
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(events, key = { it.id }) { event ->
                    UpdateRow(
                        event = event,
                        onClick = {
                            viewModel.markSeen(event.id)
                            onBookClick(
                                org.readaloud.app.domain.model.Book(
                                    id = event.bookId,
                                    source = event.bookSource,
                                    title = event.title,
                                    author = event.author.orEmpty(),
                                ),
                            )
                        },
                        onDismiss = { viewModel.dismiss(event.id) },
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun UpdateRow(
    event: UpdateEvent,
    onClick: () -> Unit,
    onDismiss: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag("${UpdatesTags.ROW}.${event.id}")
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = event.title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (event.seen) FontWeight.Normal else FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!event.author.isNullOrBlank()) {
                Text(
                    text = event.author,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // The reason is always the follow that produced it, never inferred.
            Text(
                text = "${event.reasonLabel} · ${stringResource(event.reasonType.labelRes())}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("${UpdatesTags.REASON}.${event.id}"),
            )
        }
        IconButton(
            onClick = onDismiss,
            modifier = Modifier.testTag("${UpdatesTags.DISMISS}.${event.id}"),
        ) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = stringResource(R.string.updates_dismiss),
            )
        }
    }
}

@Composable
private fun FollowEntityType.labelRes(): Int = when (this) {
    FollowEntityType.AUTHOR -> R.string.following_type_authors
    FollowEntityType.SERIES -> R.string.following_type_series
    FollowEntityType.NARRATOR -> R.string.following_type_narrators
    FollowEntityType.GENRE -> R.string.following_type_genres
    FollowEntityType.AVAILABILITY_FOUND -> R.string.following_type_availability
}