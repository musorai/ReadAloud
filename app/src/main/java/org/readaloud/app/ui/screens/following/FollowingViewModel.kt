// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.following

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.readaloud.app.domain.model.Follow
import org.readaloud.app.domain.repository.FollowRepository
import javax.inject.Inject

/**
 * Phase 12: the follow management view. Lists everything followed (authors,
 * series, narrators, genres) and lets the listener unfollow. Unfollowing only
 * removes the follow; no books, history, or downloads are touched.
 */
@HiltViewModel
class FollowingViewModel @Inject constructor(
    private val followRepository: FollowRepository,
) : ViewModel() {

    val follows: StateFlow<List<Follow>> = followRepository.observeFollows()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun unfollow(follow: Follow) {
        viewModelScope.launch {
            followRepository.unfollow(follow.type, follow.source, follow.externalId)
        }
    }
}