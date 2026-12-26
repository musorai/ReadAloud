package org.readaloud.app.ui

import org.readaloud.app.ui.screens.discovery.SourceChartsTags

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.time.LocalDate
import javax.inject.Inject
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.R
import org.readaloud.app.data.local.prefs.DiscoveryProfileStore
import org.readaloud.app.data.repository.RatingSnapshotStore
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.ExternalChart
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.ListingSeries
import org.readaloud.app.domain.model.PopularRanking
import org.readaloud.app.domain.model.RANK_DETAIL
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.SourceRatingEntry
import org.readaloud.app.domain.repository.ProviderObservationRepository
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.NotificationPermissionRule
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.ui.screens.discovery.DiscoverV2Tags
import org.readaloud.app.ui.screens.discovery.DiscoveryBookTags
import org.readaloud.app.ui.screens.search.SearchTags

@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class DiscoverCollectionE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val notificationPermission = NotificationPermissionRule()

    @Inject
    lateinit var profileStore: DiscoveryProfileStore

    @Inject
    lateinit var observationRepo: ProviderObservationRepository

    @Before
    fun setup() {
        hiltRule.inject()
        FakeHolder.reset()
    }

    private fun enableUsCharts() {
        runBlocking { profileStore.setChartsEnabled(true) }
        reloadChartsFor("GB")
        reloadChartsFor("US")
    }

    private fun reloadChartsFor(market: String) {
        val repository = FakeHolder.scriptedExternalCharts
        val previousRequests = repository.requests.count { it.first == market }
        FakeHolder.chartsClockSkewMs += 31 * 60 * 1000L
        FakeHolder.settingsRepository.state.value = FakeHolder.settingsRepository.state.value.copy(
            discoveryStorefront = market,
        )
        composeRule.waitUntil(timeoutMillis = 10_000) {
            repository.requests.count { it.first == market } > previousRequests
        }
        composeRule.waitForIdle()
    }

    private fun goToDiscover() {
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.awaitTag(SearchTags.LANDING)
        composeRule.awaitTag(SearchTags.FIELD)
    }

    private fun scrollLandingTo(tag: String) {
        composeRule.waitUntil(timeoutMillis = 15_000) {
            runCatching {
                composeRule.onNodeWithTag(DiscoverV2Tags.LIST).performScrollToNode(hasTestTag(tag))
            }.isSuccess
        }
        composeRule.waitForIdle()
    }

    private fun scrollCollectionTo(matcher: SemanticsMatcher) {
        composeRule.onNode(
            hasScrollAction() and hasAnyAncestor(hasTestTag(DiscoverV2Tags.COLLECTION_ROOT)),
            useUnmergedTree = true,
        ).performScrollToNode(matcher)
        composeRule.waitForIdle()
    }

    private fun pressBack() {
        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
    }

    private fun seriesCard(listingId: String) = DiscoverV2Tags.cardTag(
        "series",
        "ext:AUDIBLE:US:$listingId",
    )

    private fun collectionCard(listingId: String) = DiscoverV2Tags.cardTag(
        "collection",
        "ext:AUDIBLE:US:$listingId",
    )

    private fun listing(
        index: Int,
        listingId: String = "series-starter-$index",
        position: String? = "1",
        rating: AttributedRating? = AttributedRating(
            provider = "Audible",
            score = 4.4 + (index % 5) / 10.0,
            scale = 5.0,
            voteCount = 100 + index,
            scope = RatingScope.RECORDING,
        ),
    ) = ExternalListing(
        provider = ExternalProviderId.AUDIBLE,
        storefront = "US",
        listingId = listingId,
        title = "Series Starter $index $listingId",
        author = "Series Author $index",
        narrator = "Series Narrator $index",
        coverUrl = "https://example.com/$listingId.jpg",
        detailUrl = "https://www.audible.com/pd/$listingId",
        price = null,
        currency = null,
        rating = rating,
        language = "en",
        series = listOf(ListingSeries("series-$listingId", "Series $listingId", position)),
        releaseDate = LocalDate.now().minusDays(30),
    )

    private fun seedSeriesCharts(count: Int, unratedFirst: Boolean = false) {
        val starters = (0 until count).map { index ->
            listing(index = index).let { item ->
                if (unratedFirst && index == 0) item.copy(rating = null) else item
            }
        }
        val split = (count + 1) / 2
        FakeHolder.scriptedExternalCharts.charts = listOf(
            ExternalChart(
                measure = PopularRanking.Measure.AUDIBLE_BESTSELLERS,
                listings = starters.take(split) + listOf(
                    listing(index = 20, listingId = "second-volume", position = "2"),
                    listing(index = 21, listingId = "decimal-position", position = "1.0"),
                ),
            ),
            ExternalChart(
                measure = PopularRanking.Measure.AUDIBLE_TOP_RATED,
                listings = starters.drop(split),
            ),
        )
    }

    private fun openSeriesCollection() {
        scrollLandingTo(DiscoverV2Tags.SEE_ALL_SERIES)
        composeRule.awaitTag(DiscoverV2Tags.SEE_ALL_SERIES)
        composeRule.onNodeWithTag(DiscoverV2Tags.SEE_ALL_SERIES).performClick()
        composeRule.awaitTag(DiscoverV2Tags.COLLECTION_ROOT)
    }

    @Test
    fun seriesStartersRailSeeAllOpensCollectionWithResolvedRatingsAndOneTopBar() {
        seedSeriesCharts(count = 4)
        goToDiscover()
        enableUsCharts()

        composeRule.awaitTag(SourceChartsTags.SHELF_LIST, timeoutMs = 15_000)
        scrollLandingTo(DiscoverV2Tags.SEE_ALL_SERIES)
        composeRule.awaitTag(DiscoverV2Tags.SEE_ALL_SERIES)
        composeRule.onNodeWithTag(DiscoverV2Tags.MODULE_SERIES).performScrollTo()
        composeRule.onNodeWithTag(DiscoverV2Tags.MODULE_SERIES).assertIsDisplayed()
        val landingAnchorTop = composeRule.onNodeWithTag(DiscoverV2Tags.MODULE_SERIES)
            .fetchSemanticsNode().boundsInRoot.top
        // Rail is sorted by published rating: index 3 (4.7) outranks index 0 (4.4).
        composeRule.onNodeWithTag(seriesCard("series-starter-3")).assertIsDisplayed()
        composeRule.onAllNodesWithTag(seriesCard("second-volume")).assertCountEquals(0)
        composeRule.onAllNodesWithTag(seriesCard("decimal-position")).assertCountEquals(0)
        composeRule.onAllNodesWithText(composeRule.activity.getString(R.string.discover_v2_book1_badge))
            .onFirst().assertIsDisplayed()

        composeRule.onNodeWithTag(DiscoverV2Tags.SEE_ALL_SERIES).performClick()
        composeRule.awaitTag(DiscoverV2Tags.COLLECTION_ROOT)
        composeRule.onAllNodesWithTag("nav.back").assertCountEquals(1)
        composeRule.onNodeWithTag("nav.back").assertIsDisplayed()
        composeRule.onNodeWithTag("nav.search").assertDoesNotExist()
        composeRule.onNodeWithTag("nav.library").assertDoesNotExist()
        composeRule.onAllNodesWithText(composeRule.activity.getString(R.string.discover_v2_book1_badge))
            .onFirst().assertIsDisplayed()
        composeRule.waitUntil(timeoutMillis = 8_000) {
            composeRule.onAllNodesWithText("★", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(composeRule.onAllNodesWithText("★", substring = true).fetchSemanticsNodes().isNotEmpty())
        val footer = composeRule.activity.resources.getQuantityString(
            R.plurals.discover_v2_collection_footer_count,
            4,
            4,
        )
        scrollCollectionTo(hasText(footer))
        composeRule.onNodeWithText(footer).assertIsDisplayed()

        scrollCollectionTo(hasTestTag(collectionCard("series-starter-0")))
        composeRule.onNodeWithTag(collectionCard("series-starter-0")).performClick()
        composeRule.awaitTag(DiscoveryBookTags.TITLE)
        pressBack()
        composeRule.awaitTag(DiscoverV2Tags.COLLECTION_ROOT)

        pressBack()
        composeRule.awaitTag(SearchTags.LANDING)
        composeRule.onNodeWithTag(DiscoverV2Tags.MODULE_SERIES).assertIsDisplayed()
        composeRule.onAllNodesWithTag("search.clearActiveFilters").assertCountEquals(0)
        val restoredAnchorTop = composeRule.onNodeWithTag(DiscoverV2Tags.MODULE_SERIES)
            .fetchSemanticsNode().boundsInRoot.top
        val listBounds = composeRule.onNodeWithTag(DiscoverV2Tags.LIST).fetchSemanticsNode().boundsInRoot
        assertTrue(
            "series module remains on landing viewport after back: top=$restoredAnchorTop viewport=${listBounds.top}..${listBounds.bottom}",
            restoredAnchorTop >= listBounds.top && restoredAnchorTop < listBounds.bottom,
        )

        composeRule.onNodeWithTag(seriesCard("series-starter-3")).performClick()
        composeRule.awaitTag(DiscoveryBookTags.TITLE)
        pressBack()
        composeRule.awaitTag(SearchTags.LANDING)
        composeRule.onNodeWithTag(DiscoverV2Tags.MODULE_SERIES).assertIsDisplayed()
    }

    @Test
    fun seriesStartersHiddenBelowThreeVerifiedItems() {
        seedSeriesCharts(count = 2)
        goToDiscover()
        enableUsCharts()

        scrollLandingTo(DiscoverV2Tags.MODULE_CHARTS_GLANCE)
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag(DiscoverV2Tags.MODULE_SERIES).assertCountEquals(0)
        composeRule.onAllNodesWithTag(DiscoverV2Tags.SEE_ALL_SERIES).assertCountEquals(0)
    }

    @Test
    fun seriesStartersRowResolvedRatingFromLocalSnapshot() {
        seedSeriesCharts(count = 3, unratedFirst = true)
        val snapshots = RatingSnapshotStore(
            observationRepo,
            Json { ignoreUnknownKeys = true },
            FakeHolder.chartsClock,
        )
        runBlocking {
            snapshots.save(
                listOf(
                    SourceRatingEntry(
                        providerId = ExternalProviderId.AUDIBLE.name,
                        storefront = "US",
                        label = "Audible US",
                        rating = AttributedRating(
                            provider = "Audible US",
                            score = 4.7,
                            scale = 5.0,
                            voteCount = 250,
                            scope = RatingScope.RECORDING,
                        ),
                        title = "Series Starter 0 series-starter-0",
                        author = "Series Author 0",
                        language = "en",
                        narrator = "Series Narrator 0",
                        listingId = "series-starter-0",
                        rankFreshness = RANK_DETAIL,
                        observedAtEpochMs = FakeHolder.chartsClock.nowEpochMs(),
                    ),
                ),
            )
        }
        goToDiscover()
        enableUsCharts()
        openSeriesCollection()

        val ratingTag = DiscoverV2Tags.cardRatingTag(
            "collection",
            "ext:AUDIBLE:US:series-starter-0",
        )
        composeRule.waitUntil(timeoutMillis = 8_000) {
            composeRule.onAllNodesWithTag(ratingTag, useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(ratingTag, useUnmergedTree = true)
            .assertTextContains("★ 4.7", substring = true)
    }
}
