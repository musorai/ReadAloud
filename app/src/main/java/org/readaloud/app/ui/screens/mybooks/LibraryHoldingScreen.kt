// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.mybooks

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.readaloud.app.R
import org.readaloud.app.data.imports.LibraryAudioOption
import org.readaloud.app.data.imports.LibraryAudioState
import org.readaloud.app.data.imports.LibraryFileFormat
import org.readaloud.app.data.imports.LibraryFormatGroup
import org.readaloud.app.data.imports.LibraryReadingStatus
import org.readaloud.app.ui.screens.search.sourceLabelRes

@Composable
fun LibraryHoldingScreen(
    holdingId: String,
    onRecording: (LibraryAudioOption) -> Unit,
    viewModel: MyBooksViewModel = hiltViewModel(),
) {
    val holdings by viewModel.holdings.collectAsStateWithLifecycle()
    val audioEvidence by viewModel.audioEvidence.collectAsStateWithLifecycle()
    val scanInfo by viewModel.scanInfo.collectAsStateWithLifecycle()
    val checking by viewModel.checkingPersonal.collectAsStateWithLifecycle()
    val writeFailed by viewModel.writeFailed.collectAsStateWithLifecycle()
    val current = holdings
    if (current == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    val holding = current.firstOrNull { it.key.routeId == holdingId }
    if (holding == null) {
        Text(stringResource(R.string.my_books_no_match), modifier = Modifier.padding(16.dp))
        return
    }

    var linkCandidate by remember(holding.key) { mutableStateOf<LibraryAudioOption?>(null) }
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).testTag("myBooks.detail"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(holding.book.title, style = MaterialTheme.typography.headlineSmall)
        if (holding.book.author.isNotBlank()) Text(holding.book.author)
        if (holding.book.narrator.isNotBlank()) Text(holding.book.narrator)
        if (holding.book.series.isNotBlank()) {
            Text(listOf(holding.book.series, holding.book.seriesPosition).filter(String::isNotBlank).joinToString(" · "))
        }
        Text(listOf(stringResource(holding.key.source.label()), holding.book.library).filter(String::isNotBlank).joinToString(" · "))
        Text(stringResource(holding.format.label()))
        val evidence = audioEvidence[holdingId]
        Text(stringResource((evidence?.state ?: LibraryAudioState.UNCHECKED).label()))
        evidence?.checkedAt?.let { Text(stringResource(R.string.my_books_audio_checked, libraryDate(it))) }
        if (scanInfo.personalSourceEnabled) {
            OutlinedButton(onClick = { viewModel.checkPersonal(holding) }, enabled = !checking,
                modifier = Modifier.testTag("myBooks.checkPersonal")) {
                Text(stringResource(if (checking) R.string.my_books_checking else R.string.my_books_check_personal))
            }
        }
        val linked = holding.linkedRecording
        if (linked != null) TextButton(onClick = { viewModel.setLinkedRecording(holding.key, null) }) {
            Text(stringResource(R.string.my_books_unlink_recording))
        }
        evidence?.options.orEmpty().forEach { recording ->
            if (!recording.seriesId.isNullOrBlank()) {
                org.readaloud.app.ui.components.SeriesLink(recording.source, recording.id, recording.seriesName,
                    recording.seriesId, recording.seriesPosition)
            }
            TextButton(onClick = { onRecording(recording) }) {
                Text(listOf(recording.title, stringResource(sourceLabelRes(recording.source)), recording.narrator)
                    .filterNotNull().filter(String::isNotBlank).joinToString(" · "))
            }
            if (linked?.let { it.id == recording.id && it.source == recording.source && it.account == recording.account } != true) {
                TextButton(onClick = { linkCandidate = recording }) {
                    Text(stringResource(R.string.my_books_link_recording))
                }
            }
        }

        CollectionMenu(stringResource(holding.status.label()), "myBooks.detail.status") {
            LibraryReadingStatus.entries.forEach { status ->
                item(stringResource(status.label())) { viewModel.setCompletion(holding.key, status) }
            }
            if (holding.completionOverride != null) {
                item(stringResource(R.string.my_books_imported_value)) { viewModel.setCompletion(holding.key, null) }
            }
        }
        CollectionMenu(starsLabel(holding.rating ?: 0f), "myBooks.detail.rating") {
            for (stars in 0..5) {
                item(starsLabel(stars)) { viewModel.setRating(holding.key, stars.takeIf { it > 0 }) }
            }
            if (holding.hasRatingOverride) {
                item(stringResource(R.string.my_books_imported_value)) { viewModel.restoreImportedRating(holding.key) }
            }
        }
        if (writeFailed) Text(stringResource(R.string.import_write_failed))
    }
    linkCandidate?.let { recording ->
        AlertDialog(
            onDismissRequest = { linkCandidate = null },
            title = { Text(stringResource(R.string.my_books_link_recording)) },
            text = { Text(stringResource(R.string.my_books_link_prompt, holding.book.title, recording.title)) },
            confirmButton = {
                Button(onClick = {
                    viewModel.setLinkedRecording(holding.key, recording)
                    linkCandidate = null
                }) { Text(stringResource(R.string.my_books_link_recording)) }
            },
            dismissButton = { TextButton(onClick = { linkCandidate = null }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }

}

internal class CollectionMenuScope(private val close: () -> Unit) {
    @Composable
    fun item(title: String, onClick: () -> Unit) {
        DropdownMenuItem(text = { Text(title) }, onClick = { close(); onClick() })
    }
}

@Composable
internal fun CollectionMenu(label: String, tag: String, content: @Composable CollectionMenuScope.() -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.testTag(tag)) { Text(label) }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            CollectionMenuScope { expanded = false }.content()
        }
    }
}

