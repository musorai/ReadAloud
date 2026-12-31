// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.mybooks

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.readaloud.app.R
import org.readaloud.app.data.imports.ImportColumn
import org.readaloud.app.data.imports.ImportIssue
import org.readaloud.app.data.imports.LibraryFileFormat

object ImportBooksTags {
    const val CHOOSE = "importBooks.choose"
    const val PREVIEW = "importBooks.preview"
    const val CONFIRM = "importBooks.confirm"
    const val CANCEL = "importBooks.cancel"
}

@Composable
fun ImportBooksScreen(
    onComplete: () -> Unit,
    onCancel: () -> Unit,
    viewModel: ImportBooksViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val pendingExports by viewModel.pendingExports.collectAsStateWithLifecycle()
    val pickArchive = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::open)
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::open)
    }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        uri?.let { viewModel.writeTemplate(it, LibraryFileFormat.CSV) }
    }
    val createJson = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let { viewModel.writeTemplate(it, LibraryFileFormat.JSON) }
    }
    LaunchedEffect(state.savedBatch) {
        if (state.savedBatch != null) onComplete()
    }

    val browser = LocalUriHandler.current
    val columns = stringArrayResource(R.array.import_book_columns)
    var showMapping by rememberSaveable { mutableStateOf(false) }
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Button(
                onClick = { pick.launch(arrayOf("*/*")) },
                enabled = !state.committing,
                modifier = Modifier.testTag(ImportBooksTags.CHOOSE),
            ) {
                Text(stringResource(
                    if (state.headers.isEmpty() && !state.readFailed && state.issue == null) R.string.import_choose
                    else R.string.import_choose_another,
                ))
            }
        }
        if (state.headers.isEmpty()) item {
            Text(stringResource(R.string.import_csv_guide))
            OutlinedButton(onClick = { create.launch("readaloud-library.csv") }, enabled = !state.committing) {
                Text(stringResource(R.string.import_save_template))
            }
        }
        if (state.headers.isEmpty()) item {
            Text(stringResource(R.string.import_json_guide))
            OutlinedButton(onClick = { createJson.launch("readaloud-library.json") }, enabled = !state.committing) {
                Text(stringResource(R.string.import_save_json_template))
            }
        }
        if (state.headers.isEmpty()) item {
            Text(stringResource(R.string.import_goodreads_guide))
            TextButton(onClick = { browser.openUri("https://www.goodreads.com/review/import") }) {
                Text(stringResource(R.string.import_goodreads_open))
            }
            TextButton(onClick = { browser.openUri("https://help.goodreads.com/s/article/How-do-I-import-or-export-my-books-1553870934590") }) {
                Text(stringResource(R.string.import_goodreads_help))
            }
        }
        if (state.headers.isEmpty()) {
            listOf(LibraryFileFormat.KINDLE, LibraryFileFormat.AUDIBLE).forEach { format ->
                item(key = format.name) {
                    AmazonImportGuide(
                        format = format,
                        pending = format in pendingExports,
                        onPendingChange = { viewModel.setPendingExport(format, it) },
                        onChoose = { pickArchive.launch(arrayOf("application/zip", "application/x-zip-compressed")) },
                    )
                }
            }
        }
        if (state.reading || state.committing) {
            item { CircularProgressIndicator() }
        }
        if (state.headers.isNotEmpty()) {
            item {
                TextButton(onClick = { showMapping = !showMapping }) {
                    Text(stringResource(if (showMapping) R.string.import_hide_mapping else R.string.import_mapping))
                }
            }
            if (showMapping || state.issue == ImportIssue.MISSING_COLUMNS) items(
                ImportColumn.entries.size, key = { ImportColumn.entries[it].name },
            ) { index ->
                val field = ImportColumn.entries[index]
                ImportMappingRow(
                    label = columns[index],
                    headers = state.headers,
                    selected = state.mapping[field],
                    enabled = !state.committing,
                    onSelect = { viewModel.mapColumn(field, it) },
                )
            }
            val ignored = state.headers.filterIndexed { index, _ -> index !in state.mapping.values }
            if (ignored.isNotEmpty()) {
                item { Text(stringResource(R.string.import_ignored, ignored.joinToString(", "))) }
            }
        }
        state.issue?.let { issue -> item { Text(stringResource(issue.messageId())) } }
        if (state.readFailed) item { Text(stringResource(R.string.import_read_failed)) }
        if (state.writeFailed) item { Text(stringResource(R.string.import_write_failed)) }
        if (state.changedBeforeCommit) item { Text(stringResource(R.string.import_preview_changed)) }
        state.preview?.let { preview ->
            item {
                Column(Modifier.testTag(ImportBooksTags.PREVIEW)) {
                    Text(stringResource(R.string.import_preview), style = MaterialTheme.typography.titleMedium)
                    state.format?.let {
                        val format = when (it) {
                            LibraryFileFormat.GOODREADS -> "Goodreads"
                            LibraryFileFormat.KINDLE -> "Kindle"
                            LibraryFileFormat.AUDIBLE -> "Audible"
                            else -> it.name
                        }
                        Text(stringResource(R.string.import_format, format))
                    }
                    Text(stringResource(R.string.import_counts, preview.additions.size, preview.updates.size,
                        preview.duplicates, preview.conflicts.count { it.selected == null }, preview.rejected.size))
                    (preview.additions + preview.updates).take(5).forEach { Text(it.title) }
                    preview.rejected.take(5).forEach {
                        Text(stringResource(R.string.import_row_issue, it.number, stringResource(it.issue.messageId())))
                    }
                }
            }
            if (preview.conflicts.isNotEmpty()) {
                item { Text(stringResource(R.string.import_conflicts_skipped)) }
                items(preview.conflicts.size) { index ->
                    val conflict = preview.conflicts[index]
                    Column {
                        val current = conflict.existing
                        Text(current?.title ?: conflict.candidates.first().title, style = MaterialTheme.typography.titleSmall)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(
                                selected = conflict.selected == null,
                                enabled = !state.reading && !state.committing,
                                onClick = { viewModel.chooseConflict(conflict.candidates, null) },
                            )
                            Text(stringResource(R.string.import_skip_conflict))
                        }
                        conflict.candidates.forEach { candidate ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(
                                    selected = candidate == conflict.selected,
                                    enabled = !state.reading && !state.committing,
                                    onClick = { viewModel.chooseConflict(conflict.candidates, candidate) },
                                )
                                val detail = listOf(candidate.title, candidate.author, candidate.updatedOn, candidate.status)
                                    .filter(String::isNotBlank).joinToString(" · ")
                                Text(stringResource(R.string.import_use_conflict, detail))
                            }
                        }
                    }
                }
            }
            item {
                Button(
                    enabled = preview.writeCount > 0 && !state.committing && !state.reading,
                    onClick = viewModel::confirm,
                    modifier = Modifier.testTag(ImportBooksTags.CONFIRM),
                ) {
                    Text(stringResource(R.string.import_confirm_count, preview.writeCount))
                }
            }
        }
        item {
            TextButton(onClick = onCancel, enabled = !state.committing, modifier = Modifier.testTag(ImportBooksTags.CANCEL)) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    }
}

