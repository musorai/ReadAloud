// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.work

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryQuery
import org.readaloud.app.domain.model.DiscoveryResults
import org.readaloud.app.domain.model.MetadataAvailability
import org.readaloud.app.domain.model.SourceOutcome
import org.readaloud.app.domain.model.SourceStatus
import org.readaloud.app.domain.model.TrackedWork
import org.readaloud.app.domain.repository.DiscoveryRepository
import org.readaloud.app.domain.repository.TrackedWorkRepository

/**
 * The work page's availability verdict (review remediation F8.7 review round,
 * minor 13): FOUND/NONE and `foundBooks` come from the shared WorkIdentity
 * title+author matcher (M44), and the incompleteness verdict is the shared
 * `DiscoveryResults.isCompleteCheck()` predicate (major 3).
 */
class WorkViewModelTest {

    private class FakeDiscovery(private val results: DiscoveryResults?) : DiscoveryRepository {
        override suspend fun enabledSources(): List<BookSource> = emptyList()
        override suspend fun search(query: DiscoveryQuery): DiscoveryResults =
            results ?: throw java.io.IOException("search failed")
    }

    private class FakeTracked : TrackedWorkRepository {
        override fun observeAll(): Flow<List<TrackedWork>> = flowOf(emptyList())
        override suspend fun nextForRecheck(limit: Int): List<TrackedWork> = emptyList()
        override suspend fun get(workKey: String): TrackedWork? = null
        override suspend fun track(work: TrackedWork) = Unit
        override suspend fun untrack(workKey: String) = Unit
        override suspend fun recordCheck(workKey: String, checkedAt: Long) = Unit
        override suspend fun recordAttempt(workKey: String, attemptedAt: Long) = Unit
    }

    private fun viewModel(results: DiscoveryResults?) = WorkViewModel(
        discoveryRepository = FakeDiscovery(results),
        trackedWorkRepository = FakeTracked(),
        savedStateHandle = SavedStateHandle(
            mapOf(
                "workKey" to "OL1W",
                "title" to "Dune",
                "author" to "Frank%20Herbert",
                "provider" to "openlibrary",
            ),
        ),
    )

    private fun book(title: String, author: String?) = Book(
        id = "lv1",
        source = BookSource.LIBRIVOX,
        title = title,
        author = author ?: "",
    )

    @Before
    fun setUp() {
        // viewModelScope launches on Main; run everything eagerly.
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun aTitleOnlyMatchWithADifferentAuthorIsNotARecording() = runTest {
        // M44: the search returns fuzzy hits; only the identity match grounds
        // the verdict, and foundBooks counts matched recordings only.
        val vm = viewModel(
            DiscoveryResults(
                books = listOf(
                    book("Dune", "Someone Else"),
                    book("Dune Messiah", "Frank Herbert"),
                ),
                outcomes = listOf(SourceOutcome(BookSource.LIBRIVOX, SourceStatus.OK)),
            ),
        )
        val state = vm.uiState.first { !it.loading }
        assertEquals(MetadataAvailability.NONE_IN_SOURCES, state.availability)
        assertEquals(0, state.foundBooks)
        assertFalse(state.checkIncomplete)
    }

    @Test
    fun anIdentityMatchIsFoundAndCountsTheMatchedRecordings() = runTest {
        val vm = viewModel(
            DiscoveryResults(
                books = listOf(
                    book("Dune", "Someone Else"),
                    book("Dune", "Frank Herbert"),
                ),
                outcomes = listOf(
                    SourceOutcome(BookSource.LIBRIVOX, SourceStatus.OK),
                    SourceOutcome(BookSource.INTERNET_ARCHIVE, SourceStatus.OK),
                ),
            ),
        )
        val state = vm.uiState.first { !it.loading }
        assertEquals(MetadataAvailability.FOUND_IN_SOURCES, state.availability)
        assertEquals(1, state.foundBooks)
        assertFalse(state.checkIncomplete)
    }

    @Test
    fun aFailedOutcomeIsIncompleteAndUnknown() = runTest {
        val vm = viewModel(
            DiscoveryResults(
                books = emptyList(),
                outcomes = listOf(SourceOutcome(BookSource.LIBRIVOX, SourceStatus.FAILED)),
            ),
        )
        val state = vm.uiState.first { !it.loading }
        assertEquals(MetadataAvailability.UNKNOWN, state.availability)
        assertTrue(state.checkIncomplete)
    }

    @Test
    fun aPartialPageIsIncomplete() {
        // major 3: the shared predicate also treats a page that reported
        // itself partial as incompleteness.
        val results = DiscoveryResults(
            outcomes = listOf(SourceOutcome(BookSource.LIBRIVOX, SourceStatus.OK)),
            partialPages = true,
        )
        assertFalse(results.isCompleteCheck())
    }

    @Test
    fun anEmptyFanOutIsIncomplete() {
        val results = DiscoveryResults(books = emptyList())
        assertFalse(results.isCompleteCheck())
    }

    @Test
    fun aThrownSearchIsIncompleteAndUnknown() = runTest {
        val vm = viewModel(results = null) // the fake throws
        val state = vm.uiState.first { !it.loading }
        assertEquals(MetadataAvailability.UNKNOWN, state.availability)
        assertTrue(state.checkIncomplete)
    }
}