@Composable
internal fun starsLabel(stars: Int) = if (stars == 0) stringResource(R.string.my_books_unrated)
else pluralStringResource(R.plurals.my_books_rating, stars, stars)

@Composable
internal fun starsLabel(stars: Float): String = when {
    stars == 0f -> stringResource(R.string.my_books_unrated)
    stars % 1f == 0f -> starsLabel(stars.toInt())
    else -> java.text.NumberFormat.getNumberInstance(LocalConfiguration.current.locales[0]).format(stars)
}

internal fun LibraryFileFormat.label() = when (this) {
    LibraryFileFormat.CSV -> R.string.my_books_source_csv
    LibraryFileFormat.JSON -> R.string.my_books_source_json
    LibraryFileFormat.GOODREADS -> R.string.my_books_source_goodreads
    LibraryFileFormat.KINDLE -> R.string.my_books_source_kindle
    LibraryFileFormat.AUDIBLE -> R.string.my_books_source_audible
}

internal fun LibraryFormatGroup.label() = when (this) {
    LibraryFormatGroup.UNKNOWN -> R.string.my_books_format_unknown
    LibraryFormatGroup.EBOOK -> R.string.my_books_format_ebook
    LibraryFormatGroup.AUDIOBOOK -> R.string.my_books_format_audio
    LibraryFormatGroup.PRINT -> R.string.my_books_format_print
}

internal fun LibraryReadingStatus.label() = when (this) {
    LibraryReadingStatus.UNKNOWN -> R.string.my_books_status_unknown
    LibraryReadingStatus.UNREAD -> R.string.my_books_status_unread
    LibraryReadingStatus.READING -> R.string.my_books_status_reading
    LibraryReadingStatus.FINISHED -> R.string.my_books_status_finished
}


internal fun LibraryAudioState.label() = when (this) {
    LibraryAudioState.UNCHECKED -> R.string.my_books_audio_unchecked
    LibraryAudioState.FOUND -> R.string.my_books_audio_found
    LibraryAudioState.NO_MATCH -> R.string.my_books_audio_no_match
    LibraryAudioState.INCOMPLETE -> R.string.my_books_audio_incomplete
    LibraryAudioState.FAILED -> R.string.my_books_audio_failed
}

internal fun libraryDate(time: Long): String =
    java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT)
        .format(java.util.Date(time))
