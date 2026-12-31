// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.data.local.prefs.SettingsRepositoryImpl
import org.readaloud.app.data.remote.enrichment.OlDoc
import org.readaloud.app.data.remote.enrichment.OlSearchResponse
import org.readaloud.app.data.remote.enrichment.OpenLibraryApi
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ListeningCategory
import org.readaloud.app.domain.model.DiscoveryQuery
import org.readaloud.app.domain.model.DiscoveryResults
import org.readaloud.app.domain.model.MetadataAvailability
import org.readaloud.app.domain.model.SourceOutcome
import org.readaloud.app.domain.model.SourceStatus

/**
 * Expanded discovery rules (UNIFIED_DISCOVER_DESIGN.md 5.4), tested without a
 * UI: the privacy gates, the verified-match exclusion, the three-state
 * availability and the failure semantics.
 */
class ExpandedDiscoveryTest {

    private class FakeOlApi : OpenLibraryApi {
        var response: OlSearchResponse? = null
        var throwOnCall: Exception? = null
        val capturedUrls = mutableListOf<String>()

        override suspend fun searchWorks(url: String): OlSearchResponse {
            capturedUrls.add(url)
            throwOnCall?.let { throw it }
            return response ?: OlSearchResponse()
        }
    }

    private class FakeSettings : org.readaloud.app.domain.repository.SettingsRepository {
        val state = MutableStateFlow(AppSettings())
        override val settings: Flow<AppSettings> = state
        override suspend fun setEnabledSources(sources: List<String>) {
            state.value = state.value.copy(enabledSources = sources)
        }
        override suspend fun setSourceEnabled(sourceName: String, enabled: Boolean) {
            // Mirror the REAL repository (M29, re-check MINOR-5): the toggle
            // modifies the EFFECTIVE source list and carries the collapse rule.
            val settings = state.value
            val current = org.readaloud.app.domain.model.DiscoveryScope
                .enabledSources(settings).map { it.name }.toMutableList()
            if (enabled) {
                if (sourceName !in current) current.add(sourceName)
            } else {
                current.remove(sourceName)
            }
            val next =
                if (current.toSet() == org.readaloud.app.domain.model.DiscoveryScope
                        .defaultEnabledNames(settings) &&
                    current.none { it in org.readaloud.app.domain.model.DiscoveryScope.optInNames }
                ) {
                    emptyList()
                } else {
                    current
                }
            state.value = settings.copy(enabledSources = next)
        }
        override suspend fun addSkippedSeriesId(id: String) {}
        override suspend fun removeSkippedSeriesId(id: String) {}
        override suspend fun addPreferredLanguage(tag: String) {}
        override suspend fun removePreferredLanguage(tag: String) {}
        override suspend fun clearPreferredLanguages() {}
        override suspend fun clearHiddenShelves() {}
        override suspend fun setShelfHidden(typeName: String, visible: Boolean) {}
        override suspend fun moveSourcePriority(category: ListeningCategory, source: BookSource?, by: Int) = error("unused")

        override suspend fun moveShelf(typeName: String, up: Boolean) {}
        override suspend fun setUpdateTypeMuted(typeName: String, muted: Boolean) {}
        override suspend fun setBrowseSort(sort: org.readaloud.app.domain.model.BrowseSort) {}
        override suspend fun setPlaybackSpeed(speed: Float) {}
        override suspend fun setSkipIntervalSeconds(seconds: Int) {}
        override suspend fun setCacheLimitBytes(bytes: Long) {}
        override suspend fun setAutoCleanup(enabled: Boolean) {}
        override suspend fun setAbsLibraryId(id: String) {}
        override suspend fun setAbsFolderId(id: String) {}
        override suspend fun setAbsLibrarySelection(libraryId: String, folderId: String) {}
        override suspend fun clearAbsConnection() {}
        override suspend fun setAbsWifiOnly(enabled: Boolean) {}
        override suspend fun setDownloadDestination(destination: org.readaloud.app.domain.model.DownloadDestination) {}
        override suspend fun setRememberDownloadDestination(remember: Boolean) {}
        override suspend fun setPreferredLanguages(languages: List<String>) {}
        override suspend fun setSkippedSeriesIds(ids: List<String>) {}
        override suspend fun addDismissedRecommendation(key: String) {}
        override suspend fun removeDismissedRecommendation(key: String) {}
        override suspend fun setEnrichmentEnabled(enabled: Boolean) {}
        override suspend fun setExpansionDisclosureAccepted(accepted: Boolean) {}
        override suspend fun setShelfOrder(types: List<String>) {}
        override suspend fun restoreShelfDefaults() {}
        override suspend fun setUpdateNotificationsEnabled(enabled: Boolean) {}
        override suspend fun setMutedUpdateTypes(types: List<String>) {}
        override suspend fun setUpdateDigest(digest: org.readaloud.app.domain.model.UpdateDigest) {}
        override suspend fun setNarrationPreference(preference: org.readaloud.app.domain.model.NarrationPreference) {}
        override suspend fun setDiscoveryInterestGenreIds(ids: List<String>) {}
        override suspend fun saveDiscoveryInterests(
            ids: List<String>,
            favourites: List<org.readaloud.app.domain.model.DiscoveryFavourite>,
        ) = Unit
        override suspend fun setDiscoveryInterestSetupDone(done: Boolean) {}
        override suspend fun setIncludeExternalInRecommendations(enabled: Boolean) {}
        override suspend fun setSearchProvider(provider: org.readaloud.app.domain.model.ExternalProviderId, enabled: Boolean) = error("unused")
        override suspend fun setSearchExternalServices(enabled: Boolean) {}
        override suspend fun setExternalSearchDisclosureSeen(seen: Boolean) {}
        override suspend fun setDiscoveryStorefront(storefront: String) {}
        override suspend fun lastDigestAt(): Long? = null
        override suspend fun setLastDigestAt(epochMs: Long) {}
    }

