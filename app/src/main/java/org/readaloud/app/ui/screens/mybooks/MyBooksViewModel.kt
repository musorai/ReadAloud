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
import org.readaloud.app.data.imports.LibraryImportRepository
import org.readaloud.app.util.catching

@HiltViewModel
class MyBooksViewModel @Inject constructor(private val repository: LibraryImportRepository) : ViewModel() {
    val books = repository.books.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val latestImport = repository.latestBatch.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    private val failure = MutableStateFlow(false)
    val undoFailed = failure.asStateFlow()

    fun undoImport(id: Long) {
        viewModelScope.launch {
            failure.value = catching { repository.undo(id) }.isFailure
        }
    }
}
