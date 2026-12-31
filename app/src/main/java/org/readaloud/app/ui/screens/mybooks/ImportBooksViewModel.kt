// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.mybooks

import android.content.Context
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.readaloud.app.data.imports.ImportColumn
import org.readaloud.app.data.imports.ImportIssue
import org.readaloud.app.data.imports.ImportReadException
import org.readaloud.app.data.imports.ImportedBook
import org.readaloud.app.data.imports.LibraryCsv
import org.readaloud.app.data.imports.LibraryFiles
import org.readaloud.app.data.imports.LibraryFileFormat
import org.readaloud.app.data.imports.LibraryImportPreview
import org.readaloud.app.data.imports.LibraryImportRepository
import org.readaloud.app.data.imports.LibraryImportResult
import org.readaloud.app.data.imports.ParsedLibraryFile
import org.readaloud.app.util.catching

data class ImportBooksState(
    val format: LibraryFileFormat? = null,
    val headers: List<String> = emptyList(),
    val mapping: Map<ImportColumn, Int> = emptyMap(),
    val preview: LibraryImportPreview? = null,
    val issue: ImportIssue? = null,
    val readFailed: Boolean = false,
    val writeFailed: Boolean = false,
    val changedBeforeCommit: Boolean = false,
    val reading: Boolean = false,
    val committing: Boolean = false,
    val savedBatch: Long? = null,
)

@HiltViewModel
class ImportBooksViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: LibraryImportRepository,
    private val preferences: DataStore<Preferences>,
    savedState: SavedStateHandle,
) : ViewModel() {
    private val mutable = MutableStateFlow(ImportBooksState())
    val state = mutable.asStateFlow()
    val pendingExports = preferences.data.map { prefs ->
        amazonFormats.filter { prefs[requestKey(it)] == true }.toSet()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())
    private var file: ParsedLibraryFile? = null
    private var choices = emptySet<ImportedBook>()
    private var preparation: Job? = null

    init {
        savedState.get<String>("sharedImport")?.let { open(Uri.parse(it)) }
    }

    fun open(uri: Uri) {
        if (mutable.value.committing) return
        preparation?.cancel()
        file = null
        choices = emptySet()
        mutable.value = ImportBooksState(reading = true)
        preparation = viewModelScope.launch {
            val parsed = catching {
                require(uri.scheme == "content")
                withContext(Dispatchers.IO) {
                    checkNotNull(context.contentResolver.openInputStream(uri)).use { LibraryFiles.parse(it, context.cacheDir) }
                }
            }
            val next = parsed.getOrNull()
            if (next == null) {
                val issue = (parsed.exceptionOrNull() as? ImportReadException)?.issue
                mutable.value = ImportBooksState(issue = issue, readFailed = issue == null)
                return@launch
            }
            file = next
            preview(next, next.defaultMapping)
        }
    }

    fun mapColumn(field: ImportColumn, index: Int?) {
        val input = file ?: return
        if (mutable.value.committing) return
        val mapping = mutable.value.mapping.filter { (key, value) -> key != field && value != index }
        preparation?.cancel()
        choices = emptySet()
        val nextMapping = if (index == null) mapping else mapping + (field to index)
        mutable.update { it.copy(mapping = nextMapping, preview = null, reading = true) }
        preparation = viewModelScope.launch { preview(input, nextMapping) }
    }

    fun chooseConflict(group: List<ImportedBook>, selection: ImportedBook?) {
        val input = file ?: return
        val current = mutable.value
        if (current.committing || current.reading || (selection != null && selection !in group)) return
        choices = (choices - group.toSet()) + listOfNotNull(selection)
        preparation?.cancel()
        mutable.update { it.copy(reading = true) }
        preparation = viewModelScope.launch { preview(input, current.mapping) }
    }

    private suspend fun preview(input: ParsedLibraryFile, mapping: Map<ImportColumn, Int>) {
        val required = ImportColumn.TITLE in mapping && (ImportColumn.AUTHOR in mapping || ImportColumn.ID in mapping)
        val result = if (required) catching { withContext(Dispatchers.Default) { repository.preview(input, mapping, choices) } } else null
        mutable.value = ImportBooksState(
            format = input.format,
            headers = input.headers,
            mapping = mapping,
            preview = result?.getOrNull(),
            issue = if (required) null else ImportIssue.MISSING_COLUMNS,
            readFailed = result?.isFailure == true,
        )
    }

    fun confirm() {
        val input = file ?: return
        val current = mutable.value
        val expected = current.preview ?: return
        if (current.committing || expected.writeCount == 0) return
        mutable.update { it.copy(committing = true, writeFailed = false, changedBeforeCommit = false) }
        viewModelScope.launch {
            when (val result = catching {
                withContext(Dispatchers.Default) { repository.commit(input, current.mapping, expected) }
            }.getOrNull()) {
                is LibraryImportResult.Saved -> {
                    file = null
                    if (input.format in amazonFormats) catching { savePending(input.format, false) }
                    mutable.update { it.copy(committing = false, savedBatch = result.batchId) }
                }
                is LibraryImportResult.Changed -> {
                    choices = emptySet()
                    preview(input, current.mapping)
                    mutable.update { it.copy(changedBeforeCommit = true) }
                }
                null -> mutable.update { it.copy(committing = false, writeFailed = true) }
            }
        }
    }

    fun setPendingExport(format: LibraryFileFormat, pending: Boolean) {
        if (format !in amazonFormats) return
        viewModelScope.launch {
            if (catching { savePending(format, pending) }.isFailure) {
                mutable.update { it.copy(writeFailed = true) }
            }
        }
    }

    private suspend fun savePending(format: LibraryFileFormat, pending: Boolean) {
        preferences.edit { prefs ->
            val key = requestKey(format)
            if (pending) prefs[key] = true else prefs.remove(key)
        }
    }

    private fun requestKey(format: LibraryFileFormat) = booleanPreferencesKey("library_export_pending_${format.name}")

    fun writeTemplate(uri: Uri, format: LibraryFileFormat) {
        viewModelScope.launch {
            val written = catching {
                require(uri.scheme == "content")
                withContext(Dispatchers.IO) {
                    checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { output ->
                        val template = when (format) {
                            LibraryFileFormat.CSV -> LibraryCsv.TEMPLATE
                            LibraryFileFormat.JSON -> LibraryFiles.JSON_TEMPLATE
                            LibraryFileFormat.GOODREADS, LibraryFileFormat.KINDLE, LibraryFileFormat.AUDIBLE ->
                                error("This provider supplies its own export")
                        }
                        output.write(template.toByteArray(Charsets.UTF_8))
                    }
                }
            }.isSuccess
            if (!written) mutable.update { it.copy(writeFailed = true) }
        }
    }
    private companion object {
        val amazonFormats = setOf(LibraryFileFormat.KINDLE, LibraryFileFormat.AUDIBLE)
    }
}
