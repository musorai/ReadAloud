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
    }

    /** Re-checks availability across the enabled sources (explicit action). */
    fun checkAvailability() {
        viewModelScope.launch {
            _uiState.update { it.copy(loading = true, checkIncomplete = false) }
            val result = runCatching {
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
            val found = result.books.isNotEmpty()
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
        runCatching { URLDecoder.decode(value.orEmpty(), "UTF-8") }.getOrDefault(value.orEmpty())
}