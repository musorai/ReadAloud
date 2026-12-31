// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.readaloud.app.domain.model.DiscoverySort
import org.readaloud.app.domain.model.DurationFacet
import org.readaloud.app.domain.model.ListeningFacet
import org.readaloud.app.domain.model.NarrationType
import org.readaloud.app.R

/**
 * Facet chips: source scope and language, visible and resettable (design 5.3).
 * The advanced sheet and the two facet dialogs hang off this row.
 */
@Composable
internal fun FacetChipRow(state: SearchUiState, viewModel: SearchViewModel) {
    var showSources by remember { mutableStateOf(false) }
    var showLanguages by remember { mutableStateOf(false) }
    var showFilterSheet by remember { mutableStateOf(false) }
    val facetCount = state.activeFacetCount()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(
            selected = state.sourceScope.isNotEmpty(),
            enabled = !state.privateOrigin,
            onClick = { showSources = true },
            label = {
                Text(
                    text = when {
                        state.sourceScope.isEmpty() ->
                            stringResource(R.string.discover_filter_sources_all)
                        state.sourceScope.size == 1 ->
                            stringResource(sourceLabelRes(state.sourceScope[0]))
                        else ->
                            stringResource(R.string.discover_filter_sources_n, state.sourceScope.size)
                    },
                    maxLines = 1,
                )
            },
            modifier = Modifier.testTag(SearchTags.FILTER_SOURCES),
        )
        FilterChip(
            selected = state.languageMode != LanguageFacetMode.PREFERRED,
            onClick = { showLanguages = true },
            label = {
                Text(
                    text = stringResource(
                        if (state.languageMode == LanguageFacetMode.ALL) {
                            R.string.discover_languages_all
                        } else {
                            R.string.discover_filter_languages
                        },
                    ),
                    maxLines = 1,
                )
            },
            modifier = Modifier.testTag(SearchTags.FILTER_LANGUAGES),
        )
        // Advanced facets + sort live in the sheet; the chip carries the count
        // so active filters are always visible (design 5.3).
        FilterChip(
            selected = facetCount > 0,
            onClick = { showFilterSheet = true },
            label = {
                Text(
                    text = if (facetCount > 0) {
                        stringResource(R.string.discover_filters_n, facetCount)
                    } else {
                        stringResource(R.string.discover_filters)
                    },
                    maxLines = 1,
                )
            },
            modifier = Modifier.testTag(SearchTags.FILTER_ADVANCED),
        )
    }
    if (showFilterSheet) {
        FilterSheet(
            state = state,
            viewModel = viewModel,
            onDismiss = { showFilterSheet = false },
            onBrowseCategories = null,
        )
    }
    if (showSources) {
        SourceScopeDialog(state = state, viewModel = viewModel, onDismiss = { showSources = false })
    }
    if (showLanguages) {
        LanguageFacetDialog(state = state, viewModel = viewModel, onDismiss = { showLanguages = false })
    }
}