    private fun book(id: String, title: String) =
        Book(id = id, source = BookSource.LIBRIVOX, title = title, author = "A")

    private fun okOutcomes(vararg sources: BookSource) =
        sources.map { SourceOutcome(it, SourceStatus.OK) }

    private fun repo(api: FakeOlApi = FakeOlApi(), settings: AppSettings = AppSettings()):
        Pair<OpenLibraryDiscoveryRepository, FakeSettings> {
        val fakeSettings = FakeSettings()
        fakeSettings.state.value = settings
        return OpenLibraryDiscoveryRepository(api, fakeSettings) to fakeSettings
    }

    @Test
    fun emptyEffectiveScopeBlocksCachedAndUncachedExpansion() = runTest {
        val api = FakeOlApi()
        api.response = OlSearchResponse(docs = listOf(OlDoc(key = "/works/OL1W", title = "Dune")))
        val (repository, settings) = repo(api)
        val publicQuery = DiscoveryQuery(text = "dune")
        assertEquals(1, repository.expand(publicQuery, DiscoveryResults()).works.size)
        settings.state.value = AppSettings(
            discoverySourceMode = org.readaloud.app.domain.model.DiscoverySourceMode.EXPLICIT,
        )
        assertTrue(repository.expand(publicQuery, DiscoveryResults()).works.isEmpty())
        assertTrue(repository.expand(
            DiscoveryQuery(text = "another", sources = listOf(BookSource.ABS_SERVER)),
            DiscoveryResults(),
            confirmedPrivateScope = true,
        ).works.isEmpty())
        assertEquals(1, api.capturedUrls.size)
    }

    @Test
    fun personalOnlyScopeIsNotSentWithoutExplicitConfirmation() = runTest {
        val (repository, _) = repo(
            settings = AppSettings(absUrl = "http://abs.example", absUsername = "reader"),
        )
        val query = DiscoveryQuery(text = "dune", sources = listOf(BookSource.ABS_SERVER))
        val results = repository.expand(query, DiscoveryResults(outcomes = okOutcomes(BookSource.ABS_SERVER)))
        assertTrue("personal-only scope must not silently go external", results.scopeBlocked)
        assertTrue(results.works.isEmpty())
    }

    @Test
    fun personalOnlyScopeProceedsWithExplicitConfirmation() = runTest {
        val api = FakeOlApi()
        api.response = OlSearchResponse(docs = listOf(OlDoc(key = "/works/OL1W", title = "Dune")))
        val (repository, _) = repo(
            api,
            settings = AppSettings(absUrl = "http://abs.example", absUsername = "reader"),
        )
        val query = DiscoveryQuery(text = "dune", sources = listOf(BookSource.ABS_SERVER))
        val results = repository.expand(
            query,
            DiscoveryResults(outcomes = okOutcomes(BookSource.ABS_SERVER)),
            confirmedPrivateScope = true,
        )
        assertFalse(results.scopeBlocked)
        assertEquals(1, results.works.size)
        assertEquals("Dune", results.works[0].title)
    }

