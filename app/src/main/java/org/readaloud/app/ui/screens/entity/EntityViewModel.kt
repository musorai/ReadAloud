// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.entity

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.EntityPageKind
import org.readaloud.app.domain.model.EntityRefTarget
import org.readaloud.app.domain.repository.EntitySearchRepository
import org.readaloud.app.domain.repository.FollowRepository
import javax.inject.Inject

data class EntityUiState(
    val loading: Boolean = true,
    val books: List<Book> = emptyList(),
    val isFollowed: Boolean = false,
    /** True when the source does not support entity pages (never silently broadened). */
    val unsupported: Boolean = false,
    /** F5 review fix 4: the page fetch failed - an error, never "no books". */
    val loadFailed: Boolean = false,
    /** Review round 3, m3: the page omitted unvalidated candidates - it says so. */
    val incomplete: Boolean = false,
    /**
     * Series exposure (unified catalogue design 6): the series the books
     * carry, derived from the provider's own attribution - never invented.
     * [SeriesEntry.seriesId] null means label-only (no series page to open).
     */
    val series: List<SeriesEntry> = emptyList(),
)

data class SeriesEntry(
    val name: String,
    val count: Int,
    val source: BookSource,
    val seriesId: String?,
)

internal fun entitySourceFromStored(value: String?): BookSource? =
    value?.let { BookSource.fromStoredOrNull(it) }

/**
 * Phase 12: an entity page (author / series / narrator / genre). Books come
 * from the source's own filter vocabulary; the follow state is provider-scoped
 * (kind + source + id), so same-name entities on other sources stay separate.
 */
@HiltViewModel
class EntityViewModel @Inject constructor(
    private val entitySearchRepository: EntitySearchRepository,
    private val followRepository: FollowRepository,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    // F7.10 (M38): Navigation decoded the route arguments once; no second
    // decode (it corrupted "+" to space and threw on a trailing "%").
    val kind: EntityPageKind =
        EntityPageKind.fromStored(savedStateHandle["kind"]) ?: EntityPageKind.AUTHOR
    val source: BookSource = entitySourceFromStored(savedStateHandle["source"])
        ?: error("Unknown entity source")
    val id: String = savedStateHandle.get<String>("entityId").orEmpty()
    val name: String = savedStateHandle.get<String>("entityName").orEmpty()

    private val target = EntityRefTarget(kind, source, id, name)

    private val _uiState = MutableStateFlow(EntityUiState())
    val uiState: StateFlow<EntityUiState> = _uiState.asStateFlow()

    init {
        if (!entitySearchRepository.supports(source)) {
            _uiState.update { it.copy(loading = false, unsupported = true) }
        } else {
            viewModelScope.launch {
                // F5 review fix 4: a dead page is a NAMED error, never an
                // empty list that reads as "nothing here".
                val fetched = org.readaloud.app.util.catching {
                    entitySearchRepository.booksFor(target)
                }
                _uiState.update { state ->
                    fetched.fold(
                        onSuccess = { page ->
                            state.copy(
                                loading = false,
                                books = page.books,
                                incomplete = page.incomplete,
                                series = deriveSeries(page.books),
                            )
                        },
                        onFailure = { state.copy(loading = false, loadFailed = true) },
                    )
                }
            }
        }
        viewModelScope.launch {
            followRepository.observeFollows().collect { follows ->
                _uiState.update {
                    it.copy(
                        isFollowed = follows.any { f ->
                            f.source == source &&
                                f.externalId == id &&
                                f.type == org.readaloud.app.domain.model.FollowEntityType.fromStored(kind.name)
                        },
                    )
                }
            }
        }
    }

    fun toggleFollow() {
        val followType = org.readaloud.app.domain.model.FollowEntityType.fromStored(kind.name) ?: return
        val followed = _uiState.value.isFollowed
        viewModelScope.launch {
            if (followed) {
                followRepository.unfollow(followType, source, id)
            } else {
                followRepository.follow(followType, source, id, name)
            }
        }
    }

    /**
     * Series derived from the books' own series attribution: grouped by the
     * label the provider gives, ordered by book count then name. Books without
     * a series identity contribute a label-only entry.
     */
    private fun deriveSeries(books: List<Book>): List<SeriesEntry> =
        books.filter { !it.seriesName.isNullOrBlank() }
            .groupBy { it.seriesName!! }
            .map { (name, group) ->
                SeriesEntry(
                    name = name,
                    count = group.size,
                    source = group.first().source,
                    seriesId = group.first().seriesId,
                )
            }
            .sortedWith(compareByDescending<SeriesEntry> { it.count }.thenBy { it.name })
}