// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.data.local.prefs.DiscoveryProfileStore
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.RANK_DETAIL
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.SourceRatingEntry
import org.readaloud.app.domain.repository.ExternalChartsLoader
import org.readaloud.app.domain.repository.ObservationKind
import org.readaloud.app.domain.repository.ProviderObservation
import org.readaloud.app.testing.InMemoryPreferencesDataStore
import org.readaloud.app.testing.MapProviderObservationRepo
import org.readaloud.app.testing.TestSettingsRepository
import org.readaloud.app.testing.testDetailRatingsController
import org.readaloud.app.util.DiscoveryClock

/** Scriptable JVM gateway shared with the DiscoveryBook ViewModel race tests. */
internal class ScriptedLiveRatingLookup : LiveRatingLookup {
    val audibleCalls = mutableListOf<Pair<String, List<String>>>()
    val litresCalls = mutableListOf<Long>()
    var audibleResult: List<SourceRatingEntry> = emptyList()
    var litresResult: SourceRatingEntry? = null
    var audibleFailure: Exception? = null
    var litresFailure: Exception? = null
    var audibleGate: CompletableDeferred<Unit>? = null
    var litresGate: CompletableDeferred<Unit>? = null
    var audibleStarted: CompletableDeferred<Unit>? = null
    var litresStarted: CompletableDeferred<Unit>? = null

    override suspend fun audibleRatingsByAsins(
        storefront: String,
        asins: List<String>,
    ): List<SourceRatingEntry> {
        audibleCalls += storefront to asins
        audibleStarted?.complete(Unit)
        audibleGate?.await()
        audibleFailure?.let { throw it }
        return audibleResult
    }

    override suspend fun litresRatingById(id: Long): SourceRatingEntry? {
        litresCalls += id
        litresStarted?.complete(Unit)
        litresGate?.await()
        litresFailure?.let { throw it }
        return litresResult
    }
}

private class ScriptedChartsLoader : ExternalChartsLoader {
    val loadCalls = mutableListOf<String>()
    val ratingCalls = mutableListOf<Pair<ExternalProviderId, String>>()
    var ratingsResult: List<ExternalListing> = emptyList()
    var ratingsFailure: Exception? = null

    override suspend fun load(storefront: String): List<org.readaloud.app.domain.model.PopularRanking.Ranked.ChartRanked> {
        loadCalls += storefront
        throw AssertionError("network called")
    }

    override suspend fun loadRatings(
        provider: ExternalProviderId,
        storefront: String,
    ): List<ExternalListing> {
        ratingCalls += provider to storefront
        ratingsFailure?.let { throw it }
        return ratingsResult
    }
}

class DetailRatingsControllerTest {

    private class Fixture(
        initialSettings: AppSettings = AppSettings(),
    ) {
        var nowMs = 1_000_000L
        val settings = TestSettingsRepository(initialSettings)
        val observations = MapProviderObservationRepo { nowMs }
        val profileStore = DiscoveryProfileStore(InMemoryPreferencesDataStore())
        val charts = ScriptedChartsLoader()
        val live = ScriptedLiveRatingLookup()
        val clock = DiscoveryClock { nowMs }
        val json = Json { ignoreUnknownKeys = true }
        val snapshots = RatingSnapshotStore(observations, json, clock)
        val controller = testDetailRatingsController(
            settings = settings,
            observations = observations,
            profileStore = profileStore,
            clock = clock,
            charts = charts,
            live = live,
            snapshots = snapshots,
        )
    }

    private fun book(
        source: BookSource = BookSource.LIBRIVOX,
        id: String = "local-1",
        title: String = "Dune",
        author: String = "Frank Herbert",
        narrator: String? = "Simon Vance",
        language: String? = "en",
        rating: Double? = null,
        ratingCount: Int? = null,
        url: String? = null,
    ) = Book(
        id = id,
        source = source,
        title = title,
        author = author,
        narrator = narrator,
        language = language,
        rating = rating,
        ratingCount = ratingCount,
        url = url,
    )

