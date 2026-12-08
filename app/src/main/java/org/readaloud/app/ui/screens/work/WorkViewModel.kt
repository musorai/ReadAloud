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
import org.readaloud.app.domain.model.SourceStatus
import org.readaloud.app.domain.repository.DiscoveryRepository
import java.net.URLDecoder
import javax.inject.Inject

data class WorkUiState(
    val loading: Boolean = true,
    /** The work is explicitly tracked for availability (design 5.4). */
    val tracked: Boolean = false,
    /** Three-state availability, never a global "does not exist" claim. */
    val availability: MetadataAvailability = MetadataAvailability.UNKNOWN,
    /** Recordings found by the last availability check (for the Find action). */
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

    val workKey: String = decode(savedStateHandle["workKey"])
    val title: String = decode(savedStateHandle["title"])
    val author: String = decode(savedStateHandle["author"]).ifBlank { "" }
    val year: Int? = (savedStateHandle.get<Any?>("year") as? Number)?.toInt()
    val provider: String = decode(savedStateHandle["provider"])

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
            val result = org.readaloud.app.util.catching {
                discoveryRepository.search(DiscoveryQuery(text = title))
            }.getOrNull()
            if (result == null) {
                // A failed check is incompleteness, never unavailability.
                _uiState.update {
                    it.copy(loading = false, availability = MetadataAvailability.UNKNOWN, checkIncomplete = true)
                }
                return@launch
            }
            val incomplete = result.outcomes.any {
                it.status == SourceStatus.FAILED ||
                    it.status == SourceStatus.TIMED_OUT ||
                    it.status == SourceStatus.OFFLINE
            } || result.outcomes.isEmpty()
            // The availability claim is grounded in the work's identity
            // (review remediation F8.7, M44): a hit counts only when it
            // matches the work's title and author - the same rule the
            // scanner's bounded recheck applies. Raw hits stay in
            // [foundBooks] for the Find action, which searches by title.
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
                    foundBooks = result.books.size,
                    checkIncomplete = incomplete,
                )
            }
        }
    }

    private fun decode(value: String?): String =
        org.readaloud.app.util.catching { URLDecoder.decode(value.orEmpty(), "UTF-8") }
            .getOrDefault(value.orEmpty())
}