    @Test
    fun verifiedTitleMatchesStayWithTheirRecordings() = runTest {
        val api = FakeOlApi()
        api.response = OlSearchResponse(
            docs = listOf(
                OlDoc(key = "/works/OL1W", title = "Dune"),
                OlDoc(key = "/works/OL2W", title = "Dune Messiah"),
            ),
        )
        val (repository, _) = repo(api)
        val available = DiscoveryResults(
            books = listOf(book("b1", "dune")), // case/whitespace-insensitive match
            outcomes = okOutcomes(BookSource.LIBRIVOX),
        )
        val results = repository.expand(DiscoveryQuery(text = "dune"), available)
        // The exact match belongs with its recording, not a second card.
        assertEquals(listOf("Dune Messiah"), results.works.map { it.title })
    }

    @Test
    fun availabilityIsThreeStateAndNeverAGlobalClaim() = runTest {
        val api = FakeOlApi()
        api.response = OlSearchResponse(docs = listOf(OlDoc(key = "/works/OL1W", title = "Other Work")))
        val (repository, _) = repo(api)
        val query = DiscoveryQuery(text = "dune")

        // Every source answered: "none in your sources".
        val complete = repository.expand(
            query,
            DiscoveryResults(outcomes = okOutcomes(BookSource.LIBRIVOX, BookSource.INTERNET_ARCHIVE)),
        )
        assertEquals(MetadataAvailability.NONE_IN_SOURCES, complete.works.single().availability)

        // A timed-out source: "check incomplete", never unavailability.
        val incomplete = repository.expand(
            query,
            DiscoveryResults(
                outcomes = okOutcomes(BookSource.LIBRIVOX) +
                    SourceOutcome(BookSource.INTERNET_ARCHIVE, SourceStatus.TIMED_OUT),
            ),
        )
        assertEquals(MetadataAvailability.UNKNOWN, incomplete.works.single().availability)

        // No sources enabled: availability cannot be checked.
        val noSources = repository.expand(query, DiscoveryResults())
        assertEquals(MetadataAvailability.UNKNOWN, noSources.works.single().availability)
    }

    @Test
    fun failureIsReportedAndNeverCachedAsEmpty() = runTest {
        val api = FakeOlApi()
        api.throwOnCall = java.io.IOException("offline")
        val (repository, _) = repo(api)
        val results = repository.expand(
            DiscoveryQuery(text = "dune"),
            DiscoveryResults(outcomes = okOutcomes(BookSource.LIBRIVOX)),
        )
        assertTrue(results.failed)
        assertTrue(results.works.isEmpty())

        // A later success is not masked by the failed attempt.
        api.throwOnCall = null
        api.response = OlSearchResponse(docs = listOf(OlDoc(key = "/works/OL1W", title = "Dune")))
        val retry = repository.expand(
            DiscoveryQuery(text = "dune"),
            DiscoveryResults(outcomes = okOutcomes(BookSource.LIBRIVOX)),
        )
        assertFalse(retry.failed)
        assertEquals(1, retry.works.size)
    }

    @Test
    fun onlyTheQueryTextLeavesTheDevice() = runTest {
        val api = FakeOlApi()
        api.response = OlSearchResponse(docs = listOf(OlDoc(key = "/works/OL1W", title = "Dune")))
        val (repository, _) = repo(
            api,
            settings = AppSettings(absUrl = "http://private-abs.example", absLibraryId = "secret-lib"),
        )
        repository.expand(
            DiscoveryQuery(text = "dune"),
            DiscoveryResults(outcomes = okOutcomes(BookSource.LIBRIVOX)),
        )
        val url = api.capturedUrls.single()
        // The bibliographic query carries the title only: no server address,
        // no library identifier, no listening history (design 5.4 privacy).
        assertTrue(url.contains("title=dune"))
        assertFalse(url.contains("private-abs"))
        assertFalse(url.contains("secret-lib"))
    }

    @Test
    fun resultsAreBounded() = runTest {
        val api = FakeOlApi()
        api.response = OlSearchResponse(
            docs = (1..25).map { OlDoc(key = "/works/OL${it}W", title = "Work $it") },
        )
        val (repository, _) = repo(api)
        val results = repository.expand(
            DiscoveryQuery(text = "work"),
            DiscoveryResults(outcomes = okOutcomes(BookSource.LIBRIVOX)),
        )
        assertEquals(10, results.works.size)
        assertTrue(api.capturedUrls.single().contains("limit=10"))
    }
}