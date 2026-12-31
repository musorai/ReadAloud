// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.data.local.db.dao.ProviderObservationDao
import org.readaloud.app.data.local.db.entity.ProviderObservationEntity
import org.readaloud.app.domain.model.ExternalCatalogUnavailableException
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.ExternalSearchPage
import org.readaloud.app.domain.model.SubmittedQueryToken
import org.readaloud.app.domain.repository.ExternalCatalogRepository
import org.readaloud.app.domain.repository.ObservationKind
import org.readaloud.app.util.DiscoveryClock

/**
 * The external search stream against fakes and a controlled clock: the
 * negative-cache contract (15-min no-match, failures never cached), retention
 * of verified listings, per-provider isolation, and in-flight coalescing
 * (discovery design section 8).
 */
class ExternalSearchOrchestratorTest {

    private class ControlledClock(var now: Long = 1_700_000_000_000L) : DiscoveryClock {
        override fun nowEpochMs(): Long = now
    }

    private class FakeObservationDao : ProviderObservationDao {
        val rows = mutableMapOf<String, ProviderObservationEntity>()
        private fun key(e: ProviderObservationEntity) = "${e.providerId}|${e.market}|${e.entityKind}|${e.entityId}"
        override suspend fun upsert(observation: ProviderObservationEntity) {
            rows[key(observation)] = observation
        }
        override suspend fun get(providerId: String, market: String, entityKind: String, entityId: String) =
            rows["${providerId}|${market}|${entityKind}|${entityId}"]
        override suspend fun getFreshPartition(providerId: String, market: String, entityKind: String, nowEpochMs: Long) =
            rows.values.filter {
                it.providerId == providerId && it.market == market &&
                    it.entityKind == entityKind && it.expiresAt > nowEpochMs
            }
        override suspend fun purgeExpired(nowEpochMs: Long) {
            rows.entries.removeAll { it.value.expiresAt <= nowEpochMs }
        }
        override suspend fun purgeStaleMatcherVersions(matcherVersion: String) {
            rows.entries.removeAll { it.value.entityKind == "AMBIGUOUS" && it.value.matcherVersion != matcherVersion }
        }
    }

    /** Two fake providers: US+GB supported; scripted pages and call counts. */
    private inner class FakeProvider(
        override val provider: ExternalProviderId,
        private val gate: CompletableDeferred<Unit>? = null,
        private val behavior: FakeProvider.() -> ExternalSearchPage = { emptyPage() },
    ) : ExternalCatalogRepository {
        var searchCalls = 0

        override fun supports(storefront: String): Boolean = storefront in setOf("US", "GB")

        override suspend fun search(query: String, storefront: String, page: Int): ExternalSearchPage {
            searchCalls++
            gate?.await()
            return behavior()
        }

        fun emptyPage() = ExternalSearchPage(listings = emptyList(), hasMore = false)

        fun pageOf(vararg ids: String) = ExternalSearchPage(
            listings = ids.map { id ->
                ExternalListing(
                    provider = provider, storefront = "US", listingId = id,
                    title = "T$id", author = "A", narrator = null, coverUrl = null,
                    detailUrl = "https://example.invalid/pd/$id", price = null, currency = null,
                    rating = null, language = null,
                )
            },
            hasMore = false,
        )
    }

    private fun orchestrator(vararg providers: ExternalCatalogRepository, clock: ControlledClock = ControlledClock()): Pair<ExternalSearchOrchestrator, FakeObservationDao> {
        val dao = FakeObservationDao()
        val orchestrator = ExternalSearchOrchestrator(
            providers = providers.toSet(),
            observations = RoomProviderObservationRepository(dao, clock),
            json = Json,
        )
        return orchestrator to dao
    }

    private fun token(text: String = "dune", storefront: String = "US") =
        SubmittedQueryToken.of(text, storefront)

    @Test
    fun submittedProvidersRestrictDispatchAndCacheBeforeSearch() = runTest {
        val audible = FakeProvider(ExternalProviderId.AUDIBLE) { pageOf("A1") }
        val apple = FakeProvider(ExternalProviderId.APPLE_BOOKS) { pageOf("P1") }
        val (service, dao) = orchestrator(audible, apple)
        val events = service.stream(token().restrictTo(setOf(apple.provider)), 1).toList()
        assertEquals(0, audible.searchCalls)
        assertEquals(1, apple.searchCalls)
        assertTrue(events.last() is ExternalSearchEvent.ProviderMatches)
        assertEquals(1, dao.rows.size)
        assertTrue(service.stream(token().restrictTo(emptySet()), 2).toList().isEmpty())
        assertEquals(1, apple.searchCalls)
    }

