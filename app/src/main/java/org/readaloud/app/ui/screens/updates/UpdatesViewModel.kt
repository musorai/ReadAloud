// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.updates

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.readaloud.app.domain.model.UpdateEvent
import org.readaloud.app.domain.repository.UpdateRepository
import javax.inject.Inject

/**
 * Phase 15: the consolidated updates feed (plan Task 15.3). Opening an event
 * marks it seen; dismissing removes it from the feed. Neither touches books,
 * follows, or playback history.
 */
@HiltViewModel
class UpdatesViewModel @Inject constructor(
    private val updateRepository: UpdateRepository,
) : ViewModel() {

    val events: StateFlow<List<UpdateEvent>> = updateRepository.observeEvents()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val unseenCount: StateFlow<Int> = updateRepository.observeUnseenCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    fun markSeen(id: String) {
        viewModelScope.launch { updateRepository.markSeen(id) }
    }

    fun markAllSeen() {
        viewModelScope.launch { updateRepository.markAllSeen() }
    }

    fun dismiss(id: String) {
        viewModelScope.launch { updateRepository.dismiss(id) }
    }
}