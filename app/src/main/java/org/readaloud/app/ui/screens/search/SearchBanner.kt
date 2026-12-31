// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.search

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.readaloud.app.domain.model.SourceStatus
import org.readaloud.app.R

/**
 * Federated coverage banner (design 5.3/7.3): a scoped-to-disabled query is
 * explained with a manage-sources action; partial results say how many
 * sources were searched and which were unavailable, with retry; a genre the
 * sources cannot filter carries an honest coverage note. Empty never
 * masquerades as complete.
 */
@Composable
internal fun FederatedBanner(
    state: SearchUiState,
    onRetry: () -> Unit,
    onManageSources: () -> Unit,
) {
    if (state.scopeNote != null || state.zeroSourcesEnabled) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(
                    if (state.zeroSourcesEnabled) R.string.search_no_sources else R.string.discover_scope_note,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .weight(1f)
                    .testTag(if (state.zeroSourcesEnabled) SearchTags.NO_SOURCES else SearchTags.SCOPE_NOTE),
            )
            TextButton(
                onClick = onManageSources,
                modifier = Modifier.testTag(SearchTags.MANAGE_SOURCES),
            ) {
                Text(stringResource(R.string.discover_manage_sources))
            }
        }
        return
    }
    val failures = state.outcomes.filter {
        it.status == SourceStatus.FAILED ||
            it.status == SourceStatus.TIMED_OUT ||
            it.status == SourceStatus.OFFLINE ||
            it.status == SourceStatus.RATE_LIMITED
    }
    val genreCoverage = state.coverageNote == "genre-coverage" && failures.isEmpty()
    if (failures.isEmpty() && !genreCoverage && !state.localFacetCoverage &&
        !state.resultsCached && !state.resultsFromCache && !state.partialSources
    ) return
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        if (genreCoverage) {
            Text(
                text = stringResource(R.string.discover_genre_coverage),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(SearchTags.COVERAGE_NOTE),
            )
        }
        if (state.localFacetCoverage) {
            Text(
                text = stringResource(R.string.discover_local_coverage),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("${SearchTags.COVERAGE_NOTE}.local"),
            )
        }
        if (state.resultsCached) {
            // Offline honesty (design 7.4): cached results are marked, never
            // labelled confirmed live.
            Text(
                text = stringResource(R.string.discover_cached_results),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(SearchTags.CACHE_NOTE),
            )
        }
        if (state.resultsFromCache && !state.resultsCached) {
            // F5 review fix 2: cache hits while ONLINE are their own note -
            // the cached flag claimed the device was offline.
            Text(
                text = stringResource(R.string.discover_from_cache_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("${SearchTags.CACHE_NOTE}.online"),
            )
        }
        if (!state.pageComplete) {
            // B3 streaming + review round: the in-progress line stays up for
            // the WHOLE page run - including the gap between the last source
            // and the entity fan-out, when pendingSources is momentarily
            // empty (neutral wording then).
            val text = if (state.pendingSources.isEmpty()) {
                stringResource(R.string.search_still_searching)
            } else {
                val pending = state.pendingSources.map { stringResource(sourceLabelRes(it)) }
                stringResource(R.string.search_pending_sources, pending.joinToString(", "))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("${SearchTags.COVERAGE_NOTE}.pending"),
            )
        }
        if (state.partialSources) {
            // F5 review fix 8: a source's partial page says so.
            Text(
                text = stringResource(R.string.discover_partial_sources),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("${SearchTags.COVERAGE_NOTE}.partial"),
            )
        }
        if (failures.isNotEmpty()) {
            // Review A4: EVERY status carries its own wording (timeout,
            // unavailable, needs a connection, rate limiting) - one line per
            // failing source, no duplicate rate-limiting block.
            // Review B7: every outcome renders through
            // sourceOutcomeNoteRes - RATE_LIMITED sources carry their own
            // wording WITH the source name, once per source.
            failures.forEach { failure ->
                val label = stringResource(sourceLabelRes(failure.source))
                Text(
                    text = stringResource(sourceOutcomeNoteRes(failure.status), label),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag(
                        "${SearchTags.COVERAGE_NOTE}.outcome.${failure.source.name}",
                    ),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(
                        R.string.discover_partial,
                        state.outcomes.count { it.status == SourceStatus.OK },
                        state.outcomes.size,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .weight(1f)
                        .testTag(SearchTags.PARTIAL_BANNER),
                )
                TextButton(
                    onClick = onRetry,
                    modifier = Modifier.testTag(SearchTags.PARTIAL_RETRY),
                ) {
                    Text(stringResource(R.string.search_retry))
                }
            }
        }
    }
}

/** Review A4: the per-source outcome wording for EVERY status. */
internal fun sourceOutcomeNoteRes(status: SourceStatus): Int = when (status) {
    SourceStatus.TIMED_OUT -> R.string.source_timed_out_note
    SourceStatus.RATE_LIMITED -> R.string.source_rate_limited_note
    SourceStatus.OFFLINE -> R.string.source_needs_connection_note
    else -> R.string.source_unavailable_note
}