    private fun entry(
        providerId: String,
        storefront: String,
        listingId: String,
        title: String = "Dune",
        author: String? = "Frank Herbert",
        narrator: String? = "Simon Vance",
        language: String? = "en",
        score: Double = 4.5,
        votes: Int? = 100,
        scope: RatingScope = RatingScope.RECORDING,
        detailUrl: String? = null,
    ) = SourceRatingEntry(
        providerId = providerId,
        storefront = storefront,
        label = providerId,
        rating = AttributedRating(providerId, score, 5.0, votes, scope),
        title = title,
        author = author,
        language = language,
        source = runCatching { BookSource.valueOf(providerId) }.getOrNull(),
        detailUrl = detailUrl,
        narrator = narrator,
        listingId = listingId,
        rankFreshness = RANK_DETAIL,
        observedAtEpochMs = 1_000_000L,
    )

    private fun listing(
        provider: ExternalProviderId = ExternalProviderId.AUDIBLE,
        rating: AttributedRating? = null,
        listingId: String = "B0TEST0001",
        storefront: String = if (provider == ExternalProviderId.GOODREADS) "GLOBAL" else "US",
    ) = ExternalListing(
        provider = provider,
        storefront = storefront,
        listingId = listingId,
        title = "Dune",
        author = "Frank Herbert",
        narrator = "Simon Vance",
        coverUrl = null,
        detailUrl = when (provider) {
            ExternalProviderId.GOODREADS -> "https://www.goodreads.com/book/show/1"
            ExternalProviderId.APPLE_BOOKS -> "https://books.apple.com/us/audiobook/id$listingId"
            else -> "https://www.audible.com/pd/$listingId"
        },
        price = null,
        currency = null,
        rating = rating,
        language = "en",
    )

    private suspend fun seedChart(
        fixture: Fixture,
        providerId: String,
        entityId: String,
        market: String = "US",
        narrator: String? = "Simon Vance",
        score: Double = 4.5,
        votes: Int? = 100,
    ) {
        val payload = DefaultExternalChartsLoader.ChartListingPayload(
            title = "Dune",
            author = "Frank Herbert",
            detailUrl = if (providerId == ExternalProviderId.AUDIBLE.name) {
                "https://www.audible.com/pd/${entityId.substringAfterLast(':')}"
            } else {
                "https://books.apple.com/us/audiobook/id${entityId.removePrefix("RATING:")}"
            },
            narrator = narrator,
            ratingScore = score,
            ratingScale = 5.0,
            ratingVotes = votes,
        )
        fixture.observations.put(
            providerId = providerId,
            market = market,
            kind = ObservationKind.CHART,
            entityId = entityId,
            payloadJson = fixture.json.encodeToString(
                DefaultExternalChartsLoader.ChartListingPayload.serializer(),
                payload,
            ),
        )
    }

    @Test
    fun localLoadsNeverInvokeChartOrLiveGateways() = runBlocking {
        val fixture = Fixture()

        fixture.controller.loadLocalForBook(book(), "US")
        fixture.controller.loadLocalForExternalListing(
            listing(rating = AttributedRating("Audible", 4.7, 5.0, 20, RatingScope.RECORDING)),
        )

        assertTrue(fixture.charts.loadCalls.isEmpty())
        assertTrue(fixture.charts.ratingCalls.isEmpty())
        assertTrue(fixture.live.audibleCalls.isEmpty())
        assertTrue(fixture.live.litresCalls.isEmpty())
    }

    @Test
    fun disabledLitresPartitionIsNotQueriedUntilSourceIsEnabled() = runBlocking {
        val fixture = Fixture()
        fixture.snapshots.save(listOf(entry("LITRES", "RU", "123", narrator = null, language = "ru")))
        val target = book(BookSource.LITRES, id = "123", narrator = null, language = "ru")

        val disabled = fixture.controller.loadLocalForBook(target, "RU")
        assertTrue(disabled.recording?.rows.orEmpty().none { it.providerId == "LITRES" })
        assertTrue(fixture.observations.freshPartitionCalls.none { it.first == "LITRES" })

        fixture.settings.setSourceEnabled(BookSource.LITRES.name, true)
        val enabled = fixture.controller.loadLocalForBook(target, "RU")
        assertEquals(listOf("LITRES"), enabled.recording?.rows?.map { it.providerId })
        assertTrue(fixture.observations.freshPartitionCalls.any { it.first == "LITRES" && it.second == "RU" })
    }

