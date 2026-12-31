// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.mybooks

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import org.readaloud.app.R
import org.readaloud.app.data.imports.LibraryImportRepository
import org.readaloud.app.data.imports.completedRecordingLinks
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.toDomain
import org.readaloud.app.domain.model.*
import org.readaloud.app.domain.repository.PlaybackRepository
import org.readaloud.app.domain.repository.SeriesRepository
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.ui.components.BookCover
import org.readaloud.app.ui.components.SeriesLink
import org.readaloud.app.ui.screens.search.sourceLabelRes

data class FinishedTitle(val key: String, val recordings: List<Book>, val played: Boolean)

internal fun Book.completionKey() = workKey?.takeIf(String::isNotBlank) ?: "rec:${source.name}:$id"

/** Only playback, explicit marks and listener-confirmed links establish completion.
 * Never infer a match from a title, or copy a position to another performance. */
@HiltViewModel
class ListenAgainViewModel @Inject constructor(
    imports: LibraryImportRepository,
    private val series: SeriesRepository,
    playback: PlaybackRepository,
    books: BookDao,
    settings: SettingsRepository,
) : ViewModel() {
    val titles = combine(imports.holdings, series.observeWorkStates(),
        playback.observeContinueListening(includeFinished = true), settings.settings,
    ) { holdings, marks, history, prefs ->
        val enabled = DiscoveryScope.enabledSources(prefs)
        val completed = history.filter { it.isFinished }.map { it.book }
        val played = completed.mapTo(hashSetOf()) { it.completionKey() }
        val linked = holdings.completedRecordingLinks(prefs, marks).map { link ->
            val holding = holdings.first { it.linkedRecording == link }
            Book(link.id, link.source, link.title, holding.book.author, narrator = link.narrator,
                workKey = link.workKey, seriesName = link.seriesName, seriesId = link.seriesId,
                seriesPosition = link.seriesPosition)
        }
        val known = (completed + linked).groupBy { it.completionKey() }
        val keys = known.keys + marks.filter { it.readElsewhere }.map { it.workKey }
        keys.mapNotNull { key ->
            val cached = when {
                key.startsWith("listing:") -> emptyList()
                key.startsWith("rec:") -> {
                    val pair = key.removePrefix("rec:")
                    listOfNotNull(books.getById(pair.substringAfter(':'), pair.substringBefore(':')))
                }
                else -> books.getByWorkKey(key)
            }
            val recordings = (known[key].orEmpty() + cached.map { it.toDomain() }.filter {
                it.source != BookSource.ABS_SERVER || known[key].orEmpty().any { recorded ->
                    recorded.source == it.source && recorded.id == it.id
                }
            }).filter { it.source in enabled }.distinctBy { it.source to it.id }
            if (recordings.isEmpty()) null else FinishedTitle(key, recordings, key in played)
        }
    }.flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun unmark(key: String) { viewModelScope.launch { series.setWorkRead(key, false) } }
}

@Composable
fun ListenAgainScreen(onRecording: (Book) -> Unit, model: ListenAgainViewModel = hiltViewModel()) {
    val titles by model.titles.collectAsStateWithLifecycle()
    LazyColumn(Modifier.fillMaxSize().testTag("listenAgain.list"), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (titles == null) item { CircularProgressIndicator() }
        else if (titles.isNullOrEmpty()) item { Text(stringResource(R.string.listen_again_empty)) }
        items(titles.orEmpty(), key = { it.key }) { work ->
            val first = work.recordings.first()
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BookCover(first.coverUrl, Modifier.size(64.dp, 88.dp))
                Column(Modifier.weight(1f)) {
                    Text(first.title, style = MaterialTheme.typography.titleMedium)
                    Text(first.author)
                    SeriesLink(first)
                    if (work.recordings.size > 1) Text(stringResource(R.string.listen_again_variants))
                    work.recordings.forEach { book ->
                        TextButton(onClick = { onRecording(book) },
                            modifier = Modifier.testTag("listenAgain.${book.source}.${book.id}")) {
                            Text(listOfNotNull(stringResource(sourceLabelRes(book.source)), book.narrator).joinToString(" · "))
                        }
                    }
                    if (!work.played) TextButton(onClick = { model.unmark(work.key) }) {
                        Text(stringResource(R.string.listen_again_unmark))
                    }
                }
            }
        }
    }
}
