// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.search

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryMode
import org.readaloud.app.domain.model.DiscoveryResults
import org.readaloud.app.domain.model.DiscoveryScope
import org.readaloud.app.domain.repository.ExpandedDiscoveryRepository
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.util.catching

/**
 * The expanded-discovery flow (design 5.4): consent gates (one-time
 * disclosure, personal-only scope confirmation) and the external metadata
 * query that complements the current recording results.
 *
 * State ownership (F7.0 review): the controller writes the ViewModel's
 * [SearchUiState] flow directly, confined to the main thread (both the
 * ViewModel's jobs and Compose state reads run there). It writes exactly
 * these fields: `discoveryMode`, `expandedLoading`, `expandedFailed`,
 * `expandedWorks`, `showPrivateScopeConfirm`. Everything else stays with the
 * ViewModel.
 */
internal class SearchExpansionController(
    private val state: MutableStateFlow<SearchUiState>,
    private val session: SearchSession,
    private val settingsRepository: SettingsRepository,
    private val expandedDiscoveryRepository: ExpandedDiscoveryRepository,
) {
    /** True when the effective scope contains only the personal server. */
    suspend fun isPersonalOnlyScope(): Boolean {
        val s = state.value
        val enabled = DiscoveryScope.enabledSources(settingsRepository.settings.first())
        val scope = if (s.sourceScope.isEmpty()) enabled else enabled.filter { it in s.sourceScope }
        return scope.isNotEmpty() && scope.all { it == BookSource.ABS_SERVER }
    }

    /**
     * Runs the expanded query against the external metadata service with the
     * current recording results: verified title matches belong with their
     * recordings, and the outcome decides "none in your sources" versus
     * "check incomplete". A failure never blanks the recording results.
     *
     * [expectedText] is the query text the expansion was asked for, captured
     * at tap time (F7.10 review): if the on-screen query has moved on while
     * the caller suspended (disclosure or scope dialog, settings read), the
     * run aborts instead of attaching stale metadata to a newer query. The
     * expanded slices are cleared before the request, so a rerun never shows
     * the previous text's works.
     */
    suspend fun runExpansion(confirmedPrivateScope: Boolean, expectedText: String?) {
        if (state.value.query.trim() != expectedText) return
        state.update {
            it.copy(
                discoveryMode = DiscoveryMode.EXPANDED,
                expandedLoading = true,
                expandedWorks = emptyList(),
                expandedFailed = false,
            )
        }
        val s = state.value
        if (s.query.isBlank()) return
        val available = DiscoveryResults(
            books = s.books,
            outcomes = s.outcomes,
        )
        val query = session.baseQuery(state = s, text = s.query)
        if (isClosedPrivateQuery(s, query)) {
            // No ABS fallback and no OpenLibrary call for an inconsistent
            // private origin whose public-only scope sanitized to zero.
            state.update {
                it.copy(
                    expandedLoading = false,
                    expandedFailed = false,
                    expandedWorks = emptyList(),
                    showPrivateScopeConfirm = false,
                )
            }
            return
        }
        try {
            val result = catching {
                expandedDiscoveryRepository.expand(query, available, confirmedPrivateScope)
            }.getOrNull()
            if (result == null) {
                // External failure: recording results stay; partial-coverage note.
                state.update {
                    it.copy(expandedLoading = false, expandedFailed = true)
                }
                return
            }
            if (result.scopeBlocked) {
                // The repository refuses a personal-only scope without explicit
                // expansion: confirm first (never silently external).
                state.update {
                    it.copy(expandedLoading = false, showPrivateScopeConfirm = true)
                }
                return
            }
            state.update {
                it.copy(
                    expandedLoading = false,
                    expandedFailed = result.failed,
                    expandedWorks = result.works,
                )
            }
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            // F7.0 review: a cancelled expansion never leaves the lane
            // spinner stuck (a cancelled search never writes Error).
            state.update { it.copy(expandedLoading = false) }
            throw e
        }
    }
}