    @Test
    fun chartsPreferenceControlsAudibleSnapshots() = runBlocking {
        val fixture = Fixture()
        fixture.snapshots.save(listOf(entry("AUDIBLE", "US", "B0TEST0001")))
        fixture.profileStore.setChartsEnabled(false)

        val disabled = fixture.controller.loadLocalForBook(book(), "US")
        assertTrue(disabled.recording?.rows.orEmpty().none { it.providerId == "AUDIBLE" })

        fixture.profileStore.setChartsEnabled(true)
        val enabled = fixture.controller.loadLocalForBook(book(), "US")
        assertEquals(listOf("AUDIBLE"), enabled.recording?.rows?.map { it.providerId })
    }

    @Test
    fun exactLitresIdMatchesWithoutNarratorButCrossProviderRequiresNarrator() = runBlocking {
        val fixture = Fixture(AppSettings(enabledSources = listOf(BookSource.LITRES.name)))
        fixture.snapshots.save(
            listOf(
                entry("LITRES", "RU", "123", narrator = null, language = "ru"),
                entry("AUDIBLE", "US", "B0TEST0001", narrator = "Another Reader"),
                entry("AUDIBLE", "US", "B0TEST0002", narrator = "Simon Vance"),
            ),
        )

        val litres = fixture.controller.loadLocalForBook(
            book(BookSource.LITRES, id = "123", narrator = null, language = "ru"),
            "RU",
        )
        assertEquals(listOf("LITRES"), litres.recording?.rows?.map { it.providerId })

        val audible = fixture.controller.loadLocalForBook(book(), "US")
        assertEquals(listOf("B0TEST0002"), audible.recording?.rows?.map { it.listingId })
    }

    @Test
    fun rawUntrustedSnapshotUrlIsRemovedWithoutRemovingTheScore() = runBlocking {
        val fixture = Fixture()
        val json = Json { ignoreUnknownKeys = true }
        val payload = RatingSnapshotPayload(
            providerId = "AUDIBLE",
            storefront = "US",
            label = "Audible US",
            listingId = "B0TEST0001",
            title = "Dune",
            author = "Frank Herbert",
            language = "en",
            score = 4.5,
            voteCount = 25,
            scope = "RECORDING",
            narrator = "Simon Vance",
            detailUrl = "https://evil.example/rating",
            observedAtEpochMs = fixture.nowMs,
        )
        fixture.observations.rows += ProviderObservation(
            providerId = "AUDIBLE",
            market = "US",
            kind = ObservationKind.RATING,
            entityId = "rec:B0TEST0001",
            payloadJson = json.encodeToString(RatingSnapshotPayload.serializer(), payload),
            observedAtEpochMs = fixture.nowMs,
            expiresAtEpochMs = Long.MAX_VALUE,
        )

        val decoded = fixture.snapshots.freshForProviders(mapOf("AUDIBLE" to setOf("US"))).single()
        val presentation = fixture.controller.loadLocalForBook(book(), "US")

        assertNull(decoded.detailUrl)
        assertEquals(4.5, decoded.rating.score, 0.0)
        assertNull(presentation.recording?.rows?.single()?.detailUrl)
        assertEquals(4.5, presentation.recording?.rows?.single()?.rating?.score ?: 0.0, 0.0)
    }

    @Test
    fun localReloadDoesNotReinsertDisabledNativeSourceRating() = runBlocking {
        val fixture = Fixture(AppSettings(enabledSources = listOf(BookSource.LITRES.name)))
        val target = book(
            BookSource.LITRES,
            id = "123",
            narrator = null,
            language = "ru",
            rating = 4.7,
            ratingCount = 12,
            url = "https://www.litres.ru/book/123/",
        )

        assertEquals(
            listOf("LITRES"),
            fixture.controller.loadLocalForBook(target, "RU").recording?.rows?.map { it.providerId },
        )
        fixture.settings.setSourceEnabled(BookSource.LITRES.name, false)
        assertTrue(fixture.controller.loadLocalForBook(target, "RU").recording?.rows.orEmpty().isEmpty())
    }

    @Test
    fun persistsOnlyPublishedWhitelistedEnabledNativeDetailRatings() = runBlocking {
        val aknigaFixture = Fixture()
        aknigaFixture.controller.persistNativeDetailRating(
            book(
                BookSource.AKNINGA,
                rating = 4.3,
                ratingCount = 2,
                url = "https://akniga.org/book/123/",
            ),
        )
        assertEquals(1, aknigaFixture.observations.rows.count { it.kind == ObservationKind.RATING })

        val absFixture = Fixture(AppSettings(absUrl = "https://library.example"))
        absFixture.controller.persistNativeDetailRating(book(BookSource.ABS_SERVER, rating = 4.5, ratingCount = 3))
        assertTrue(absFixture.observations.rows.none { it.kind == ObservationKind.RATING })

        val zeroFixture = Fixture(AppSettings(enabledSources = listOf(BookSource.LITRES.name)))
        zeroFixture.controller.persistNativeDetailRating(book(BookSource.LITRES, rating = 0.0, ratingCount = 3))
        assertTrue(zeroFixture.observations.rows.none { it.kind == ObservationKind.RATING })
    }

