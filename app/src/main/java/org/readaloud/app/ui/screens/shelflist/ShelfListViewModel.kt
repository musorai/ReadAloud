// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.shelflist

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.repository.DiscoveryRepository
import org.readaloud.app.domain.repository.SettingsRepository
import javax.inject.Inject

data class ShelfListUiState(
    val loading: Boolean = true,
    val books: List<Book> = emptyList(),
    val error: Boolean = false,
    val canLoadMore: Boolean = false,
    val isLoadingMore: Boolean = false,
)

/**
 * The full list behind a lane's "See all" (product doc section 3.4): the
 * federated catalogue feed (unified catalogue design 4), in lane context.
 * Paging is bounded and append-only; a failed page keeps what already loaded.
 */
@HiltViewModel
class ShelfListViewModel @Inject constructor(
    private val discoveryRepository: DiscoveryRepository,
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ShelfListUiState())
    val uiState: StateFlow<ShelfListUiState> = _uiState.asStateFlow()

    private var page = 0
    private var sourceCursors: Map<BookSource, String> = emptyMap()

    /**
     * F7.1 (H16): every load belongs to a generation. A newer request
     * cancels and supersedes the older one, and an older result that still
     * completes is dropped - it never overwrites fresher state.
     */
    private var loadGeneration = 0L
    private var loadJob: kotlinx.coroutines.Job? = null

    init {
        viewModelScope.launch {
            val settings = settingsRepository.settings.first()
            // Zero enabled sources: empty non-loading state and zero requests
            // (never leave the spinner up forever).
            val enabled = org.readaloud.app.domain.model.DiscoveryScope.enabledSources(settings)
            if (enabled.isEmpty()) {
                _uiState.update { it.copy(loading = false, canLoadMore = false) }
                return@launch
            }
            loadPage(append = false)
        }
    }

    fun loadMore() {
        if (_uiState.value.canLoadMore && !_uiState.value.isLoadingMore) {
            loadPage(append = true)
        }
    }

    fun retry() {
        loadPage(append = false)
    }

    private fun loadPage(append: Boolean) {
        val target = if (append) page + 1 else 0
        if (!append) sourceCursors = emptyMap()
        val generation = ++loadGeneration
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _uiState.update {
                if (append) it.copy(isLoadingMore = true)
                else it.copy(loading = true, error = false)
            }
            org.readaloud.app.util.catching {
                discoveryRepository.search(
                    org.readaloud.app.domain.model.DiscoveryQuery(
                        page = target,
                        // UnifiedDiscoveryRepository derives online source pages from
                        // per-source cursors; omitting them re-fetches page 0 forever.
                        cursors = if (append) sourceCursors else emptyMap(),
                        includeEntities = false,
                    ),
                )
            }
                .onSuccess { results ->
                    // Stale result dropped (H16): a superseded load never
                    // writes, not even a books merge.
                    if (generation != loadGeneration) return@onSuccess
                    page = target
                    sourceCursors = sourceCursors + results.continuations
                    _uiState.update { s ->
                        val merged = if (append) {
                            (s.books + results.books).distinctBy { "${it.source.name}:${it.id}" }
                        } else {
                            results.books
                        }
                        s.copy(
                            loading = false,
                            error = false,
                            books = merged,
                            canLoadMore = results.hasMore,
                            isLoadingMore = false,
                        )
                    }
                }
                .onFailure {
                    if (generation != loadGeneration) return@onFailure
                    _uiState.update { s ->
                        s.copy(loading = false, isLoadingMore = false, error = !append || s.books.isEmpty())
                    }
                }
        }
    }
}