/**
 * Filter sheet: sort, narration, duration, listening-status, language,
 * discovery mode and IA audio-type facets plus a Browse categories action.
 * Raw provider genre tokens are never offered here (category browsing uses
 * canonical IDs through the category directory). Clear resets every facet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FilterSheet(
    state: SearchUiState,
    viewModel: SearchViewModel,
    onDismiss: () -> Unit,
    onBrowseCategories: (() -> Unit)? = null,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(SearchTags.FILTER_SHEET),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
        ) {
            SheetSection(R.string.discover_sort)
            ChipWrapRow {
                DiscoverySort.entries.forEach { sort ->
                    FilterChip(
                        selected = state.sortFacet == sort,
                        onClick = { viewModel.onSortFacetChanged(sort) },
                        label = { Text(stringResource(sort.facetLabelRes()), maxLines = 1) },
                        modifier = Modifier.testTag("${SearchTags.SORT_CHIP}.${sort.name}"),
                    )
                }
            }
            SheetSection(R.string.discover_narration_facet)
            ChipWrapRow {
                FilterChip(
                    selected = state.narrationFacet == null,
                    onClick = { viewModel.onNarrationFacetChanged(null) },
                    label = { Text(stringResource(R.string.discover_narration_any)) },
                    modifier = Modifier.testTag("${SearchTags.NARRATION_CHIP}.any"),
                )
                FilterChip(
                    selected = state.narrationFacet == NarrationType.HUMAN,
                    onClick = {
                        viewModel.onNarrationFacetChanged(NarrationType.HUMAN)
                    },
                    label = { Text(stringResource(R.string.discover_narration_human)) },
                    modifier = Modifier.testTag("${SearchTags.NARRATION_CHIP}.human"),
                )
            }
            SheetSection(R.string.discover_duration_facet)
            ChipWrapRow {
                DurationFacet.entries.forEach { facet ->
                    FilterChip(
                        selected = state.durationFacet == facet,
                        onClick = { viewModel.onDurationFacetChanged(facet) },
                        label = { Text(stringResource(facet.labelRes()), maxLines = 1) },
                        modifier = Modifier.testTag("${SearchTags.DURATION_CHIP}.${facet.name}"),
                    )
                }
            }
            SheetSection(R.string.discover_listening_facet)
            ChipWrapRow {
                ListeningFacet.entries.forEach { facet ->
                    FilterChip(
                        selected = state.listeningFacet == facet,
                        onClick = { viewModel.onListeningFacetChanged(facet) },
                        label = { Text(stringResource(facet.labelRes()), maxLines = 1) },
                        modifier = Modifier.testTag("${SearchTags.LISTENING_CHIP}.${facet.name}"),
                    )
                }
            }
            SheetSection(R.string.discover_filter_languages)
            ChipWrapRow {
                FilterChip(
                    selected = state.languageMode == LanguageFacetMode.ALL,
                    onClick = { viewModel.onLanguageFacetChanged(LanguageFacetMode.ALL) },
                    label = { Text(stringResource(R.string.discover_languages_all), maxLines = 1) },
                    modifier = Modifier.testTag("${SearchTags.LANGUAGE_TOGGLE}.all"),
                )
                FilterChip(
                    selected = state.languageMode == LanguageFacetMode.PREFERRED,
                    onClick = { viewModel.onLanguageFacetChanged(LanguageFacetMode.PREFERRED) },
                    label = { Text(stringResource(R.string.discover_languages_preferred), maxLines = 1) },
                    modifier = Modifier.testTag("${SearchTags.LANGUAGE_TOGGLE}.preferred"),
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
                        modifier = Modifier.testTag("${SearchTags.LANGUAGE_TOGGLE}.$tag"),
                    )
                }
            }

            SheetSection(R.string.discover_mode_section)
            Row(
                modifier = Modifier.testTag(SearchTags.EXPAND_MODE_BAR),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = state.discoveryMode == org.readaloud.app.domain.model.DiscoveryMode.AVAILABLE,
                    onClick = {
                        viewModel.onDiscoveryModeSelected(org.readaloud.app.domain.model.DiscoveryMode.AVAILABLE)
                    },
                    label = { Text(stringResource(R.string.discover_mode_available), maxLines = 1) },
                    modifier = Modifier.testTag("${SearchTags.EXPAND_MODE_CHIP}.AVAILABLE"),
                )
                FilterChip(
                    selected = state.discoveryMode == org.readaloud.app.domain.model.DiscoveryMode.EXPANDED,
                    onClick = {
                        viewModel.onDiscoveryModeSelected(org.readaloud.app.domain.model.DiscoveryMode.EXPANDED)
                    },
                    label = { Text(stringResource(R.string.discover_mode_expanded), maxLines = 1) },
                    modifier = Modifier.testTag("${SearchTags.EXPAND_MODE_CHIP}.EXPANDED"),
                )
            }

            val iaInScope = org.readaloud.app.domain.model.BookSource.INTERNET_ARCHIVE in state.enabledSources &&
                (state.sourceScope.isEmpty() || org.readaloud.app.domain.model.BookSource.INTERNET_ARCHIVE in state.sourceScope)
            if (iaInScope && state.query.isNotBlank()) {
                SheetSection(R.string.discover_ia_audio_type)
                ChipWrapRow {
                    org.readaloud.app.domain.model.IaAudioType.entries.forEach { type ->
                        FilterChip(
                            selected = state.iaAudioType == type,
                            onClick = { viewModel.onIaAudioTypeSelected(type) },
                            label = { Text(stringResource(iaAudioTypeLabelRes(type)), maxLines = 1) },
                            modifier = Modifier.testTag("${SearchTags.AUDIO_TYPE_CHIP}.$type"),
                        )
                    }
                }
            }

            if (onBrowseCategories != null) {
                SheetSection(R.string.discover_focus_genres)
                TextButton(
                    onClick = {
                        onDismiss()
                        onBrowseCategories()
                    },
                    modifier = Modifier.testTag("search.browseCategoriesFromSheet"),
                ) {
                    Text(stringResource(R.string.discover_filter_browse_categories))
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                TextButton(
                    onClick = viewModel::onClearFacets,
                    modifier = Modifier.testTag(SearchTags.CLEAR_FACETS),
                ) {
                    Text(stringResource(R.string.discover_clear_all))
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag(SearchTags.SHELF_DONE),
                ) {
                    Text(stringResource(R.string.discover_done))
                }
            }
        }
    }
}

@Composable
private fun SheetSection(titleRes: Int) {
    Text(
        text = stringResource(titleRes),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
    )
}

/** Flowing chip rows keep every facet reachable without horizontal scrolls. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChipWrapRow(content: @Composable () -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        content()
    }
}

internal fun DiscoverySort.facetLabelRes(): Int = when (this) {
    DiscoverySort.RELEVANCE -> R.string.discover_sort_relevance
    DiscoverySort.TITLE -> R.string.discover_sort_title
    DiscoverySort.AUTHOR -> R.string.discover_sort_author
    DiscoverySort.DURATION -> R.string.discover_sort_duration
    DiscoverySort.RECENT -> R.string.discover_sort_recent
    DiscoverySort.RELEASE -> R.string.discover_sort_release
}

private fun DurationFacet.labelRes(): Int = when (this) {
    DurationFacet.ANY -> R.string.discover_duration_any
    DurationFacet.SHORT -> R.string.discover_duration_short
    DurationFacet.MEDIUM -> R.string.discover_duration_medium
    DurationFacet.LONG -> R.string.discover_duration_long
    DurationFacet.UNKNOWN -> R.string.discover_duration_unknown
}

private fun ListeningFacet.labelRes(): Int = when (this) {
    ListeningFacet.ANY -> R.string.discover_listening_any
    ListeningFacet.NOT_STARTED -> R.string.discover_listening_not_started
    ListeningFacet.IN_PROGRESS -> R.string.discover_listening_in_progress
    ListeningFacet.COMPLETED -> R.string.discover_listening_completed
}

internal fun iaAudioTypeLabelRes(type: org.readaloud.app.domain.model.IaAudioType): Int = when (type) {
    org.readaloud.app.domain.model.IaAudioType.ALL -> R.string.search_audio_type_all
    org.readaloud.app.domain.model.IaAudioType.AUDIOBOOKS -> R.string.search_audio_type_audiobooks
    org.readaloud.app.domain.model.IaAudioType.PODCASTS -> R.string.search_audio_type_podcasts
}
