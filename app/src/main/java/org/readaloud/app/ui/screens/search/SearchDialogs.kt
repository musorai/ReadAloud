// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.R

/**
 * Convenience language set for the transient language facet (design 5.3);
 * the stored listening languages remain the PREFERRED default.
 */
internal val DISCOVER_LANGUAGES: List<Pair<String, String>> = listOf(
    "en" to "English",
    "de" to "Deutsch",
    "fr" to "Français",
    "ru" to "Русский",
    "es" to "Español",
)

/**
 * Exhaustive by design (review finding 4): an `else -> LibriVox` branch would
 * silently mislabel a new source in the facet dialog, the failure banner and
 * the available-recordings rows. A new BookSource breaks compilation here.
 */
internal fun sourceLabelRes(source: BookSource): Int = when (source) {
    BookSource.AKNINGA -> R.string.search_source_akniga
    BookSource.ABS_SERVER -> R.string.search_source_abs
    BookSource.INTERNET_ARCHIVE -> R.string.search_source_internet_archive
    BookSource.LIBRIVOX -> R.string.search_source_librivox
    BookSource.KNIGAVUHE -> R.string.search_source_knigavuhe
    BookSource.YANDEX_BOOKS -> R.string.search_source_yandex_books
    BookSource.LIBRO_FM -> R.string.search_source_libro_fm
    BookSource.LITRES -> R.string.search_source_litres
    BookSource.YOUTUBE -> R.string.search_source_youtube
}

@Composable
internal fun SourceScopeDialog(
    state: SearchUiState,
    viewModel: SearchViewModel,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.discover_source_dialog_title)) },
        text = {
            Column {
                state.enabledSources.forEach { source ->
                    val included = state.sourceScope.isEmpty() || source in state.sourceScope
                    FilterChip(
                        selected = included,
                        onClick = { viewModel.onSourceScopeToggled(source, !included) },
                        label = { Text(stringResource(sourceLabelRes(source)), maxLines = 1) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp)
                            .testTag("${SearchTags.SOURCE_TOGGLE}.${source.name}"),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    viewModel.onSourceScopeReset()
                    onDismiss()
                },
                modifier = Modifier.testTag(SearchTags.SOURCE_RESET),
            ) {
                Text(stringResource(R.string.discover_reset))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.discover_done)) }
        },
        modifier = Modifier.testTag(SearchTags.SOURCE_DIALOG),
    )
}

@Composable
internal fun LanguageFacetDialog(
    state: SearchUiState,
    viewModel: SearchViewModel,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.discover_language_dialog_title)) },
        text = {
            Column {
                FilterChip(
                    selected = state.languageMode == LanguageFacetMode.ALL,
                    onClick = { viewModel.onLanguageFacetChanged(LanguageFacetMode.ALL) },
                    label = { Text(stringResource(R.string.discover_languages_all)) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp)
                        .testTag("${SearchTags.LANGUAGE_TOGGLE}.all"),
                )
                FilterChip(
                    selected = state.languageMode == LanguageFacetMode.PREFERRED,
                    onClick = { viewModel.onLanguageFacetChanged(LanguageFacetMode.PREFERRED) },
                    label = { Text(stringResource(R.string.discover_languages_preferred)) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp)
                        .testTag("${SearchTags.LANGUAGE_TOGGLE}.preferred"),
                )
                DISCOVER_LANGUAGES.forEach { (tag, label) ->
                    val selected = state.languageMode == LanguageFacetMode.SELECTED &&
                        tag in state.languageSelected
                    FilterChip(
                        selected = selected,
                        onClick = {
                            val current = if (state.languageMode == LanguageFacetMode.SELECTED) {
                                state.languageSelected
                            } else {
                                emptyList()
                            }
                            val updated = if (tag in current) current - tag else current + tag
                            if (updated.isEmpty()) {
                                viewModel.onLanguageFacetChanged(LanguageFacetMode.PREFERRED)
                            } else {
                                viewModel.onLanguageFacetChanged(LanguageFacetMode.SELECTED, updated)
                            }
                        },
                        label = { Text(label, maxLines = 1) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp)
                            .testTag("${SearchTags.LANGUAGE_TOGGLE}.$tag"),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.discover_done)) }
        },
        modifier = Modifier.testTag(SearchTags.LANGUAGE_DIALOG),
    )
}

/**
 * Expanded discovery consent dialogs (design 5.4, owner decision 2026-12-07:
 * per-query consent): the one-time disclosure on first use, and the explicit
 * scope confirmation when the current scope is personal-only. Dismissing
 * either keeps the listener on available-only results.
 */
@Composable
internal fun ExpansionDialogs(state: SearchUiState, viewModel: SearchViewModel) {
    if (state.showExpansionDisclosure) {
        AlertDialog(
            onDismissRequest = viewModel::onExpansionDisclosureDismiss,
            title = { Text(stringResource(R.string.discover_disclosure_title)) },
            text = { Text(stringResource(R.string.discover_disclosure_body)) },
            confirmButton = {
                TextButton(
                    onClick = viewModel::onExpansionDisclosureAccept,
                    modifier = Modifier.testTag(SearchTags.DISCLOSURE_ACCEPT),
                ) {
                    Text(stringResource(R.string.discover_disclosure_accept))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = viewModel::onExpansionDisclosureDismiss,
                    modifier = Modifier.testTag(SearchTags.DISCLOSURE_DISMISS),
                ) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
            modifier = Modifier.testTag(SearchTags.DISCLOSURE_DIALOG),
        )
    }
    if (state.showPrivateScopeConfirm) {
        AlertDialog(
            onDismissRequest = viewModel::onPrivateScopeDismiss,
            title = { Text(stringResource(R.string.discover_private_confirm_title)) },
            text = { Text(stringResource(R.string.discover_private_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = viewModel::onPrivateScopeConfirm,
                    modifier = Modifier.testTag(SearchTags.PRIVATE_ACCEPT),
                ) {
                    Text(stringResource(R.string.discover_expand_action))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = viewModel::onPrivateScopeDismiss,
                    modifier = Modifier.testTag(SearchTags.PRIVATE_DISMISS),
                ) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
            modifier = Modifier.testTag(SearchTags.PRIVATE_DIALOG),
        )
    }
}
