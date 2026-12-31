// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.series

import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.readaloud.app.R
import org.readaloud.app.domain.model.Book

object SeriesDetailTags {
    const val TITLE = "seriesDetail.title"
    const val KIND = "seriesDetail.kind"
    const val FOLLOW = "seriesDetail.follow"
    const val BOOK_ROW = "seriesDetail.bookRow"
    const val PROVIDER_LABEL = "seriesDetail.providerLabel"
    const val READ_ELSEWHERE = "seriesDetail.readElsewhere"
    const val FINISHED = "seriesDetail.finished"
    const val LOADING = "seriesDetail.loading"
    const val EMPTY = "seriesDetail.empty"
    const val UNSUPPORTED = "seriesDetail.unsupported"
    const val RETRY = "seriesDetail.retry"
    const val LIST = "seriesDetail.list"
    const val LOAD_MORE = "seriesDetail.loadMore"
    const val MISSING_SECTION = "seriesDetail.missingSection"
    const val MISSING_ROW = "seriesDetail.missingRow"
    const val FIND_BOOK = "seriesDetail.findBook"
}

/**
 * Phase 13 (plan Task 13.3): series detail. Ordered instalments with verbatim
 * position labels, per-recording playback state, a reversible work-level
 * "read elsewhere" mark, a provider-scoped follow, and explicitly labelled
 * Find Book rows for evidenced missing instalments.
 */
