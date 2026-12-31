// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.data.repository.DefaultExternalChartsLoader
import org.readaloud.app.data.repository.PublicRatingFeeds
import org.readaloud.app.domain.repository.ObservationKind
import org.readaloud.app.domain.repository.ProviderObservation
import org.readaloud.app.domain.repository.ProviderObservationRepository
import org.readaloud.app.ui.screens.home.HomeShelfInputs
import org.readaloud.app.ui.screens.home.buildProfileItems
import org.readaloud.app.util.DiscoveryClock

class Phase0DiscoveryIdentityTest {

    @Test
    fun poetryAndLitresLabelsAreDistinctAndListingFieldsSurvive() = runBlocking {
        assertEquals("18574426011", InterestGenreMatcher.audibleCategoryId("fiction_prose"))
        // No verified Audible poetry category exists in the canonical map. Never reuse prose's ID.
        assertNull(InterestGenreMatcher.audibleCategoryId("poetry"))
        val labelSources = InterestGenreMatcher::class.java.getDeclaredField("LABEL_SOURCES")
            .apply { isAccessible = true }
            .get(InterestGenreMatcher) as List<*>
        assertTrue(BookSource.LITRES in labelSources)

        val listing = ExternalListing(
            provider = ExternalProviderId.APPLE_BOOKS,
            storefront = "US",
            listingId = "listing-1",
            title = "Comedy",
            author = "Author",
            narrator = null,
            coverUrl = null,
            detailUrl = "https://books.apple.com/us/audiobook/idlisting-1",
            price = null,
            currency = null,
            rating = AttributedRating("Apple Books", 4.5, 5.0, 100, RatingScope.RECORDING),
            language = "en",
            genres = listOf("Comedy & Humor"),
        )
        var retainedPayload: String? = null
        val observations = object : ProviderObservationRepository {
            override suspend fun put(
                providerId: String,
                market: String,
                kind: ObservationKind,
                entityId: String,
                payloadJson: String,
                matcherVersion: String?,
                ttlMs: Long?,
            ) {
                retainedPayload = payloadJson
            }

            override suspend fun fresh(
                providerId: String,
                market: String,
                kind: ObservationKind,
                entityId: String,
            ): ProviderObservation? = null

            override suspend fun freshPartition(
                providerId: String,
                market: String,
                kind: ObservationKind,
            ): List<ProviderObservation> = emptyList()

            override suspend fun purgeExpired(currentMatcherVersion: String) = Unit
        }
        val json = Json
        DefaultExternalChartsLoader(
            repositories = emptySet(),
            clock = DiscoveryClock { 0L },
            observations = observations,
            json = json,
            ratingFeeds = PublicRatingFeeds { _, _ -> listOf(listing) },
        ).loadRatings(ExternalProviderId.APPLE_BOOKS, "US")

        val payload = json.parseToJsonElement(checkNotNull(retainedPayload)).jsonObject
        assertEquals(listing.genres, payload["genres"]?.jsonArray?.map { it.jsonPrimitive.content })
        assertEquals(listing.language, payload["language"]?.jsonPrimitive?.content)
    }

    @Test
    fun recommendationTokensAndHomeKeysAgreeForNonblankWork() {
        val comedy = Book(
            id = "comedy",
            source = BookSource.LIBRIVOX,
            title = "Comedy",
            author = "Author",
            genres = listOf("  Comedy &   Humor  "),
        )
        val recommendation = RecommendationEngine.plan(
            listOf(comedy),
            RecommendationSignals(interestGenres = setOf("humor")),
        ).single()
        assertEquals(RecommendationReason.InterestGenre("humor"), recommendation.reason)

        val books = listOf(
            ratedBook("work-a", "  work-1  "),
            ratedBook("work-b", "work-1"),
            ratedBook("blank-a", " "),
            ratedBook("blank-b", ""),
        )
        val listing = ExternalListing(
            provider = ExternalProviderId.AUDIBLE,
            storefront = "US",
            listingId = "external",
            title = "External",
            author = "Author",
            narrator = null,
            coverUrl = null,
            detailUrl = "https://www.audible.com/pd/external",
            price = null,
            currency = null,
            rating = AttributedRating("Audible", 4.5, 5.0, 100, RatingScope.RECORDING),
            language = "en",
        )
        val chart = PopularRanking.Ranked.ChartRanked(
            listing = listing,
            measure = PopularRanking.Measure.AUDIBLE_TOP_RATED,
            feedPosition = 0,
        )
        val inputs = HomeShelfInputs(
            continueItems = emptyList(),
            newReleases = emptyList(),
            newReleasesLoading = false,
            newReleasesError = false,
            pinnedShelves = emptyList(),
            continueSeries = emptyList(),
            continueSeriesLoading = false,
            continueSeriesError = false,
            follows = emptyList(),
            preferredLanguages = emptyList(),
            finishedKeys = emptySet(),
            currentBookKey = null,
            dismissedKeys = emptySet(),
            hiddenShelves = emptyList(),
            shelfOrder = emptyList(),
            broaderCatalogue = books,
            includeExternalInRecommendations = true,
        )
        val items = buildProfileItems(
            inputs = inputs,
            profiles = DiscoveryProfiles(listOf(DiscoveryProfile("top", kind = ProfileKind.TOP_RATED))),
            enabled = setOf(BookSource.LIBRIVOX),
            ratings = emptyMap(),
            positiveAuthors = emptyList(),
            completedWorks = emptySet(),
            charts = listOf(chart, chart),
            now = 0L,
        ).getValue("top")

        assertEquals(4, items.size)
        assertEquals(1, items.count { it.book?.workKey?.trim() == "work-1" })
        assertEquals(2, items.count { it.book?.workKey?.isBlank() == true })
        assertEquals(1, items.count { it.externalListing?.listingId == "external" })
    }

    private fun ratedBook(id: String, workKey: String) = Book(
        id = id,
        source = BookSource.LIBRIVOX,
        title = id,
        author = "Author",
        workKey = workKey,
        rating = 4.5,
        ratingCount = 100,
    )
}