    @Test
    fun matchesStreamAndVerifiedListingsAreRetained() = runTest {
        val audible = FakeProvider(ExternalProviderId.AUDIBLE) { pageOf("A1", "A2") }
        val (orchestrator, dao) = orchestrator(audible)

        val events = orchestrator.stream(token(), generation = 1).toList()

        assertTrue(events[0] is ExternalSearchEvent.ProviderPending)
        val matches = events[1] as ExternalSearchEvent.ProviderMatches
        assertEquals(listOf("A1", "A2"), matches.listings.map { it.listingId })
        // Both listing observations retained (24-h partition).
        assertNotNull(dao.rows["AUDIBLE|US|LISTING|A1"])
        assertNotNull(dao.rows["AUDIBLE|US|LISTING|A2"])
    }

    @Test
    fun confirmedNoMatchIsNegativeCachedFifteenMinutes() = runTest {
        val audible = FakeProvider(ExternalProviderId.AUDIBLE)
        val (orchestrator, dao) = orchestrator(audible)

        orchestrator.stream(token(), generation = 1).toList()
        assertEquals(1, audible.searchCalls)
        // The row exists with the design TTL.
        val row = dao.rows["AUDIBLE|US|NO_MATCH|dune"]!!
        assertEquals(ObservationKind.NO_MATCH.name, row.entityKind)
        assertEquals(RoomProviderObservationRepository.NO_MATCH_TTL_MS, row.expiresAt - row.observedAt)

        // Inside the window: the second submission makes NO provider call.
        orchestrator.stream(token(), generation = 2).toList()
        assertEquals(1, audible.searchCalls)
        assertTrue(
            orchestrator.stream(token(), generation = 3).toList()[1] is ExternalSearchEvent.ProviderNoMatch,
        )
    }

    @Test
    fun failuresAreNeverNegativeCached() = runTest {
        val failing = FakeProvider(ExternalProviderId.AUDIBLE) {
            throw ExternalCatalogUnavailableException(ExternalProviderId.AUDIBLE, "HTTP 500")
        }
        val (orchestrator, dao) = orchestrator(failing)

        val events = orchestrator.stream(token(), generation = 1).toList()
        assertTrue(events[1] is ExternalSearchEvent.ProviderUnavailable)

        // No NO_MATCH row exists, and the next attempt calls again.
        assertTrue(dao.rows.values.none { it.entityKind == ObservationKind.NO_MATCH.name })
        orchestrator.stream(token(), generation = 2).toList()
        assertEquals(2, failing.searchCalls)
    }

    @Test
    fun unsupportedStorefrontIsNotQueried() = runTest {
        val audible = FakeProvider(ExternalProviderId.AUDIBLE)
        val (orchestrator, _) = orchestrator(audible)

        val outcomes = orchestrator.initialOutcomes("RU")

        assertTrue(outcomes.all { it.status.name == "NOT_QUERIED" })
        orchestrator.stream(token(storefront = "RU"), generation = 1).toList()
        assertEquals(0, audible.searchCalls)
    }

    @Test
    fun identicalInFlightRequestsCoalesceIntoOneTransportCall() = runTest {
        val gate = CompletableDeferred<Unit>()
        val audible = FakeProvider(ExternalProviderId.AUDIBLE, gate = gate) { pageOf("A1") }
        val (orchestrator, _) = orchestrator(audible)

        val first = async { orchestrator.stream(token(), generation = 1).toList() }
        val second = async { orchestrator.stream(token(), generation = 1).toList() }
        // Both collectors are parked on the same shared transport call.
        gate.complete(Unit)
        val firstEvents = first.await()
        val secondEvents = second.await()

        assertEquals(1, audible.searchCalls)
        assertTrue(firstEvents[1] is ExternalSearchEvent.ProviderMatches)
        assertTrue(secondEvents[1] is ExternalSearchEvent.ProviderMatches)
    }

    @Test
    fun perProviderFailureIsolatesTheOtherProvider() = runTest {
        val failing = FakeProvider(ExternalProviderId.AUDIBLE) {
            throw ExternalCatalogUnavailableException(ExternalProviderId.AUDIBLE, "down")
        }
        val apple = FakeProvider(ExternalProviderId.APPLE_BOOKS) { pageOf("P1") }
        val (orchestrator, _) = orchestrator(failing, apple)

        val events = orchestrator.stream(token(), generation = 1).toList()

        val unavailable = events.filterIsInstance<ExternalSearchEvent.ProviderUnavailable>()
        val matches = events.filterIsInstance<ExternalSearchEvent.ProviderMatches>()
        assertEquals(1, unavailable.size)
        assertEquals(ExternalProviderId.APPLE_BOOKS, matches.single().provider)
        assertEquals("P1", matches.single().listings.single().listingId)
    }
}