    @Test
    fun retainedNativeGoodreadsListingKeepsItsWorkRating() = runBlocking {
        val fixture = Fixture()
        val native = AttributedRating("Goodreads", 4.14, 5.0, 500, RatingScope.WORK)

        val presentation = fixture.controller.loadLocalForExternalListing(
            listing(ExternalProviderId.GOODREADS, native),
        )

        assertEquals(4.14, presentation.work?.rows?.single()?.rating?.score ?: 0.0, 0.0)
        assertEquals(RatingScope.WORK, presentation.work?.rows?.single()?.rating?.scope)
        assertNull(presentation.work?.combined)
    }

    @Test
    fun absLiveRefreshSkipsEveryExternalGateway() = runBlocking {
        val fixture = Fixture(
            AppSettings(
                absUrl = "https://library.example",
                enabledSources = listOf(BookSource.ABS_SERVER.name, BookSource.LITRES.name),
            ),
        )
        val presentation = fixture.controller.refreshLiveForBook(
            book(BookSource.ABS_SERVER),
            "US",
            extraCandidates = listOf(
                entry("AUDIBLE", "US", "B0TEST0001"),
                entry("LITRES", "RU", "123"),
            ),
        )

        assertTrue(presentation.hasAnyPublishedRating)
        assertTrue(fixture.live.audibleCalls.isEmpty())
        assertTrue(fixture.live.litresCalls.isEmpty())
        assertTrue(fixture.charts.loadCalls.isEmpty())
        assertTrue(fixture.charts.ratingCalls.isEmpty())
    }

    @Test
    fun goodreadsListingSkipsLiveCrossSourceRefreshAndKeepsNativeRating() = runBlocking {
        val fixture = Fixture()
        val native = AttributedRating("Goodreads", 4.14, 5.0, 500, RatingScope.WORK)

        val presentation = fixture.controller.refreshLiveForListing(
            listing(ExternalProviderId.GOODREADS, native),
        )

        assertEquals(4.14, presentation.work?.rows?.single()?.rating?.score ?: 0.0, 0.0)
        assertTrue(fixture.live.audibleCalls.isEmpty())
        assertTrue(fixture.live.litresCalls.isEmpty())
        assertTrue(fixture.charts.ratingCalls.isEmpty())
    }

    @Test
    fun unknownLocalAsinsNeverTriggerAudibleLookup() = runBlocking {
        val fixture = Fixture()

        fixture.controller.refreshLiveForBook(book(), "US")

        assertTrue(fixture.live.audibleCalls.isEmpty())
        assertTrue(fixture.charts.ratingCalls.isEmpty())
    }

    @Test
    fun audibleLiveBatchUsesOnlyMatchingAsinsAndCapsAtTen() = runBlocking {
        val fixture = Fixture()
        val matchingAsins = (0 until 12).map { index -> "B0${index.toString().padStart(8, '0')}" }
        matchingAsins.forEach { asin ->
            seedChart(fixture, "AUDIBLE", "AUDIBLE_TOP_RATED:$asin", market = "GB")
        }
        seedChart(fixture, "AUDIBLE", "SECOND_MEASURE:${matchingAsins.first()}", market = "GB")
        val wrongNarratorAsins = (12 until 15).map { index -> "B0${index.toString().padStart(8, '0')}" }
        wrongNarratorAsins.forEach { asin ->
            seedChart(
                fixture,
                "AUDIBLE",
                "AUDIBLE_TOP_RATED:$asin",
                market = "GB",
                narrator = "Other Narrator",
            )
        }

        fixture.controller.refreshLiveForBook(book(), "GB")

        val call = fixture.live.audibleCalls.single()
        assertEquals("GB", call.first)
        assertEquals(10, call.second.size)
        assertEquals(call.second.distinct(), call.second)
        assertTrue(call.second.all { it in matchingAsins })
        assertTrue(call.second.none { it in wrongNarratorAsins })
    }

