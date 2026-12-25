package org.readaloud.app.data.repository

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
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
import org.readaloud.app.domain.repository.ObservationKind
import org.readaloud.app.domain.repository.ProviderObservation
import org.readaloud.app.testing.InMemoryPreferencesDataStore
import org.readaloud.app.testing.MapProviderObservationRepo
import org.readaloud.app.testing.RecordingExternalChartsLoader
import org.readaloud.app.testing.RecordingLiveLookup
import org.readaloud.app.testing.TestSettingsRepository
import org.readaloud.app.testing.testDetailRatingsController
import org.readaloud.app.util.DiscoveryClock

class DetailRatingsControllerTest {

    private class Fixture(
        initialSettings: AppSettings = AppSettings(),
    ) {
        var nowMs = 1_000_000L
        val settings = TestSettingsRepository(initialSettings)
        val observations = MapProviderObservationRepo { nowMs }
        val profileStore = DiscoveryProfileStore(InMemoryPreferencesDataStore())
        val charts = RecordingExternalChartsLoader()
        val live = RecordingLiveLookup()
        val clock = DiscoveryClock { nowMs }
        val snapshots = RatingSnapshotStore(observations, Json { ignoreUnknownKeys = true }, clock)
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
    ) = ExternalListing(
        provider = provider,
        storefront = if (provider == ExternalProviderId.GOODREADS) "GLOBAL" else "US",
        listingId = "B0TEST0001",
        title = "Dune",
        author = "Frank Herbert",
        narrator = "Simon Vance",
        coverUrl = null,
        detailUrl = if (provider == ExternalProviderId.GOODREADS) {
            "https://www.goodreads.com/book/show/1"
        } else {
            "https://www.audible.com/pd/B0TEST0001"
        },
        price = null,
        currency = null,
        rating = rating,
        language = "en",
    )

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
}