@Composable
private fun ImportMappingRow(
    label: String,
    headers: List<String>,
    selected: Int?,
    enabled: Boolean,
    onSelect: (Int?) -> Unit,
) {
    var visible by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Column {
            TextButton(enabled = enabled, onClick = { visible = true }) {
                Text(selected?.let(headers::get) ?: stringResource(R.string.import_unmapped))
            }
            DropdownMenu(expanded = visible, onDismissRequest = { visible = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.import_unmapped)) },
                    onClick = { visible = false; onSelect(null) },
                )
                headers.forEachIndexed { index, header ->
                    DropdownMenuItem(
                        text = { Text(header) },
                        onClick = { visible = false; onSelect(index) },
                    )
                }
            }
        }
    }
}

private fun ImportIssue.messageId(): Int = when (this) {
    ImportIssue.INVALID_CSV -> R.string.import_invalid_csv
    ImportIssue.INVALID_ARCHIVE -> R.string.import_invalid_archive
    ImportIssue.AMBIGUOUS_ARCHIVE -> R.string.import_ambiguous_archive
    ImportIssue.INVALID_JSON -> R.string.import_invalid_json
    ImportIssue.TOO_LARGE -> R.string.import_too_large
    ImportIssue.MISSING_COLUMNS -> R.string.import_missing_columns
    ImportIssue.MISSING_IDENTITY -> R.string.import_missing_identity
    ImportIssue.INVALID_FIELDS -> R.string.import_invalid_fields
}
