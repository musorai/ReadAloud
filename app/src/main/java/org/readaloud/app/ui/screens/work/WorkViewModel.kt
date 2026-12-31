// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.work

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.readaloud.app.domain.model.DiscoveryQuery
import org.readaloud.app.domain.model.MetadataAvailability
import org.readaloud.app.domain.repository.DiscoveryRepository
import org.readaloud.app.util.catching
import javax.inject.Inject

data class WorkUiState(
    val loading: Boolean = true,
    /** The work is explicitly tracked for availability (design 5.4). */
    val tracked: Boolean = false,
    /** Three-state availability, never a global "does not exist" claim. */
    val availability: MetadataAvailability = MetadataAvailability.UNKNOWN,
    /** Recordings of THIS work found by the last availability check. */
    val foundBooks: Int = 0,
    /** A source failed or timed out: the check is incomplete, retry is offered. */
    val checkIncomplete: Boolean = false,
)

/**
 * The metadata-only work page (unified catalogue design 5.4). The page carries
 * bibliographic identity and provenance plus two explicit actions - Check
 * availability and Find audiobook. There is deliberately NO play, resume,
 * download, copy, narrator, duration or progress surface: those require a real
 * recording. Track availability arrives with the tracked-works store (U6).
 */
@HiltViewModel
class WorkViewModel @Inject constructor(
    private val discoveryRepository: DiscoveryRepository,
    private val trackedWorkRepository: org.readaloud.app.domain.repository.TrackedWorkRepository,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    // F7.10 (M38): Navigation decoded the route arguments once - no second
    // decode here (a form-style second decode corrupted "+" to space and
    // threw on a trailing "%"). The year is read as its declared String type.
    val workKey: String = savedStateHandle.get<String>("workKey").orEmpty()
    val title: String = savedStateHandle.get<String>("title").orEmpty()
    val author: String = savedStateHandle.get<String>("author").orEmpty()
    val year: Int? = savedStateHandle.get<String>("year")?.toIntOrNull()
    val provider: String = savedStateHandle.get<String>("provider").orEmpty()

    private val _uiState = MutableStateFlow(WorkUiState())
    val uiState: StateFlow<WorkUiState> = _uiState.asStateFlow()

    init {
        checkAvailability()
        viewModelScope.launch {
            _uiState.update { it.copy(tracked = trackedWorkRepository.get(workKey) != null) }
        }
    }

    /**
     * Track / untrack availability (design 5.4): tracking stores the verified
     * work identity only - never recording progress. The bounded scanner
     * recheck surfaces a deduplicated availability update.
     */
    fun toggleTrack() {
        viewModelScope.launch {
            val currently = trackedWorkRepository.get(workKey) != null
            if (currently) {
                trackedWorkRepository.untrack(workKey)
            } else {
                trackedWorkRepository.track(
                    org.readaloud.app.domain.model.TrackedWork(
                        workKey = workKey,
                        title = title,
                        author = author.ifBlank { null },
                        provider = provider,
                        trackedAt = System.currentTimeMillis(),
                    ),
                )
            }
            _uiState.update { it.copy(tracked = !currently) }
        }
    }

    /** Re-checks availability across the enabled sources (explicit action). */
    fun checkAvailability() {
        viewModelScope.launch {
            _uiState.update { it.copy(loading = true, checkIncomplete = false) }
            val result = catching {
                // The work page never shows entity groups: skip the fan-out
                // (F7.10 review, includeEntities).
                discoveryRepository.search(
                    DiscoveryQuery(text = title, includeEntities = false),
                )
            }.getOrNull()
            if (result == null) {
                // A failed check is incompleteness, never unavailability.
                _uiState.update {
                    it.copy(loading = false, availability = MetadataAvailability.UNKNOWN, checkIncomplete = true)
                }
                return@launch
            }
            val incomplete = !result.isCompleteCheck()
            // The availability claim is grounded in the work's identity
            // (review remediation F8.7, M44): a hit counts only when it
            // matches the work's title and author - the same rule the
            // scanner's bounded recheck applies, and [foundBooks] counts the
            // matched recordings only.
            val matched = result.books.count {
                org.readaloud.app.domain.model.WorkIdentity.matches(
                    workTitle = title,
                    workAuthor = author.ifBlank { null },
                    candidateTitle = it.title,
                    candidateAuthor = it.author,
                )
            }
            val found = matched > 0
            _uiState.update {
                it.copy(
                    loading = false,
                    availability = when {
                        found -> MetadataAvailability.FOUND_IN_SOURCES
                        incomplete -> MetadataAvailability.UNKNOWN
                        else -> MetadataAvailability.NONE_IN_SOURCES
                    },
                    foundBooks = matched,
                    checkIncomplete = incomplete,
                )
            }
        }
    }
}