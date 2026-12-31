// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.R
import org.readaloud.app.data.local.prefs.DiscoveryProfileStore
import org.readaloud.app.data.repository.DiscoverPoolRepository
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoverySourceMode
import org.readaloud.app.domain.model.ExternalChart
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.PopularRanking
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.SourceRatingEntry
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.ui.components.InterestSheetTags
import org.readaloud.app.ui.screens.discovery.DiscoverV2Tags
import org.readaloud.app.ui.screens.discovery.SourceChartsTags
import org.readaloud.app.ui.screens.home.HomeTags
import org.readaloud.app.ui.screens.search.SearchTags
import java.time.LocalDate
import javax.inject.Inject

@HiltAndroidTest
@MediumTest
@RunWith(AndroidJUnit4::class)
class TopRatedAndSeriesInterestsE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val cleanGraphRule = org.junit.rules.TestRule { base, _ ->
        object : org.junit.runners.model.Statement() {
            override fun evaluate() {
                FakeHolder.reset()
                base.evaluate()
            }
        }
    }

    @get:Rule(order = 2)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Inject lateinit var profileStore: DiscoveryProfileStore
    @Inject lateinit var pools: DiscoverPoolRepository

    @Before
    fun setup() {
        hiltRule.inject()
        FakeHolder.reset()
    }

    private fun audListing(id: String, title: String, score: Double, votes: Int, genres: List<String>) = ExternalListing(
        provider = ExternalProviderId.AUDIBLE,
        storefront = "US",
        listingId = id,
        title = title,
        author = "Author $id",
        narrator = "Narrator $id",
        coverUrl = null,
        detailUrl = "https://www.audible.com/pd/$id",
        price = null,
        currency = null,
        rating = AttributedRating("Audible", score, 5.0, votes, RatingScope.RECORDING),
        language = "en",
        series = listOf(org.readaloud.app.domain.model.ListingSeries("ser-$id", "Series $id", "1")),
        releaseDate = LocalDate.of(2024, 1, 1),
        genres = genres,
    )

    private fun seedChartsWithComedyAndSciFi() {
        FakeHolder.scriptedExternalCharts.charts = listOf(
            ExternalChart(
                measure = PopularRanking.Measure.AUDIBLE_TOP_RATED,
                listings = listOf(
                    audListing("COMEDY1", "French & Saunders Comedy Hour", 4.99, 50_000, listOf("Comedy & Humor", "Arts & Entertainment")),
                    audListing("SCIFI1", "SciFi High Starter", 4.90, 10_000, listOf("Science Fiction & Fantasy")),
                    audListing("SCIFI2", "SciFi Lower Starter", 4.70, 5_000, listOf("Science Fiction", "Fantasy")),
                ),
            ),
        )
        runBlocking { pools.invalidateAll(); profileStore.setChartsEnabled(true) }
        FakeHolder.settingsRepository.state.value = AppSettings(
            enabledSources = listOf(BookSource.LIBRIVOX.name, BookSource.AKNINGA.name),
            discoverySourceMode = DiscoverySourceMode.EXPLICIT,
            preferredLanguages = emptyList(),
            discoveryInterestGenreIds = listOf("fantasy_scifi"),
            discoveryInterestSetupDone = true,
        )
        composeRule.waitForIdle()
    }

    @Test
    fun homeTopRatedFollowsInterestsAndGenresButtonOpensInterestSheet() {
        seedChartsWithComedyAndSciFi()
        // Home was already composed at launch: toggle charts to force a fresh native chart load with seeded rows.
        runBlocking { profileStore.setChartsEnabled(false) }
        runBlocking { profileStore.setChartsEnabled(true) }
        composeRule.waitForIdle()

        composeRule.waitUntil(timeoutMillis = 15_000) {
            composeRule.onAllNodesWithTag(HomeTags.TOP_RATED_GENRES).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(HomeTags.TOP_RATED_GENRES).performScrollTo()
        composeRule.onNodeWithTag(HomeTags.TOP_RATED_GENRES).assertIsDisplayed()
        composeRule.onAllNodesWithText("French & Saunders Comedy Hour", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("SciFi High Starter", substring = true).assertCountEquals(1)

        composeRule.onNodeWithTag(HomeTags.TOP_RATED_GENRES).performClick()
        composeRule.waitUntil(timeoutMillis = 8_000) {
            composeRule.onAllNodesWithTag(InterestSheetTags.SHEET).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(InterestSheetTags.SHEET).assertIsDisplayed()
    }

    @Test
    fun discoverTopRatedGenresPillOpensInterestSheetAndExcludesOutsideInterests() {
        seedChartsWithComedyAndSciFi()
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag(SearchTags.LANDING).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(DiscoverV2Tags.LIST).performScrollToNode(hasTestTag(SourceChartsTags.SHELF))
        composeRule.onNodeWithTag(SourceChartsTags.TOP_RATED_GENRES).assertIsDisplayed()
        composeRule.onAllNodesWithText("French & Saunders Comedy Hour", substring = true).assertCountEquals(0)

        composeRule.onNodeWithTag(SourceChartsTags.TOP_RATED_GENRES).performClick()
        composeRule.waitUntil(timeoutMillis = 8_000) {
            composeRule.onAllNodesWithTag(InterestSheetTags.SHEET).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(InterestSheetTags.SHEET).assertIsDisplayed()
    }

    @Test
    fun genreSpotlightLibriVoxCardShowsEnrichedBookRatingTag() {
        val frank = Book(
            id = "lv-frank", source = BookSource.LIBRIVOX, title = "Frankenstein",
            author = "Mary Shelley", narrator = "Volunteer Reader", language = "en",
            genre = "Science Fiction",
        )
        FakeHolder.bookRepository.perSourceSearch = mapOf(BookSource.LIBRIVOX to listOf(frank))
        FakeHolder.liveRatingLookup.workByTitle["Frankenstein"] = SourceRatingEntry(
            providerId = ExternalProviderId.AUDIBLE.name,
            storefront = "US",
            label = "Audible US",
            rating = AttributedRating("Audible", 4.6, 5.0, 1_500, RatingScope.WORK),
            title = "Frankenstein",
            author = "Mary Shelley",
            language = "en",
            detailUrl = "https://www.audible.com/pd/B00FRANK001",
            listingId = "B00FRANK001",
        )
        FakeHolder.settingsRepository.state.value = AppSettings(
            enabledSources = listOf(BookSource.LIBRIVOX.name),
            discoverySourceMode = DiscoverySourceMode.EXPLICIT,
            preferredLanguages = emptyList(),
            discoveryInterestGenreIds = listOf("fantasy_scifi"),
            discoveryInterestSetupDone = true,
        )
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag(DiscoverV2Tags.LIST).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(DiscoverV2Tags.LIST)
            .performScrollToNode(hasTestTag(DiscoverV2Tags.MODULE_GENRE))
        composeRule.waitUntil(timeoutMillis = 15_000) {
            composeRule.onAllNodesWithText("Book rating", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(composeRule.onAllNodesWithText("Book rating", substring = true).fetchSemanticsNodes().isNotEmpty())
    }
}