    @Test
    fun bookAppleRefreshUsesOnlyMatchingLocalChartsWithoutNetwork() = runBlocking {
        val fixture = Fixture()
        seedChart(fixture, "APPLE_BOOKS", "RATING:apple-match", score = 4.9)
        seedChart(
            fixture,
            "APPLE_BOOKS",
            "RATING:apple-wrong-narrator",
            narrator = "Other Narrator",
            score = 5.0,
        )

        val presentation = fixture.controller.refreshLiveForBook(book(), "US")

        assertTrue(fixture.charts.ratingCalls.isEmpty())
        val appleRows = presentation.recording?.rows.orEmpty().filter { it.providerId == "APPLE_BOOKS" }
        assertEquals(listOf("apple-match"), appleRows.map { it.listingId })
        assertEquals(4.9, appleRows.single().rating.score, 0.0)
        assertEquals(
            listOf("rec:apple-match"),
            fixture.observations.rows.filter {
                it.providerId == "APPLE_BOOKS" && it.kind == ObservationKind.RATING
            }.map { it.entityId },
        )
    }

    @Test
    fun litresLiveUsesTheKnownNumericIdExactlyOnce() = runBlocking {
        val fixture = Fixture(AppSettings(enabledSources = listOf(BookSource.LITRES.name)))
        fixture.live.litresResult = entry(
            "LITRES",
            "RU",
            "12345",
            narrator = null,
            language = "ru",
            score = 4.8,
        )

        val presentation = fixture.controller.refreshLiveForBook(
            book(BookSource.LITRES, id = "12345", narrator = null, language = "ru"),
            "US",
        )

        assertEquals(listOf(12345L), fixture.live.litresCalls)
        assertEquals(4.8, presentation.recording?.rows?.single()?.rating?.score ?: 0.0, 0.0)
    }

    @Test
    fun litresLiveFiltersZeroRatingsAndSkipsUnknownOrDisabledIds() = runBlocking {
        val zeroFixture = Fixture(AppSettings(enabledSources = listOf(BookSource.LITRES.name)))
        zeroFixture.live.litresResult = entry(
            "LITRES",
            "RU",
            "12345",
            narrator = null,
            language = "ru",
            score = 0.0,
            votes = 0,
        )
        val zeroPresentation = zeroFixture.controller.refreshLiveForBook(
            book(BookSource.LITRES, id = "12345", narrator = null, language = "ru"),
            "RU",
        )
        assertTrue(zeroPresentation.recording?.rows.orEmpty().isEmpty())
        assertTrue(zeroFixture.observations.rows.none { it.kind == ObservationKind.RATING })
        assertEquals(listOf(12345L), zeroFixture.live.litresCalls)

        val unknownFixture = Fixture(AppSettings(enabledSources = listOf(BookSource.LITRES.name)))
        unknownFixture.controller.refreshLiveForBook(book(), "US")
        assertTrue(unknownFixture.live.litresCalls.isEmpty())

        val disabledFixture = Fixture()
        disabledFixture.controller.refreshLiveForBook(
            book(BookSource.LITRES, id = "12345", narrator = null, language = "ru"),
            "RU",
        )
        assertTrue(disabledFixture.live.litresCalls.isEmpty())
    }

    @Test
    fun throttleSuppressesOnlyNetworkAndConfigSignatureBypassesIt() = runBlocking {
        val fixture = Fixture()
        fixture.snapshots.save(listOf(entry("AUDIBLE", "US", "B0TEST0001", score = 4.5)))
        val start = fixture.nowMs

        fixture.controller.refreshLiveForBook(book(), "US")
        assertEquals(1, fixture.live.audibleCalls.size)

        fixture.nowMs = start + 5L * 60L * 1000L
        fixture.snapshots.save(
            listOf(
                entry("AUDIBLE", "US", "B0TEST0001", score = 4.95, votes = 101)
                    .copy(observedAtEpochMs = fixture.nowMs),
            ),
        )
        val throttled = fixture.controller.refreshLiveForBook(book(), "US")
        assertEquals(1, fixture.live.audibleCalls.size)
        assertEquals(4.95, throttled.recording?.rows?.single()?.rating?.score ?: 0.0, 0.0)

        fixture.nowMs = start + 16L * 60L * 1000L
        fixture.controller.refreshLiveForBook(book(), "US")
        assertEquals(2, fixture.live.audibleCalls.size)

        fixture.settings.setSourceEnabled(BookSource.LITRES.name, true)
        fixture.controller.refreshLiveForBook(book(), "US")
        assertEquals(3, fixture.live.audibleCalls.size)
    }

