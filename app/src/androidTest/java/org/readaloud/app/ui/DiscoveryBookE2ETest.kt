package org.readaloud.app.ui

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.data.local.db.entity.ProviderObservationEntity
import org.readaloud.app.domain.repository.ObservationKind
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.SourceRatingEntry
import org.readaloud.app.MainActivity
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.ui.screens.discovery.DiscoverV2Tags
import org.readaloud.app.ui.screens.discovery.DiscoveryBookTags
import org.readaloud.app.ui.screens.search.SearchTags

/**
 * The shared book view journeys (discovery design section 5; plan group
 * E10): an external listing's route restores from the LOCAL observation
 * store — the route makes NO external request — shows the verified store
 * link-out and the recording's published rating, and a lookup miss is a
 * retryable state.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class DiscoveryBookE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun setup() {
        FakeHolder.reset()
    }

    private fun seedObservation() {
        kotlinx.coroutines.runBlocking {
            FakeHolder.database.providerObservationDao().upsert(
                ProviderObservationEntity(
                    providerId = "AUDIBLE", market = "US", entityKind = ObservationKind.LISTING.name,
                    entityId = "B000DUNE",
                    payloadJson = """{"title":"Dune","author":"Frank Herbert","detailUrl":"https://www.audible.com/pd/B000DUNE"}""",
                    observedAt = 1000, expiresAt = Long.MAX_VALUE, matcherVersion = null,
                ),
            )
        }
    }

    private fun seedCombinedRatingEvidence() {
        kotlinx.coroutines.runBlocking {
            FakeHolder.database.providerObservationDao().upsert(
                ProviderObservationEntity(
                    providerId = "AUDIBLE",
                    market = "US",
                    entityKind = ObservationKind.LISTING.name,
                    entityId = "B000DUNE",
                    payloadJson = """
                        {"title":"Dune","author":"Frank Herbert","detailUrl":"https://www.audible.com/pd/B000DUNE","narrator":"Scott Brick","ratingScore":4.0,"ratingScale":5.0,"ratingVotes":100}
                    """.trimIndent(),
                    observedAt = 1000,
                    expiresAt = Long.MAX_VALUE,
                    matcherVersion = null,
                ),
            )
            val observations = org.readaloud.app.data.repository.RoomProviderObservationRepository(
                FakeHolder.database.providerObservationDao(),
                FakeHolder.chartsClock,
            )
            val snapshots = org.readaloud.app.data.repository.RatingSnapshotStore(
                observations,
                kotlinx.serialization.json.Json { ignoreUnknownKeys = true },
                FakeHolder.chartsClock,
            )
            snapshots.save(
                listOf(
                    SourceRatingEntry(
                        providerId = ExternalProviderId.APPLE_BOOKS.name,
                        storefront = "US",
                        label = "Apple Books US",
                        rating = AttributedRating(
                            provider = "Apple Books",
                            score = 5.0,
                            scale = 5.0,
                            voteCount = 300,
                            scope = RatingScope.RECORDING,
                        ),
                        title = "Dune",
                        author = "Frank Herbert",
                        language = "en",
                        detailUrl = "https://books.apple.com/us/audiobook/idapple-dune-test",
                        narrator = "Scott Brick",
                        listingId = "apple-dune-test",
                        observedAtEpochMs = FakeHolder.chartsClock.nowEpochMs(),
                    ),
                ),
            )
        }
    }

    /** Search → accept → tap the external row: the UI path to the route. */
    /** Returns the request count after the search (the route adds none). */
    private fun navigateToExternalBookView(beforeClick: () -> Unit = {}): Int {
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.awaitTag(SearchTags.OPEN)
        composeRule.onNodeWithTag(SearchTags.OPEN).performClick()
        composeRule.awaitTag(SearchTags.FIELD)
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("dune")
        composeRule.onNodeWithTag(SearchTags.FIELD).performImeAction()
        composeRule.awaitTag(SearchTags.EXTERNAL_DISCLOSURE)
        composeRule.onNodeWithTag(SearchTags.EXTERNAL_ACCEPT).performClick()
        // The first test of the process pays the Hilt/Room cold-start cost.
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag(SearchTags.EXTERNAL_ROW).fetchSemanticsNodes().isNotEmpty()
        }
        val requests = FakeHolder.scriptedExternalCatalog.requests.size
        beforeClick()
        composeRule.onNodeWithTag(SearchTags.EXTERNAL_ROW).performClick()
        return requests
    }

    @Test
    fun externalListingRouteRestoresLocallyWithoutRequests() {
        seedObservation()
        val requestsAfterSearch = navigateToExternalBookView()

        // The route restores from the local observation: title, verified
        // link-out, and the connected candidate (ungrouped, unverified).
        composeRule.awaitTag(DiscoveryBookTags.TITLE)
        composeRule.onNodeWithTag(DiscoveryBookTags.EXTERNAL_LINK).assertExists()
        // NO additional external request: the route is local-only.
        assertEquals(
            requestsAfterSearch,
            FakeHolder.scriptedExternalCatalog.requests.size,
        )
    }
    @Test
    fun findACopyRunsCatalogueSearchAndShowsAnUnverifiedRecording() {
        seedObservation()
        val storefrontBefore = navigateToExternalBookView()
        FakeHolder.bookRepository.perSourceSearch = mapOf(
            BookSource.LIBRIVOX to listOf(
                Book(id = "public-copy", source = BookSource.LIBRIVOX, title = "Dune", author = "Frank Herbert"),
            ),
        )
        val before = FakeHolder.bookRepository.searchQueries.size
        composeRule.awaitTag(DiscoveryBookTags.FIND_COPY)
        composeRule.onNodeWithTag(DiscoveryBookTags.FIND_COPY).performClick()
        composeRule.awaitTag(DiscoveryBookTags.CANDIDATE_ROW)
        composeRule.onNodeWithTag(DiscoveryBookTags.CANDIDATE_ROW, useUnmergedTree = true)
            .assert(hasAnyDescendant(hasText("LibriVox")))
            .assert(hasAnyDescendant(hasText("Dune — Frank Herbert")))

        assertTrue(FakeHolder.bookRepository.searchQueries.drop(before).any {
            it.query == "Dune" && it.source == BookSource.LIBRIVOX
        })
        assertEquals(storefrontBefore, FakeHolder.scriptedExternalCatalog.requests.size)
        composeRule.onNodeWithTag(DiscoveryBookTags.OFFER_ROW).assertDoesNotExist()
    }

    @Test
    fun ratingsSectionCombinesMatchingSourcesAndExpandsExplanations() {
        navigateToExternalBookView(beforeClick = ::seedCombinedRatingEvidence)
        composeRule.awaitTag(DiscoveryBookTags.TITLE)
        composeRule.awaitTag(DiscoverV2Tags.RATINGS_CARD)

        composeRule.onAllNodesWithTag(DiscoverV2Tags.RATINGS_CARD).assertCountEquals(1)
        composeRule.onAllNodesWithTag(DiscoveryBookTags.RATING_ROW).assertCountEquals(1)
        composeRule.onAllNodesWithTag(
            DiscoverV2Tags.ratingRowTag(ExternalProviderId.AUDIBLE.name, "US"),
            useUnmergedTree = true,
        ).assertCountEquals(1)
        composeRule.onAllNodesWithTag(
            DiscoverV2Tags.ratingRowTag(ExternalProviderId.APPLE_BOOKS.name, "US"),
            useUnmergedTree = true,
        ).assertCountEquals(1)
        composeRule.onNodeWithTag(DiscoverV2Tags.RATINGS_COMBINED_SUMMARY).assertExists()
        val expectedMean = (4.0 * 100 + 5.0 * 300) / 400
        assertEquals(4.75, expectedMean, 0.0)
        composeRule.onNodeWithText("4.75", useUnmergedTree = true).assertExists()

        composeRule.onNodeWithTag(DiscoverV2Tags.RATINGS_HOW_BOX).assertDoesNotExist()
        composeRule.onNodeWithTag(DiscoverV2Tags.RATINGS_HOW).performScrollTo().performClick()
        composeRule.awaitTag(DiscoverV2Tags.RATINGS_HOW_BOX)
        for (textRes in listOf(
            org.readaloud.app.R.string.discover_v2_combined_explain_1,
            org.readaloud.app.R.string.discover_v2_combined_explain_2,
            org.readaloud.app.R.string.discover_v2_combined_explain_3,
        )) {
            composeRule.onNodeWithText(composeRule.activity.getString(textRes)).assertExists()
        }
        composeRule.onNodeWithTag(DiscoverV2Tags.RATINGS_HOW).performScrollTo().performClick()
        composeRule.onNodeWithTag(DiscoverV2Tags.RATINGS_HOW_BOX).assertDoesNotExist()
        composeRule.onNodeWithTag(DiscoverV2Tags.RATINGS_HOW).performScrollTo().performClick()
        composeRule.awaitTag(DiscoverV2Tags.RATINGS_HOW_BOX)
    }

}
