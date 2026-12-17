package org.readaloud.app.ui.screens.mybooks

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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

@Composable
fun MyBooksScreen(
    onImport: () -> Unit,
    viewModel: MyBooksViewModel = hiltViewModel(),
) {
    val books by viewModel.books.collectAsStateWithLifecycle()
    val latest by viewModel.latestImport.collectAsStateWithLifecycle()
    val failed by viewModel.undoFailed.collectAsStateWithLifecycle()
    var search by rememberSaveable { mutableStateOf("") }
    var undoBatch by rememberSaveable { mutableStateOf<Long?>(null) }
    val rows = books.filter { book ->
        book.title.contains(search.trim(), ignoreCase = true) ||
            book.author.contains(search.trim(), ignoreCase = true)
    }.sortedBy { it.title.lowercase() }
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item { Button(onClick = onImport, modifier = Modifier.testTag("myBooks.import")) {
            Text(stringResource(R.string.library_import_books))
        } }
        item {
            OutlinedTextField(
                value = search, onValueChange = { search = it }, singleLine = true,
                label = { Text(stringResource(R.string.my_books_search)) },
                modifier = Modifier.fillMaxWidth().testTag("myBooks.search"),
            )
        }
        latest?.let { batch -> item {
            TextButton(onClick = { undoBatch = batch.id }, modifier = Modifier.testTag("myBooks.undo")) {
                Text(stringResource(R.string.my_books_undo_import))
            }
        } }
        if (failed) item { Text(stringResource(R.string.import_write_failed)) }
        if (rows.isEmpty()) item {
            Text(stringResource(if (books.isEmpty()) R.string.my_books_empty else R.string.my_books_no_match))
        }
        items(rows) { book ->
            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag("myBooks.row")) {
                Text(book.title, style = MaterialTheme.typography.titleMedium)
                if (book.author.isNotEmpty()) Text(book.author)
                val details = listOf(book.format, book.language, book.status).filter(String::isNotBlank)
                if (details.isNotEmpty()) Text(details.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.my_books_audio_unchecked), style = MaterialTheme.typography.bodySmall)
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