    @Test
    fun liveDetailTimestampBeatsNativeInRowsAndCombinedGroup() = runBlocking {
        val fixture = Fixture(AppSettings(enabledSources = listOf(BookSource.LITRES.name)))
        fixture.live.litresResult = entry(
            "LITRES",
            "RU",
            "123",
            narrator = null,
            language = "ru",
            score = 4.8,
            votes = 200,
        )
        val target = book(
            BookSource.LITRES,
            id = "123",
            narrator = null,
            language = "ru",
            rating = 4.5,
            ratingCount = 100,
            url = "https://www.litres.ru/book/123/",
        )

        val presentation = fixture.controller.refreshLiveForBook(target, "RU")

        val row = presentation.recording?.rows?.single()
        assertEquals("LITRES", row?.providerId)
        assertEquals(4.8, row?.rating?.score ?: 0.0, 0.0)
        assertEquals(4.8, presentation.recording?.combined?.score ?: 0.0, 0.0)
        assertTrue(row?.observedAtEpochMs ?: 0L > fixture.nowMs)
    }

    @Test
    fun newerNativeTimestampBeatsAnOlderLocalSnapshot() = runBlocking {
        val fixture = Fixture(AppSettings(enabledSources = listOf(BookSource.LITRES.name)))
        fixture.snapshots.save(
            listOf(
                entry("LITRES", "RU", "123", narrator = null, language = "ru", score = 3.9)
                    .copy(observedAtEpochMs = fixture.nowMs - 10_000L),
            ),
        )
        val target = book(
            BookSource.LITRES,
            id = "123",
            narrator = null,
            language = "ru",
            rating = 4.5,
            ratingCount = 100,
        )

        val presentation = fixture.controller.loadLocalForBook(target, "RU")

        assertEquals(4.5, presentation.recording?.rows?.single()?.rating?.score ?: 0.0, 0.0)
        assertEquals(4.5, presentation.recording?.combined?.score ?: 0.0, 0.0)
    }

    @Test
    fun liveResultsAreUrlSanitizedAndProviderWhitelistFiltered() = runBlocking {
        val fixture = Fixture()
        fixture.snapshots.save(listOf(entry("AUDIBLE", "US", "B0TEST0001")))
        fixture.live.audibleResult = listOf(
            entry(
                "AUDIBLE",
                "US",
                "B0TEST0001",
                score = 4.8,
                detailUrl = "https://evil.example/x",
            ),
            entry("GOODREADS", "GLOBAL", "goodreads-1", score = 4.9),
        )

        val presentation = fixture.controller.refreshLiveForBook(book(), "US")

        val row = presentation.recording?.rows?.single()
        assertEquals("AUDIBLE", row?.providerId)
        assertEquals(4.8, row?.rating?.score ?: 0.0, 0.0)
        assertNull(row?.detailUrl)
        assertTrue(presentation.work?.rows.orEmpty().none { it.providerId == "GOODREADS" })
    }

    @Test
    fun providerFailuresAreIsolatedAndLocalRowsSurvive() = runBlocking {
        val settings = AppSettings(enabledSources = listOf(BookSource.LITRES.name))
        val audibleFails = Fixture(settings)
        audibleFails.snapshots.save(
            listOf(
                entry("AUDIBLE", "US", "B0TEST0001", score = 4.5),
                entry("LITRES", "RU", "123", score = 4.4),
            ),
        )
        audibleFails.live.audibleFailure = java.io.IOException("Audible unavailable")
        audibleFails.live.litresResult = entry("LITRES", "RU", "123", score = 4.9)

        val audibleFailureResult = audibleFails.controller.refreshLiveForBook(book(), "US")
        assertEquals(4.9, audibleFailureResult.recording?.rows?.first {
            it.providerId == "LITRES"
        }?.rating?.score ?: 0.0, 0.0)
        assertEquals(4.5, audibleFailureResult.recording?.rows?.first {
            it.providerId == "AUDIBLE"
        }?.rating?.score ?: 0.0, 0.0)

        val litresFails = Fixture(settings)
        litresFails.snapshots.save(
            listOf(
                entry("AUDIBLE", "US", "B0TEST0001", score = 4.5),
                entry("LITRES", "RU", "123", score = 4.4),
            ),
        )
        litresFails.live.audibleResult = listOf(entry("AUDIBLE", "US", "B0TEST0001", score = 4.8))
        litresFails.live.litresFailure = java.io.IOException("Litres unavailable")

        val litresFailureResult = litresFails.controller.refreshLiveForBook(book(), "US")
        assertEquals(4.8, litresFailureResult.recording?.rows?.first {
            it.providerId == "AUDIBLE"
        }?.rating?.score ?: 0.0, 0.0)
        assertEquals(4.4, litresFailureResult.recording?.rows?.first {
            it.providerId == "LITRES"
        }?.rating?.score ?: 0.0, 0.0)
    }

