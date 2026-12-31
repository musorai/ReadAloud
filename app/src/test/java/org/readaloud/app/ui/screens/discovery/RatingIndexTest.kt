// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.discovery

import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.data.remote.applebooks.AppleBooksApi
import org.readaloud.app.data.remote.applebooks.AppleBooksCatalogRepository
import org.readaloud.app.data.remote.applebooks.dto.AppleSearchResponseDto
import org.readaloud.app.data.repository.WebsiteRatingFeeds
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.PopularRanking
import org.readaloud.app.domain.model.RANK_DETAIL
import org.readaloud.app.domain.model.RANK_POOL
import org.readaloud.app.domain.model.RANK_SNAPSHOT_DEFAULT
import org.readaloud.app.domain.model.RatingMatchTarget
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.SourceRatingEntry
import org.readaloud.app.domain.model.defaultProviderBrandLabel
import org.readaloud.app.domain.model.isPublished

class RatingIndexTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun rating(
        provider: String,
        score: Double = 4.5,
        votes: Int? = 100,
        scope: RatingScope = RatingScope.RECORDING,
    ) = AttributedRating(
        provider = provider,
        score = score,
        scale = 5.0,
        voteCount = votes,
        scope = scope,
    )

    private fun entry(
        providerId: String = ExternalProviderId.AUDIBLE.name,
        storefront: String = "US",
        title: String = "Dune",
        author: String? = "Frank Herbert",
        narrator: String? = "Known Narrator",
        language: String? = "en",
        source: BookSource? = null,
        workKey: String? = null,
        listingId: String? = "audible-1",
        scope: RatingScope = RatingScope.RECORDING,
        score: Double = 4.5,
        votes: Int? = 100,
        rankFreshness: Int = RANK_SNAPSHOT_DEFAULT,
    ): SourceRatingEntry {
        val label = defaultProviderBrandLabel(providerId, storefront)
        return SourceRatingEntry(
            providerId = providerId,
            storefront = storefront,
            label = label,
            rating = rating(label, score, votes, scope),
            title = title,
            author = author,
            language = language,
            source = source,
            workKey = workKey,
            narrator = narrator,
            listingId = listingId,
            rankFreshness = rankFreshness,
        )
    }

    private fun listing(
        id: String,
        provider: ExternalProviderId = ExternalProviderId.APPLE_BOOKS,
        storefront: String = "US",
        title: String = "Dune",
        author: String? = "Frank Herbert",
        narrator: String? = "Known Narrator",
        language: String? = "en",
        rating: AttributedRating? = null,
    ) = ExternalListing(
        provider = provider,
        storefront = storefront,
        listingId = id,
        title = title,
        author = author,
        narrator = narrator,
        coverUrl = "https://example.com/$id.jpg",
        detailUrl = if (provider == ExternalProviderId.APPLE_BOOKS) {
            "https://books.apple.com/us/audiobook/dune/id$id"
        } else {
            "https://www.audible.com/pd/$id"
        },
        price = null,
        currency = null,
        rating = rating,
        language = language,
    )

    private fun book(
        id: String = "book-1",
        source: BookSource = BookSource.LIBRIVOX,
        title: String = "Dune",
        author: String = "Frank Herbert",
        narrator: String? = "Known Narrator",
        language: String? = "en",
        workKey: String? = null,
        score: Double? = null,
        votes: Int? = null,
    ) = Book(
        id = id,
        source = source,
        title = title,
        author = author,
        narrator = narrator,
        language = language,
        workKey = workKey,
        rating = score,
        ratingCount = votes,
    )

    private fun fixture(name: String): String {
        val direct = File("src/test/fixtures/discover/$name")
        val fromRoot = File("app/src/test/fixtures/discover/$name")
        return (if (direct.isFile) direct else fromRoot).readText()
    }

    @Test
    fun appleFixturePairResolvesExactIdThroughBothProductionParsers() = runBlocking {
        val shoeboxText = fixture("apple_shoebox_sample.json")
        val itunesText = fixture("apple_itunes_sample.json")
        val shoeboxIds = json.parseToJsonElement(shoeboxText).jsonObject
            .getValue("chartsList").jsonObject.getValue("data").jsonArray
            .map { it.jsonObject.getValue("id").jsonPrimitive.content }.toSet()
        val decodedItunes = json.decodeFromString(AppleSearchResponseDto.serializer(), itunesText)
        val itunesIds = decodedItunes.results.map { it.collectionId.toString() }.toSet()
        assertTrue("1553350212" in shoeboxIds)
        assertTrue("1553350212" in itunesIds)
        assertTrue("1564974812" in shoeboxIds.intersect(itunesIds))

        val html = """
            <script id="shoebox-us-isAudiobook-true-limit-40" type="application/json">
            $shoeboxText
            </script>
        """.trimIndent()
        val chartListings = WebsiteRatingFeeds.apple(html, "US")
        assertEquals(shoeboxIds, chartListings.map { it.listingId }.toSet())

        val server = MockWebServer()
        try {
            server.start()
            server.enqueue(MockResponse().setBody(itunesText))
            val api = AppleBooksApi(json).apply { useTestBaseUrl(server.url("/").toString()) }
            val searchListings = AppleBooksCatalogRepository(api)
                .search("Dungeon Crawler Carl", "US", page = 0).listings
            val target = searchListings.single { it.listingId == "1553350212" }
            assertNull(target.rating)
            assertNull(target.language)

            val candidates = buildRatingCandidates(
                audibleRows = emptyList(),
                appleListings = chartListings,
                litresBooks = emptyList(),
                extraBooks = emptyList(),
                snapshotEntries = emptyList(),
                market = "US",
                isSourceEnabled = { true },
                litresLabel = "Litres",
                audiosNowEpochMs = 123L,
            )
            val chartRating = chartListings.single { it.listingId == target.listingId }.rating
            val resolved = RatingIndex.build(candidates).resolveListing(target)

            assertNotNull(resolved)
            assertEquals(chartRating!!.score, resolved!!.display.score, 0.0)
            assertEquals(chartRating.voteCount, resolved.display.voteCount)
            assertEquals("Apple Books US", resolved.display.provider)
            assertEquals(1, resolved.contributors.size)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun exactAppleIdWorksWithoutTargetLanguageOrNarrator() {
        val candidate = entry(
            providerId = ExternalProviderId.APPLE_BOOKS.name,
            listingId = "1553350212",
            language = "en-US",
            narrator = "Jeff Hays",
            score = 4.7,
            votes = 5290,
        )
        val target = listing(
            id = "1553350212",
            narrator = null,
            language = null,
        )

        val resolved = RatingIndex.build(listOf(candidate)).resolveListing(target)

        assertNotNull(resolved)
        assertEquals(4.7, resolved!!.display.score, 0.0)
    }

    @Test
    fun nativePoolRatingBeatsSameProviderSnapshotInsteadOfAveraging() {
        val target = book(
            id = "42",
            source = BookSource.LITRES,
            score = 4.8,
            votes = 20,
        )
        val snapshot = entry(
            providerId = BookSource.LITRES.name,
            storefront = "RU",
            source = BookSource.LITRES,
            listingId = "42",
            score = 4.1,
            votes = 1_000,
            rankFreshness = RANK_SNAPSHOT_DEFAULT,
        )

        val resolved = RatingIndex.build(listOf(snapshot)).resolveBook(target)

        assertNotNull(resolved)
        assertEquals(4.8, resolved!!.display.score, 0.0)
        assertEquals(1, resolved.contributors.size)
        assertEquals(RANK_POOL, resolved.contributors.single().rankFreshness)
    }

    @Test
    fun goodreadsIsRejectedByBuildAndDirectResolution() {
        val goodreads = entry(
            providerId = ExternalProviderId.GOODREADS.name,
            storefront = "GLOBAL",
            scope = RatingScope.WORK,
            workKey = "work:dune",
        )
        val target = book(workKey = "work:dune")

        assertTrue(goodreads.rating.isPublished())
        assertFalse(goodreads.isPublished())
        assertNull(RatingIndex.build(listOf(goodreads)).resolveBook(target))
        assertNull(
            RatingIndex.empty().resolveEntries(
                target = RatingMatchTarget(
                    title = target.title,
                    author = target.author,
                    narrator = target.narrator,
                    language = target.language,
                    source = target.source,
                    workKey = target.workKey,
                ),
                candidates = listOf(goodreads),
                nativeEntry = null,
            ),
        )
    }

    @Test
    fun subtitleFallbackRejectsSeriesVolumesButAllowsDescriptiveSubtitle() {
        val volume = entry(title = "Dungeon Crawler Carl: Book 2", author = "Matt Dinniman")
        val volumeTarget = book(title = "Dungeon Crawler Carl", author = "Matt Dinniman")
        assertNull(RatingIndex.build(listOf(volume)).resolveBook(volumeTarget))

        val subtitle = entry(title = "Middlemarch: A Study of Provincial Life", author = "George Eliot")
        val subtitleTarget = book(title = "Middlemarch", author = "George Eliot")
        val resolved = RatingIndex.build(listOf(subtitle)).resolveBook(subtitleTarget)
        assertNotNull(resolved)
        assertEquals(4.5, resolved!!.display.score, 0.0)
    }

    @Test
    fun narratorGuardRejectsDifferentRecordingAndZeroNativeRatingIsNotPublished() {
        val candidate = entry(narrator = "Different Narrator")
        val target = book(narrator = "Reader One, Reader Two, Reader Three")

        assertNull(RatingIndex.build(listOf(candidate)).resolveBook(target))
        assertNull(RatingIndex.empty().resolveBook(target.copy(rating = 0.0, ratingCount = 100)))
    }

    @Test
    fun workScopeMatchUsesLanguageAndKeepsProviderBrandLabel() {
        val work = entry(
            scope = RatingScope.WORK,
            language = "English",
            workKey = null,
            score = 4.2,
        )

        val resolved = RatingIndex.build(listOf(work)).resolveBook(book(language = "en"))

        assertNotNull(resolved)
        assertEquals(RatingScope.WORK, resolved!!.scope)
        assertEquals(RatingScope.WORK, resolved.display.scope)
        assertEquals("Audible US", resolved.display.provider)
    }

    @Test
    fun nativeFallbackSurvivesWhenVotelessCandidatesCannotCombine() {
        val target = book(score = 4.8, votes = null)
        val native = entry(
            providerId = BookSource.AKNINGA.name,
            storefront = "RU",
            source = BookSource.AKNINGA,
            listingId = target.id,
            score = 4.8,
            votes = null,
            rankFreshness = RANK_DETAIL,
        )
        val voteless = listOf(
            entry(score = 4.1, votes = null),
            entry(providerId = ExternalProviderId.APPLE_BOOKS.name, score = 4.2, votes = null),
        )

        val resolved = RatingIndex.empty().resolveEntries(
            target = RatingMatchTarget(
                title = target.title,
                author = target.author,
                narrator = target.narrator,
                language = target.language,
                source = target.source,
                workKey = target.workKey,
            ),
            candidates = voteless,
            nativeEntry = native,
        )

        assertNotNull(resolved)
        assertEquals(4.8, resolved!!.display.score, 0.0)
        assertEquals(listOf(native), resolved.contributors)
    }

    @Test
    fun shelfBadgesAndGlanceRanksPreserveNativePositionsAndGaps() {
        val audible = SourceShelfItem.External(
            listing = listing("audible", provider = ExternalProviderId.AUDIBLE),
            detailMeasure = PopularRanking.Measure.AUDIBLE_BESTSELLERS.name,
            detailRank = 5,
        )
        val applePopular = SourceShelfItem.External(
            listing = listing("apple-popular"),
            detailMeasure = PopularRanking.Measure.RATING.name,
            detailRank = 3,
        )
        val appleTop = applePopular.copy(detailRank = null)
        val connected = SourceShelfItem.Connected(book(source = BookSource.LITRES))

        assertEquals("5", shelfBadgeFor(audible, index = 2, ShelfMeasure.POPULAR))
        assertEquals("3", shelfBadgeFor(applePopular, index = 0, ShelfMeasure.POPULAR))
        assertNull(shelfBadgeFor(appleTop, index = 0, ShelfMeasure.TOP_RATED))
        assertEquals("1", shelfBadgeFor(connected, index = 0, ShelfMeasure.POPULAR))
        assertNull(shelfBadgeFor(connected, index = 0, ShelfMeasure.TOP_RATED))
        assertEquals(5, glanceRankNumber(audible, index = 2))
        assertEquals(3, glanceRankNumber(appleTop, index = 2))
        assertEquals(1, glanceRankNumber(connected, index = 0))
    }

    @Test
    fun buildRatingCandidatesFiltersSourcesAndMapsPoolMetadata() {
        val audibleListing = listing(
            id = "audible-1",
            provider = ExternalProviderId.AUDIBLE,
            rating = rating("Audible", 4.6, 200),
        )
        val appleListing = listing(id = "apple-1", rating = rating("Apple Books", 4.4, 100))
        val litres = book(
            id = "litres-1",
            source = BookSource.LITRES,
            language = "ru",
            score = 4.3,
            votes = 50,
        )
        val extra = book(
            id = "akniga-1",
            source = BookSource.AKNINGA,
            language = "ru",
            score = 4.2,
            votes = 40,
        )
        val snapshot = entry(score = 4.9, rankFreshness = RANK_DETAIL)

        val candidates = buildRatingCandidates(
            audibleRows = listOf(
                PopularRanking.Ranked.ChartRanked(
                    listing = audibleListing,
                    measure = PopularRanking.Measure.AUDIBLE_BESTSELLERS,
                    feedPosition = 0,
                ),
            ),
            appleListings = listOf(appleListing, appleListing.copy(rating = null)),
            litresBooks = listOf(litres),
            extraBooks = listOf(extra),
            snapshotEntries = listOf(snapshot),
            market = "US",
            isSourceEnabled = { it != BookSource.LITRES.name },
            litresLabel = "Litres localized",
            audiosNowEpochMs = 777L,
        )

        assertFalse(candidates.any { it.providerId == BookSource.LITRES.name })
        assertFalse(candidates.any { it.providerId == ExternalProviderId.APPLE_BOOKS.name && !it.isPublished() })
        val audible = candidates.single { it.listingId == audibleListing.listingId && it.rankFreshness == RANK_POOL }
        assertEquals(audibleListing.title, audible.title)
        assertEquals(audibleListing.author, audible.author)
        assertEquals(audibleListing.language, audible.language)
        assertEquals(audibleListing.narrator, audible.narrator)
        assertEquals(777L, audible.observedAtEpochMs)
        assertEquals("Audible US", audible.label)
        val akniga = candidates.single { it.providerId == BookSource.AKNINGA.name }
        assertEquals(BookSource.AKNINGA, akniga.source)
        assertEquals("RU", akniga.storefront)
        assertEquals(extra.workKey, akniga.workKey)
        assertTrue(snapshot in candidates)
    }

    @Test
    fun projectResolvedPoolRatingsUsesOnlyLoadedPoolsWithoutChangingOrderOrRanks() {
        val audibleListing = listing(
            id = "audible-shared",
            provider = ExternalProviderId.AUDIBLE,
            rating = rating("Audible", 4.7, 200),
        )
        val targetListing = listing(id = "apple-target")
        val nativeListing = listing(
            id = "apple-native",
            title = "A Different Book",
            author = "Another Author",
            rating = rating("Apple Books", 4.5, 30),
        )
        val target = SourceShelfItem.External(targetListing, "RATING", detailRank = 1)
        val native = SourceShelfItem.External(nativeListing, "RATING", detailRank = 7)
        val items = listOf(target, native)
        val pools = mapOf(
            (ShelfSource.AUDIBLE to "US") to SourceChartsRawPool.Audible(
                listOf(
                    PopularRanking.Ranked.ChartRanked(
                        audibleListing,
                        PopularRanking.Measure.AUDIBLE_BESTSELLERS,
                        feedPosition = 4,
                    ),
                ),
            ),
            (ShelfSource.APPLE to "US") to SourceChartsRawPool.Apple(listOf(targetListing, nativeListing)),
        )

        val projected = projectResolvedPoolRatings(items, pools, market = "US")

        assertEquals(4.7, projected.getValue(target.key).score, 0.0)
        assertEquals(4.5, projected.getValue(native.key).score, 0.0)
        assertEquals(listOf(target, native), items)
        assertEquals(1, target.detailRank)
        assertEquals(7, native.detailRank)
    }
}
