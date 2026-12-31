// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.discovery

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.launch
import org.readaloud.app.R
import org.readaloud.app.data.repository.ExternalSearchOrchestrator
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.ui.components.BookCover
import org.readaloud.app.util.catching

@HiltViewModel
class ListingSeriesViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val catalogue: ExternalSearchOrchestrator,
) : ViewModel() {
    val id = checkNotNull(handle.get<String>("id"))
    val origin = checkNotNull(handle.get<String>("origin"))
    val name = checkNotNull(handle.get<String>("name"))
    private val market = checkNotNull(handle.get<String>("market"))
    private var lastPage: Int? = null
    var firstPage by mutableStateOf(0)
        private set
    private var requested: Int? = null
    var rows by mutableStateOf(emptyList<ExternalListing>())
        private set
    var loading by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var more by mutableStateOf(true)
        private set

    fun retry() = load(requested)
    fun next() = load(lastPage?.plus(1))

    init { load() }

    fun load(page: Int? = null) {
        if (loading) return
        requested = page
        loading = true
        failed = false
        viewModelScope.launch {
            catching { catalogue.series(market, id, page, origin) }
                .onSuccess { result ->
                    if (lastPage != null && result.page < firstPage) {
                        rows = (result.listings + rows).distinctBy { it.listingId }
                        firstPage = result.page
                    } else {
                        if (lastPage == null) firstPage = result.page
                        rows = (rows + result.listings).distinctBy { it.listingId }
                        more = result.hasMore
                        lastPage = result.page
                    }
                }
                .onFailure { failed = true }
            loading = false
        }
    }
}

@Composable
fun ListingSeriesScreen(model: ListingSeriesViewModel = hiltViewModel(), open: (ExternalListing) -> Unit) {
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    var positioned by androidx.compose.runtime.saveable.rememberSaveable(model.origin) { mutableStateOf(false) }
    LaunchedEffect(model.rows.size) {
        if (!positioned) {
            val index = model.rows.indexOfFirst { it.listingId == model.origin }
            if (index >= 0) {
                if (index > 1) list.scrollToItem(index)
                positioned = true
            }
        }
    }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), state = list, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Text(model.name, style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.series_partial_catalog))
            if (model.firstPage > 0) TextButton(
                enabled = !model.loading,
                onClick = { model.load(model.firstPage - 1) },
            ) { Text(stringResource(R.string.series_earlier)) }
        }
        items(model.rows, key = ExternalListing::listingId) { listing ->
            val current = listing.listingId == model.origin
            val position = listing.series.firstOrNull { it.id == model.id }?.position
            Row(Modifier.fillMaxWidth().semantics { selected = current }.clickable { open(listing) },
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BookCover(listing.coverUrl, Modifier.size(60.dp, 80.dp))
                Column(Modifier.weight(1f)) {
                    if (current) Text(stringResource(R.string.series_selected_origin), color = MaterialTheme.colorScheme.primary)
                    Text(listOfNotNull(position, listing.title).joinToString(" · "), style = MaterialTheme.typography.titleMedium)
                    listing.author?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    listing.narrator?.let { Text(it) }
                    listing.rating?.let { org.readaloud.app.ui.components.PublishedRating(it, listing.narrator) }
                }
            }
        }
        item {
            when {
                model.loading -> CircularProgressIndicator()
                model.failed -> TextButton(onClick = model::retry) { Text(stringResource(R.string.common_retry)) }
                model.more -> TextButton(onClick = model::next) { Text(stringResource(R.string.chart_more)) }
                model.rows.isEmpty() -> Text(stringResource(R.string.chart_unavailable))
            }
        }
    }
}
