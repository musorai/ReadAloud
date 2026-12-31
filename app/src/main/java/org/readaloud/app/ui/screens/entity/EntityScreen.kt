// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.entity

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.readaloud.app.R
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource

object EntityTags {
    const val TITLE = "entity.title"
    const val KIND = "entity.kind"
    const val FOLLOW = "entity.follow"
    const val BOOK_ROW = "entity.bookRow"
    const val LOADING = "entity.loading"
    const val EMPTY = "entity.empty"
    const val UNSUPPORTED = "entity.unsupported"
    const val SERIES_SECTION = "entity.seriesSection"
    const val SERIES_ROW = "entity.seriesRow"
}

/**
 * Phase 12: entity page (product doc section 4.1/4.3). Header carries the
 * entity name and its provider-scoped follow toggle; the list shows the books
 * the source itself attributes to this entity.
 *
 * Layout (F7.9, M37): the header and the series rows live INSIDE the
 * LazyColumn like on the Discover screen, so the whole page scrolls as one
 * list. All test tags are unchanged.
 */
@Composable
fun EntityScreen(
    onBookClick: (Book) -> Unit,
    onSeriesClick: (source: BookSource, seriesId: String, seriesName: String) -> Unit = { _, _, _ -> },
    viewModel: EntityViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LazyColumn(modifier = Modifier.fillMaxSize()) {
        item(key = "header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = viewModel.name,
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.testTag(EntityTags.TITLE),
                    )
                    Text(
                        text = stringResource(viewModel.kind.labelRes()),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag(EntityTags.KIND),
                    )
                }
                IconButton(
                    onClick = viewModel::toggleFollow,
                    modifier = Modifier.testTag(EntityTags.FOLLOW),
                ) {
                    Icon(
                        imageVector = if (state.isFollowed) Icons.Filled.Star else Icons.Outlined.StarBorder,
                        contentDescription = stringResource(
                            if (state.isFollowed) R.string.detail_unfollow else R.string.detail_follow,
                        ),
                        tint = if (state.isFollowed) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
        }

        when {
            state.loading -> {
                item(key = "loading") {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.testTag(EntityTags.LOADING))
                    }
                }
            }

            state.unsupported -> {
                item(key = "unsupported") {
                    Text(
                        text = stringResource(R.string.entity_unsupported),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier
                            .padding(16.dp)
                            .testTag(EntityTags.UNSUPPORTED),
                    )
                }
            }

            state.loadFailed -> {
                // F5 review fix 4: a dead page is an error the screen names,
                // never an empty list that reads as "nothing here".
                item(key = "loadFailed") {
                    Text(
                        text = stringResource(R.string.entity_load_failed),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .padding(16.dp)
                            .testTag("entity.loadFailed"),
                    )
                }
            }

            state.books.isEmpty() -> {
                item(key = "empty") {
                    Text(
                        text = stringResource(R.string.entity_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier
                            .padding(16.dp)
                            .testTag(EntityTags.EMPTY),
                    )
                }
            }

            else -> {
                if (state.incomplete) {
                    // Review round 3, m3: the page omitted unvalidated
                    // candidates - the omission is on the screen, the list
                    // never reads as the complete listing.
                    item(key = "incomplete") {
                        Text(
                            text = stringResource(R.string.entity_incomplete_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .padding(horizontal = 16.dp, vertical = 4.dp)
                                .testTag("entity.incomplete"),
                        )
                    }
                }
                // Series exposure (design 6) on author pages: the series the
                // provider attributes to these books. A row without a series
                // identity is a label, never a link to an invented page.
                if (viewModel.kind == org.readaloud.app.domain.model.EntityPageKind.AUTHOR &&
                    state.series.isNotEmpty()
                ) {
                    item(key = "series_header") {
                        Text(
                            text = stringResource(R.string.entity_series),
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                                .testTag(EntityTags.SERIES_SECTION),
                        )
                    }
                    items(
                        items = state.series,
                        key = { "series:${it.source.name}:${it.seriesId ?: it.name}" },
                    ) { entry ->
                        val rowModifier = if (entry.seriesId != null) {
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                                .testTag(
                                    "${EntityTags.SERIES_ROW}.${entry.source.name}.${entry.seriesId}",
                                )
                                .clickable {
                                    onSeriesClick(entry.source, entry.seriesId!!, entry.name)
                                }
                        } else {
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                                .testTag(
                                    "${EntityTags.SERIES_ROW}.${entry.source.name}.${entry.name}",
                                )
                        }
                        Row(modifier = rowModifier) {
                            Text(
                                text = entry.name,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = stringResource(R.string.entity_series_count, entry.count),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    item(key = "series_divider") { HorizontalDivider() }
                }
                items(state.books, key = { "${it.source.name}:${it.id}" }) { book ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                            .testTag("${EntityTags.BOOK_ROW}.${book.source.name}.${book.id}")
                            .clickable { onBookClick(book) },
                    ) {
                        Text(
                            // Series pages show the provider's own sequence
                            // label verbatim ("1.5" stays "1.5"); no row ever
                            // invents a position.
                            text = book.seriesPosition?.let { "$it · ${book.title}" } ?: book.title,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (book.author.isNotBlank()) {
                            Text(
                                text = book.author,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        org.readaloud.app.ui.components.CompactPublishedRating(
                            rating = org.readaloud.app.ui.components.bookAttributedRating(
                                book,
                                stringResource(org.readaloud.app.ui.screens.search.sourceLabelRes(book.source)),
                            ),
                            fontSize = 11.sp,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}

private fun org.readaloud.app.domain.model.EntityPageKind.labelRes(): Int = when (this) {
    org.readaloud.app.domain.model.EntityPageKind.AUTHOR -> R.string.following_type_authors
    org.readaloud.app.domain.model.EntityPageKind.SERIES -> R.string.following_type_series
    org.readaloud.app.domain.model.EntityPageKind.NARRATOR -> R.string.following_type_narrators
    org.readaloud.app.domain.model.EntityPageKind.GENRE -> R.string.following_type_genres
}
