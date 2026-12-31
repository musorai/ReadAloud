// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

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
import org.readaloud.app.data.imports.LibraryAudioRepository
import org.readaloud.app.data.imports.LibraryAudioOption
import org.readaloud.app.data.imports.LibraryHolding
import org.readaloud.app.data.imports.LibraryHoldingKey
import org.readaloud.app.data.imports.LibraryImportRepository
import org.readaloud.app.data.imports.LibraryReadingStatus
import org.readaloud.app.data.imports.LibraryScanInfo
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.util.catching

@HiltViewModel
class MyBooksViewModel @Inject constructor(
    private val repository: LibraryImportRepository,
    private val audio: LibraryAudioRepository,
) : ViewModel() {
    val holdings = repository.holdings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val latestImport = repository.latestBatch.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val audioEvidence = audio.evidence.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())
    val scanInfo = audio.scanInfo.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryScanInfo())
    private val checking = MutableStateFlow(false)
    val checkingPersonal = checking.asStateFlow()
    private val failure = MutableStateFlow(false)
    val writeFailed = failure.asStateFlow()

    fun undoImport(id: Long) = write { repository.undo(id) }

    fun setCompletion(key: LibraryHoldingKey, status: LibraryReadingStatus?) = write {
        repository.setCompletion(key, status)
    }

    fun setRating(key: LibraryHoldingKey, stars: Int?) = write { repository.setRating(key, stars) }

    fun setLinkedRecording(key: LibraryHoldingKey, recording: LibraryAudioOption?) = write { repository.setLinkedRecording(key, recording) }

    fun restoreImportedRating(key: LibraryHoldingKey) = write { repository.restoreImportedRating(key) }

    fun checkPersonal(holding: LibraryHolding) {
        if (checking.value) return
        checking.value = true
        write {
            try {
                audio.checkPersonal(holding)
            } finally {
                checking.value = false
            }
        }
    }

    fun approveScan(recipients: Set<BookSource>, shown: List<BookSource>, wifiOnly: Boolean) = write {
        check(audio.approve(recipients, shown, wifiOnly))
    }

    fun pauseScan() = write { audio.pause() }
    fun resumeScan() = write { check(audio.resume()) }
    fun retryScan() = write { audio.retry() }
    fun revokeScan() = write { audio.revoke() }

    private fun write(operation: suspend () -> Unit) {
        viewModelScope.launch { failure.value = catching { operation() }.isFailure }
    }
}
