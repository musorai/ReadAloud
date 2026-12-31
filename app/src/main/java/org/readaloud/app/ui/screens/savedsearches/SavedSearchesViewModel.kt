// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.savedsearches

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.readaloud.app.domain.model.SavedSearch
import org.readaloud.app.domain.repository.SavedSearchRepository
import javax.inject.Inject

/**
 * Phase 12: saved-search management. Saved searches store the query, not a
 * frozen result list; rerun re-executes against the current catalogues.
 */
@HiltViewModel
class SavedSearchesViewModel @Inject constructor(
    private val savedSearchRepository: SavedSearchRepository,
) : ViewModel() {

    val saved: StateFlow<List<SavedSearch>> = savedSearchRepository.observeSavedSearches()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun delete(id: String) {
        viewModelScope.launch { savedSearchRepository.delete(id) }
    }

    fun togglePinned(saved: SavedSearch) {
        viewModelScope.launch { savedSearchRepository.setPinned(saved.id, !saved.pinnedToHome) }
    }

    fun rename(id: String, name: String) {
        if (name.isBlank()) return
        viewModelScope.launch {
            val existing = savedSearchRepository.get(id) ?: return@launch
            savedSearchRepository.update(existing.copy(name = name.trim()))
        }
    }
}