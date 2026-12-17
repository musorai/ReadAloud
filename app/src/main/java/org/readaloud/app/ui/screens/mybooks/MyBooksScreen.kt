package org.readaloud.app.ui.screens.mybooks

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.readaloud.app.R
import org.readaloud.app.data.imports.LibraryAudioState
import org.readaloud.app.data.imports.LibraryFileFormat
import org.readaloud.app.data.imports.LibraryFormatGroup
import org.readaloud.app.data.imports.LibraryReadingStatus

@Composable
fun MyBooksScreen(
    onImport: () -> Unit,
    onBook: (String) -> Unit,
    onManageSources: () -> Unit,
    onBackup: () -> Unit,
    viewModel: MyBooksViewModel = hiltViewModel(),
) {
    val holdingState by viewModel.holdings.collectAsStateWithLifecycle()
    val holdings = holdingState.orEmpty()
    val evidence by viewModel.audioEvidence.collectAsStateWithLifecycle()
    val scan by viewModel.scanInfo.collectAsStateWithLifecycle()
    val latest by viewModel.latestImport.collectAsStateWithLifecycle()
    val failed by viewModel.writeFailed.collectAsStateWithLifecycle()
    var search by rememberSaveable { mutableStateOf("") }
    var undoBatch by rememberSaveable { mutableStateOf<Long?>(null) }
    var source by rememberSaveable { mutableStateOf<LibraryFileFormat?>(null) }
    var format by rememberSaveable { mutableStateOf<LibraryFormatGroup?>(null) }
    var status by rememberSaveable { mutableStateOf<LibraryReadingStatus?>(null) }
    var stars by rememberSaveable { mutableStateOf<Int?>(null) }
    var audio by rememberSaveable { mutableStateOf<LibraryAudioState?>(null) }
    var listenAgain by rememberSaveable { mutableStateOf(false) }
    val rows = holdings.filter { holding ->
        (source == null || holding.key.source == source) &&
            (format == null || holding.format == format) &&
            (status == null || holding.status == status) &&
            (stars == null || (holding.rating ?: 0) == stars) &&
            (audio == null || (evidence[holding.key.routeId]?.state ?: LibraryAudioState.UNCHECKED) == audio) &&
            (!listenAgain || holding.status == LibraryReadingStatus.FINISHED && evidence[holding.key.routeId]?.state == LibraryAudioState.FOUND) &&
            holding.matches(search)
    }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.book.title })
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onImport, modifier = Modifier.testTag("myBooks.import")) {
                    Text(stringResource(R.string.library_import_books))
                }
                TextButton(onClick = onBackup, modifier = Modifier.testTag("myBooks.backup")) {
                    Text(stringResource(R.string.backup_title))
                }
            }
        }
        item {
            OutlinedTextField(
                value = search, onValueChange = { search = it }, singleLine = true,
                label = { Text(stringResource(R.string.my_books_search)) },
                modifier = Modifier.fillMaxWidth().testTag("myBooks.search"),
            )
        }
        if (holdings.isNotEmpty() || source != null || format != null || status != null || stars != null) item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CollectionMenu(
                    source?.let { stringResource(it.label()) } ?: stringResource(R.string.my_books_source),
                    "myBooks.filter.source",
                ) {
                    item(stringResource(R.string.my_books_any)) { source = null }
                    LibraryFileFormat.entries.forEach { value -> item(stringResource(value.label())) { source = value } }
                }
                CollectionMenu(
                    format?.let { stringResource(it.label()) } ?: stringResource(R.string.my_books_format),
                    "myBooks.filter.format",
                ) {
                    item(stringResource(R.string.my_books_any)) { format = null }
                    LibraryFormatGroup.entries.forEach { value -> item(stringResource(value.label())) { format = value } }
                }
                CollectionMenu(
                    status?.let { stringResource(it.label()) } ?: stringResource(R.string.my_books_status),
                    "myBooks.filter.status",
                ) {
                    item(stringResource(R.string.my_books_any)) { status = null }
                    LibraryReadingStatus.entries.forEach { value -> item(stringResource(value.label())) { status = value } }
                }
                CollectionMenu(
                    stars?.let { starsLabel(it) } ?: stringResource(R.string.my_books_stars),
                    "myBooks.filter.stars",
                ) {
                    item(stringResource(R.string.my_books_any)) { stars = null }
                    for (value in 0..5) item(starsLabel(value)) { stars = value }
                }
                CollectionMenu(audio?.let { stringResource(it.label()) } ?: stringResource(R.string.my_books_audio),
                    "myBooks.filter.audio") {
                    item(stringResource(R.string.my_books_any)) { audio = null }
                    LibraryAudioState.entries.forEach { value -> item(stringResource(value.label())) { audio = value } }
                }
                FilterChip(selected = listenAgain, onClick = { listenAgain = !listenAgain },
                    label = { Text(stringResource(R.string.my_books_listen_again)) })
                if (search.isNotBlank() || source != null || format != null || status != null || stars != null ||
                    audio != null || listenAgain
                ) {
                    TextButton(onClick = {
                        search = ""
                        source = null
                        format = null
                        status = null
                        stars = null
                        audio = null
                        listenAgain = false
                    }) { Text(stringResource(R.string.my_books_clear_filters)) }
                }
            }
        }
        latest?.let { batch -> item {
            TextButton(onClick = { undoBatch = batch.id }, modifier = Modifier.testTag("myBooks.undo")) {
                Text(stringResource(R.string.my_books_undo_import))
            }
        } }
        if (holdings.isNotEmpty()) item {
            LibraryScanControls(scan, onManageSources, viewModel)
        }
        if (failed) item { Text(stringResource(R.string.import_write_failed)) }
        if (holdingState != null && rows.isEmpty()) item {
            Text(stringResource(if (holdings.isEmpty()) R.string.my_books_empty else R.string.my_books_no_match))
        }
        items(rows, key = { it.key.routeId }) { holding ->
            Column(Modifier.fillMaxWidth().clickable { onBook(holding.key.routeId) }
                .padding(vertical = 8.dp).testTag("myBooks.row")) {
                Text(holding.book.title, style = MaterialTheme.typography.titleMedium)
                if (holding.book.author.isNotEmpty()) Text(holding.book.author)
                Text(
                    listOf(stringResource(holding.key.source.label()), stringResource(holding.format.label()),
                        stringResource(holding.status.label())).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    stringResource((evidence[holding.key.routeId]?.state ?: LibraryAudioState.UNCHECKED).label()),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
    undoBatch?.let { id ->
        AlertDialog(
            onDismissRequest = { undoBatch = null },
            title = { Text(stringResource(R.string.my_books_undo_import)) },
            text = { Text(stringResource(R.string.my_books_undo_explain)) },
            confirmButton = {
                Button(
                    onClick = { undoBatch = null; viewModel.undoImport(id) },
                    modifier = Modifier.testTag("myBooks.confirmUndo"),
                ) { Text(stringResource(R.string.home_skip_undo)) }
            },
            dismissButton = { TextButton(onClick = { undoBatch = null }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }
}