    @Test
    fun audibleListingRefreshesItsRowWithoutMutatingNativeListing() = runBlocking {
        val fixture = Fixture()
        val native = AttributedRating("Audible", 4.1, 5.0, 100, RatingScope.RECORDING)
        val target = listing(rating = native)
        fixture.live.audibleResult = listOf(entry("AUDIBLE", "US", target.listingId, score = 4.87))

        val presentation = fixture.controller.refreshLiveForListing(target)

        assertEquals(listOf("US" to listOf(target.listingId)), fixture.live.audibleCalls)
        assertTrue(fixture.charts.ratingCalls.isEmpty())
        assertEquals(4.1, target.rating?.score ?: 0.0, 0.0)
        assertEquals(4.87, presentation.recording?.rows?.single()?.rating?.score ?: 0.0, 0.0)
    }

    @Test
    fun appleListingUsesExactIdAndOneMarketBoundChartCall() = runBlocking {
        val fixture = Fixture()
        val native = AttributedRating("Apple", 4.2, 5.0, 100, RatingScope.RECORDING)
        val target = listing(ExternalProviderId.APPLE_BOOKS, native, listingId = "apple-target")
        fixture.charts.ratingsResult = listOf(
            target.copy(
                rating = AttributedRating("Apple", 4.9, 5.0, 200, RatingScope.RECORDING),
            ),
            listing(
                ExternalProviderId.APPLE_BOOKS,
                AttributedRating("Apple", 5.0, 5.0, 500, RatingScope.RECORDING),
                listingId = "apple-other",
            ),
        )

        val presentation = fixture.controller.refreshLiveForListing(target)

        assertEquals(listOf(ExternalProviderId.APPLE_BOOKS to "US"), fixture.charts.ratingCalls)
        assertTrue(fixture.live.audibleCalls.isEmpty())
        assertEquals("apple-target", presentation.recording?.rows?.single()?.listingId)
        assertEquals(4.9, presentation.recording?.rows?.single()?.rating?.score ?: 0.0, 0.0)
        assertEquals(4.2, target.rating?.score ?: 0.0, 0.0)
    }

    @Test
    fun externalListingUsesAtMostOneLocallyMatchedLitresId() = runBlocking {
        val fixture = Fixture(AppSettings(enabledSources = listOf(BookSource.LITRES.name)))
        fixture.snapshots.save(
            listOf(
                entry("LITRES", "RU", "777", score = 4.4),
                entry("LITRES", "RU", "888", score = 4.3),
            ),
        )
        fixture.live.litresResult = entry("LITRES", "RU", "777", score = 4.88)

        val presentation = fixture.controller.refreshLiveForListing(listing())

        assertEquals(1, fixture.live.litresCalls.size)
        assertTrue(fixture.live.litresCalls.single() in setOf(777L, 888L))
        assertEquals(4.88, presentation.recording?.rows?.first {
            it.providerId == "LITRES"
        }?.rating?.score ?: 0.0, 0.0)
    }

    @Test
    fun liveSlotHonoursFifteenMinutesAndIndependentKeys() {
        val controller = Fixture().controller
        val start = 5_000_000L

        assertTrue(controller.tryAcquireLiveSlot("book", start))
        assertFalse(controller.tryAcquireLiveSlot("book", start + 14L * 60L * 1000L))
        assertTrue(controller.tryAcquireLiveSlot("listing", start + 1000L))
        assertTrue(controller.tryAcquireLiveSlot("book", start + 15L * 60L * 1000L))
    }
}
