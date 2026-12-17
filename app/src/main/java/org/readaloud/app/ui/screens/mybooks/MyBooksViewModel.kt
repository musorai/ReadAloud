package org.readaloud.app.ui.screens.mybooks

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.readaloud.app.data.imports.LibraryHoldingKey
import org.readaloud.app.data.imports.LibraryImportRepository
import org.readaloud.app.data.imports.LibraryReadingStatus
import org.readaloud.app.util.catching

@HiltViewModel
class MyBooksViewModel @Inject constructor(private val repository: LibraryImportRepository) : ViewModel() {
    val holdings = repository.holdings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val latestImport = repository.latestBatch.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    private val failure = MutableStateFlow(false)
    val writeFailed = failure.asStateFlow()

    fun undoImport(id: Long) = write { repository.undo(id) }

    fun setCompletion(key: LibraryHoldingKey, status: LibraryReadingStatus?) = write {
        repository.setCompletion(key, status)
    }

    fun setRating(key: LibraryHoldingKey, stars: Int?) = write { repository.setRating(key, stars) }

    fun restoreImportedRating(key: LibraryHoldingKey) = write { repository.restoreImportedRating(key) }

    private fun write(operation: suspend () -> Unit) {
        viewModelScope.launch { failure.value = catching { operation() }.isFailure }
    }
}