@Composable
fun SeriesDetailScreen(
    onBookClick: (Book) -> Unit,
    onFindBook: (volume: Int) -> Unit,
    originBookId: String? = null,
    onImportedBook: (String) -> Unit,
    viewModel: SeriesDetailViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    var revealedOrigin by rememberSaveable(originBookId) { mutableStateOf(false) }
    val originIndex = state.rows.indexOfFirst {
        it.book.source == viewModel.source && it.book.id == originBookId
    }
    LaunchedEffect(originIndex, state.loading, state.loadFailed) {
        if (originIndex > -1 && !revealedOrigin && !state.loading && !state.loadFailed) {
            if (originIndex > 0) {
                val headers = if (state.incomplete) 2 else 1
                listState.scrollToItem(originIndex + headers)
            }
            revealedOrigin = true
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = viewModel.seriesName,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.testTag(SeriesDetailTags.TITLE),
                )
                Text(
                    text = stringResource(R.string.following_type_series),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag(SeriesDetailTags.KIND),
                )
            }
            IconButton(
                onClick = viewModel::toggleFollow,
                modifier = Modifier.testTag(SeriesDetailTags.FOLLOW),
            ) {
                Icon(
                    imageVector = if (state.isFollowed) Icons.Filled.Star else Icons.Outlined.StarBorder,
                    contentDescription = stringResource(
                        if (state.isFollowed) R.string.detail_unfollow else R.string.detail_follow,
                    ),
                    tint = if (state.isFollowed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        when {
            state.loading -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.testTag(SeriesDetailTags.LOADING))
                }
            }

            state.unsupported -> {
                Text(
                    text = stringResource(R.string.entity_unsupported),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                        .padding(16.dp)
                        .testTag(SeriesDetailTags.UNSUPPORTED),
                )
            }

            state.loadFailed -> {
                // F5 review fix 4: a failed listing is a NAMED error, never
                // an empty series; F8.8 (M48): the error recovers - Retry.
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp)
                        .testTag("seriesDetail.loadFailed"),
                ) {
                    Text(
                        text = stringResource(R.string.series_load_failed),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Button(
                        onClick = viewModel::retry,
                        modifier = Modifier
                            .padding(top = 12.dp)
                            .testTag(SeriesDetailTags.RETRY),
                    ) {
                        Text(stringResource(R.string.common_retry))
                    }
                }
            }

            else -> {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().testTag(SeriesDetailTags.LIST),
                ) {
                    if (state.rows.isNotEmpty()) item(key = "progress") {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                            val finished = state.rows.count { it.isFinished || it.readElsewhere }
                            Text(stringResource(R.string.series_known_progress, finished, state.rows.size))
                            if (state.separateProviderOrder) {
                                Text(
                                    stringResource(R.string.series_separate_provider_order),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            TextButton(onClick = viewModel::toggleHomeVisibility) {
                                Text(stringResource(if (state.hiddenOnHome) R.string.series_restore_home else R.string.series_hide_home))
                            }
                            if (state.canCompareProvider) {
                                TextButton(onClick = viewModel::compareProvider, enabled = !state.checkingProvider) {
                                    Text(stringResource(
                                        if (state.checkingProvider) R.string.series_checking_other_catalogue
                                        else R.string.series_check_other_catalogue,
                                    ))
                                }
                                if (state.partnerUnverified) {
                                    Text(stringResource(R.string.series_partner_unverified))
                                }
                            }
                            state.personalSeries.forEach { option ->
                                TextButton(
                                    onClick = { viewModel.comparePersonalSeries(option) },
                                    enabled = !state.checkingProvider,
                                ) {
                                    Text(stringResource(R.string.series_compare_personal, option.seriesName.orEmpty()))
                                }
                            }
                            if (state.personalComparisonFailed) {
                                Text(stringResource(R.string.series_personal_comparison_failed))
                            }
                            val active = state.activeBook
                            val gap = state.nextGap
                            val first = state.firstKnownMainBook
                            val next = state.nextBook
                            when {
                                active != null -> Button(onClick = { onBookClick(active) }) {
                                    Text(stringResource(R.string.series_view_current))
                                }
                                gap != null -> Button(onClick = { onFindBook(gap) }) {
                                    Text(stringResource(R.string.series_fill_specific_gap, gap))
                                }
                                first != null -> Button(onClick = { onBookClick(first) }) {
                                    Text(stringResource(R.string.series_start_first))
                                }
                                next != null -> Button(onClick = { onBookClick(next) }) {
                                    Text(
                                        stringResource(
                                            if (state.nextBookFillsGap) R.string.series_fill_known_gap else R.string.series_up_next,
                                            next.title,
                                        ),
                                    )
                                }
                                finished == state.rows.size && state.nextPage == null &&
                                    !state.incomplete && !state.separateProviderOrder && state.importedRows.isEmpty() ->
                                    Text(stringResource(R.string.series_all_known_finished))
                            }
                        }
                    }
                    if (state.incomplete) {
                        // Review round 4, item 8: the listing omitted
                        // unvalidated candidates - the series page says so.
                        item(key = "incomplete") {
                            Text(
                                text = stringResource(R.string.entity_incomplete_note),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .padding(horizontal = 16.dp, vertical = 4.dp)
                                    .testTag("seriesDetail.incomplete"),
                            )
                        }
                    }
                    // K3 (provider design 4): a merged listing labels every
                    // row with its provider; a single-provider list keeps its
                    // existing look.
                    val multiSource = state.rows.map { it.book.source }.distinct().size > 1
                    items(state.rows, key = { "${it.book.source.name}:${it.book.id}" }) { row ->
                        SeriesBookRow(
                            multiSource = multiSource,
                            row = row,
                            isOrigin = row.book.source == viewModel.source && row.book.id == originBookId,
                            onClick = { onBookClick(row.book) },
                            onToggleReadElsewhere = { viewModel.toggleReadElsewhere(row.book) },
                        )
                        HorizontalDivider()
                    }
                    if (state.importedRows.isNotEmpty()) {
                        item(key = "imported_header") {
                            Text(
                                stringResource(R.string.series_imported_books),
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            )
                        }
                        items(state.importedRows, key = { "import:${it.key.routeId}" }) { holding ->
                            TextButton(
                                onClick = { onImportedBook(holding.key.routeId) },
                                modifier = Modifier.fillMaxWidth().testTag("seriesDetail.import.${holding.key.routeId}"),
                            ) {
                                Text(
                                    listOf(holding.book.seriesPosition, holding.book.title)
                                        .filter(String::isNotBlank).joinToString(" · "),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                    if (state.nextPage != null) {
                        item(key = "load_more") {
                            if (state.loadingMore) {
                                CircularProgressIndicator(Modifier.padding(16.dp))
                            } else {
                                OutlinedButton(
                                    onClick = viewModel::loadMore,
                                    modifier = Modifier.padding(16.dp).testTag(SeriesDetailTags.LOAD_MORE),
                                ) {
                                    Text(stringResource(if (state.moreFailed) R.string.common_retry else R.string.discover_load_more))
                                }
                            }
                        }
                    }
                    if (state.missingVolumes.isNotEmpty()) {
                        item(key = "missing_header") {
                            Text(
                                text = stringResource(R.string.series_missing_header),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, top = 16.dp, bottom = 4.dp)
                                    .testTag(SeriesDetailTags.MISSING_SECTION),
                            )
                        }
                        items(state.missingVolumes) { volume ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp)
                                    .testTag("${SeriesDetailTags.MISSING_ROW}.$volume"),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(R.string.series_missing_volume, volume),
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                )
                                Button(
                                    onClick = { onFindBook(volume) },
                                    modifier = Modifier.testTag("${SeriesDetailTags.FIND_BOOK}.$volume"),
                                ) {
                                    Text(stringResource(R.string.series_find_book))
                                }
                            }
                        }
                    }
                    if (state.rows.isEmpty() && state.importedRows.isEmpty() && state.missingVolumes.isEmpty()) {
                        item(key = "empty") {
                            Text(
                                text = stringResource(R.string.entity_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier
                                    .padding(16.dp)
                                    .testTag(SeriesDetailTags.EMPTY),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SeriesBookRow(
    row: SeriesRow,
    multiSource: Boolean = false,
    isOrigin: Boolean,
    onClick: () -> Unit,
    onToggleReadElsewhere: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (isOrigin) {
                    Modifier.background(MaterialTheme.colorScheme.secondaryContainer).semantics { selected = true }
                } else Modifier,
            )
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag("${SeriesDetailTags.BOOK_ROW}.${row.book.source.name}.${row.book.id}")
            .clickable(onClick = onClick),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    // The provider's own sequence label, verbatim ("1.5" stays
                    // "1.5"); a missing label stays missing.
                    text = row.positionLabel?.let { "$it · ${row.book.title}" } ?: row.book.title,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (row.book.author.isNotBlank()) {
                    Text(
                        text = row.book.author,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                org.readaloud.app.ui.components.CompactPublishedRating(
                    rating = org.readaloud.app.ui.components.bookAttributedRating(
                        row.book,
                        stringResource(
                            org.readaloud.app.ui.screens.search.sourceLabelRes(row.book.source),
                        ),
                    ),
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
                if (multiSource) {
                    // Provenance on merged listings: the row's provider,
                    // labelled (design 4: never imply a similarly named
                    // provider is the same identity).
                    Text(
                        text = stringResource(
                            org.readaloud.app.ui.screens.search.sourceLabelRes(row.book.source),
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag(
                            "${SeriesDetailTags.PROVIDER_LABEL}.${row.book.source.name}.${row.book.id}",
                        ),
                    )
                }
            }
            if (row.isFinished) {
                Text(
                    text = stringResource(R.string.series_finished),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("${SeriesDetailTags.FINISHED}.${row.book.id}"),
                )
            }
        }
        if (row.progressFraction != null && !row.isFinished) {
            LinearProgressIndicator(
                progress = { row.progressFraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
            )
        }
        Text(
            text = if (row.readElsewhere) {
                stringResource(R.string.series_read_elsewhere_on)
            } else {
                stringResource(R.string.series_read_elsewhere_off)
            },
            style = MaterialTheme.typography.labelMedium,
            color = if (row.readElsewhere) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier
                .padding(top = 4.dp)
                .clickable(onClick = onToggleReadElsewhere)
                .testTag("${SeriesDetailTags.READ_ELSEWHERE}.${row.book.id}"),
        )
    }
}