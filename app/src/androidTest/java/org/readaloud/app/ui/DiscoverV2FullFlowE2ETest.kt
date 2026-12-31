// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.time.LocalDate
import javax.inject.Inject
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.R
import org.readaloud.app.data.local.db.entity.ProviderObservationEntity
import org.readaloud.app.data.local.prefs.DiscoveryProfileStore
import org.readaloud.app.data.repository.RatingSnapshotStore
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoverySourceMode
import org.readaloud.app.domain.model.ExternalChart
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.ListingSeries
import org.readaloud.app.domain.model.PopularRanking
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.SourcePage
import org.readaloud.app.domain.model.SourceRatingEntry
import org.readaloud.app.domain.model.UpdateEvent
import org.readaloud.app.domain.repository.ObservationKind
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.NotificationPermissionRule
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.ui.screens.discovery.DiscoverV2Tags
import org.readaloud.app.ui.screens.discovery.DiscoveryBookTags
import org.readaloud.app.ui.screens.discovery.ShelfSource
import org.readaloud.app.ui.screens.discovery.SourceChartsTags
import org.readaloud.app.ui.screens.search.SearchTags

/** Full Discover R1 navigation, visibility, restoration and accessibility journeys. */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class DiscoverV2FullFlowE2ETest {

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

    @get:Rule
    val notificationPermission = NotificationPermissionRule()

    @Inject
    lateinit var profileStore: DiscoveryProfileStore

    @Inject
    lateinit var snapshotStore: RatingSnapshotStore

    @Inject
    lateinit var pools: org.readaloud.app.data.repository.DiscoverPoolRepository

    @Before
    fun setup() {
        hiltRule.inject()
        FakeHolder.reset()
    }

    private val allTestSources = listOf(
        BookSource.LIBRIVOX,
        BookSource.AKNINGA,
        BookSource.INTERNET_ARCHIVE,
        BookSource.KNIGAVUHE,
        BookSource.LITRES,
    )

    private val moduleTags = listOf(
        DiscoverV2Tags.MODULE_BROWSE_BY,
        DiscoverV2Tags.MODULE_GENRE,
        DiscoverV2Tags.MODULE_INTENT,
        SourceChartsTags.SHELF,
        DiscoverV2Tags.MODULE_MOSAICS,
        DiscoverV2Tags.MODULE_SERIES,
        DiscoverV2Tags.MODULE_CHARTS_GLANCE,
        DiscoverV2Tags.MODULE_PEOPLE,
        DiscoverV2Tags.MODULE_NEW_RELEASES,
        DiscoverV2Tags.MODULE_FOLLOWS,
    )

    private fun goToDiscover() {
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.awaitTag(SearchTags.LANDING)
        composeRule.awaitTag(SearchTags.FIELD)
    }

    private fun scrollLandingTo(tag: String) {
        try {
            composeRule.waitUntil(timeoutMillis = 15_000) {
                runCatching {
                    composeRule.onNodeWithTag(DiscoverV2Tags.LIST).performScrollToNode(hasTestTag(tag))
                }.isSuccess
            }
        } catch (timeout: Throwable) {
            throw AssertionError("Timed out scrolling Discover landing to $tag", timeout)
        }
        composeRule.waitForIdle()
    }

    private fun scrollLandingToIndex(index: Int) {
        composeRule.onNodeWithTag(DiscoverV2Tags.LIST)
            .performSemanticsAction(SemanticsActions.ScrollToIndex) { action -> action(index) }
        composeRule.waitForIdle()
    }

    private fun audibleListing(
        id: String,
        title: String,
        author: String,
        narrator: String,
        cover: String,
        score: Double,
        votes: Int,
        series: ListingSeries? = null,
    ) = ExternalListing(
        provider = ExternalProviderId.AUDIBLE,
        storefront = "US",
        listingId = id,
        title = title,
        author = author,
        narrator = narrator,
        coverUrl = cover,
        detailUrl = "https://www.audible.com/pd/$id",
        price = null,
        currency = null,
        rating = AttributedRating("Audible", score, 5.0, votes, RatingScope.RECORDING),
        language = "en",
        series = listOfNotNull(series),
        releaseDate = LocalDate.of(2020, 1, 1),
        genres = listOf("Science Fiction & Fantasy"),
    )

    private fun appleListing(index: Int) = ExternalListing(
        provider = ExternalProviderId.APPLE_BOOKS,
        storefront = "US",
        listingId = "apple-$index",
        title = "Apple Book $index",
        author = "Apple Author $index",
        narrator = "Apple Narrator $index",
        coverUrl = "https://covers.example/apple-$index.jpg",
        detailUrl = "https://books.apple.com/us/audiobook/id$index",
        price = null,
        currency = null,
        rating = AttributedRating(
            provider = "Apple Books",
            score = 4.5 + index * 0.05,
            scale = 5.0,
            voteCount = 1_000 + index * 100,
            scope = RatingScope.RECORDING,
        ),
        language = "en",
    )

    private fun seedFullLanding(
        chartsEnabled: Boolean = true,
        litresEnabled: Boolean = true,
    ) {
        val enabled = allTestSources.filter { litresEnabled || it != BookSource.LITRES }
        runBlocking { profileStore.setChartsEnabled(chartsEnabled) }
        FakeHolder.settingsRepository.state.value = AppSettings(
            enabledSources = enabled.map { it.name },
            discoverySourceMode = DiscoverySourceMode.EXPLICIT,
            preferredLanguages = emptyList(),
            discoveryInterestGenreIds = listOf("fantasy_scifi"),
            discoveryInterestSetupDone = true,
        )

        val best = (0 until 8).map { index ->
            audibleListing(
                id = "best-$index",
                title = "Bestseller $index",
                author = if (index < 3) "Shared Author" else "Best Author $index",
                narrator = if (index < 3) "Shared Narrator" else "Best Narrator $index",
                cover = "https://covers.example/best-$index.jpg",
                score = 4.4 + index * 0.05,
                votes = 500 + index * 25,
                series = if (index < 4) {
                    ListingSeries("series-$index", "Starter Series $index", "1")
                } else {
                    null
                },
            )
        }
        val top = (0 until 4).map { index ->
            audibleListing(
                id = "top-$index",
                title = "Top Rated $index",
                author = "Top Author $index",
                narrator = "Top Narrator $index",
                cover = "https://covers.example/top-$index.jpg",
                score = 4.8 + index * 0.02,
                votes = 2_000 + index * 100,
            )
        }
        FakeHolder.scriptedExternalCharts.charts = listOf(
            ExternalChart(PopularRanking.Measure.AUDIBLE_BESTSELLERS, best),
            ExternalChart(PopularRanking.Measure.AUDIBLE_TOP_RATED, top),
        )
        val apple = (0 until 5).map(::appleListing)
        FakeHolder.scriptedExternalCharts.ratings = { provider, market ->
            if (provider == ExternalProviderId.APPLE_BOOKS) {
                apple.map { it.copy(storefront = market) }
            } else {
                emptyList()
            }
        }

        val genreBooks = enabled.mapNotNull { source ->
            when (source) {
                BookSource.LIBRIVOX, BookSource.AKNINGA, BookSource.KNIGAVUHE -> source
                else -> null
            }
        }.flatMap { source ->
            (0 until 3).map { index ->
                Book(
                    id = "genre-${source.name}-$index",
                    source = source,
                    title = "Genre ${source.name} $index",
                    author = "Genre Author $index",
                    coverUrl = "https://covers.example/genre-${source.name}-$index.jpg",
                    durationMs = (index + 2) * 3_600_000L,
                    language = if (source == BookSource.LIBRIVOX) "en" else "ru",
                )
            }
        }
        FakeHolder.bookRepository.perSourceSearch = genreBooks.groupBy { it.source }

        val releases = enabled.filter { it != BookSource.LITRES }.flatMap { source ->
            (0 until 2).map { index ->
                Book(
                    id = "release-${source.name}-$index",
                    source = source,
                    title = "Release ${source.name} $index",
                    author = "Release Author $index",
                    coverUrl = "https://covers.example/release-${source.name}-$index.jpg",
                    durationMs = (index + 1) * 3_600_000L,
                    addedAt = 1_797_000_000_000L + index,
                )
            }
        }
        FakeHolder.bookRepository.perSourceBrowse = releases.groupBy { it.source }
        FakeHolder.bookRepository.popularFreeFeedPages = mapOf(
            0 to SourcePage(
                books = (0 until 4).map { index ->
                    Book(
                        id = "litres-$index",
                        source = BookSource.LITRES,
                        title = "Litres Book $index",
                        author = "Litres Author $index",
                        narrator = "Litres Narrator $index",
                        coverUrl = "https://covers.example/litres-$index.jpg",
                        rating = 4.5 + index * 0.05,
                        ratingCount = 200 + index,
                        url = "https://www.litres.ru/book/litres-$index/",
                    )
                },
                fullPage = false,
            ),
        )
        FakeHolder.updateRepository.events.value = (0 until 2).map { index ->
            UpdateEvent(
                id = "LIBRIVOX:follow-$index:AUTHOR",
                bookSource = BookSource.LIBRIVOX,
                bookId = "follow-$index",
                title = "Followed Book $index",
                author = "Followed Author $index",
                reasonType = FollowEntityType.AUTHOR,
                reasonLabel = "Followed author",
                createdAt = 1_797_000_100_000L + index,
                seen = false,
                dismissed = false,
            )
        }
        // Activity launch before seeding can warm DiscoverPoolRepository from leftover fakes.
        composeRule.waitForIdle()
        runBlocking { pools.invalidateAll() }
    }

    @Test
    fun seededFullLandingRendersAllTenModulesInOrderWithPinnedSearch() {
        seedFullLanding()
        goToDiscover()
        composeRule.onNodeWithTag(SearchTags.FIELD).assertIsDisplayed()
        composeRule.awaitTag(DiscoverV2Tags.LIST)

        // Bring every lazy item into composition once so all asynchronous pools settle.
        moduleTags.forEach { tag ->
            scrollLandingTo(tag)
            composeRule.onNodeWithTag(tag).assertExists()
        }
        scrollLandingToIndex(0)

        val matcher = SemanticsMatcher("Discover module root") { node ->
            node.config.getOrElseNullable(SemanticsProperties.TestTag) { null } in moduleTags
        }
        val observed = mutableListOf<String>()
        for (index in moduleTags.indices) {
            scrollLandingToIndex(index)
            composeRule.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes()
                .sortedBy { it.boundsInRoot.top }
                .forEach { node ->
                    val tag = node.config.getOrElseNullable(SemanticsProperties.TestTag) { null } ?: return@forEach
                    if (tag !in observed) observed += tag
                }
        }
        assertEquals("all ten modules mount in canonical R1 order", moduleTags, observed)
        composeRule.onNodeWithTag(SearchTags.FIELD).assertIsDisplayed()

        scrollLandingToIndex(0)
        var pageSwipes = 0
        var followsDisplayed = false
        val viewportPx = composeRule.onNodeWithTag(DiscoverV2Tags.LIST)
            .fetchSemanticsNode().boundsInRoot.height
        while (pageSwipes < 30 && !followsDisplayed) {
            composeRule.onNodeWithTag(DiscoverV2Tags.LIST)
                .performSemanticsAction(SemanticsActions.ScrollBy) { action -> action(0f, viewportPx) }
            pageSwipes++
            composeRule.waitForIdle()
            followsDisplayed = runCatching {
                composeRule.onNodeWithTag(DiscoverV2Tags.MODULE_FOLLOWS).assertIsDisplayed()
            }.isSuccess
        }
        assertTrue("the last module must be reachable by semantic page scrolling", followsDisplayed)
        assertTrue("full R1 feed must span at least three page swipes, got $pageSwipes", pageSwipes >= 3)
        composeRule.onNodeWithTag(SearchTags.FIELD).assertIsDisplayed()
    }

    @Test
    fun chartsDisabledHideAudibleGlanceTabMosaicAndNativePoolRequests() {
        seedFullLanding(chartsEnabled = false)
        // The activity exists before @Before. Let its previous default-true Home
        // collection finish, then measure only the charts-off Discover session.
        composeRule.waitForIdle()
        FakeHolder.scriptedExternalCharts.requests.clear()
        goToDiscover()

        scrollLandingTo(DiscoverV2Tags.MODULE_CHARTS_GLANCE)
        composeRule.onAllNodesWithTag(DiscoverV2Tags.chartsTab(ShelfSource.AUDIBLE.key))
            .assertCountEquals(0)
        composeRule.onNodeWithTag(DiscoverV2Tags.chartsTab(ShelfSource.APPLE.key)).assertExists()
        scrollLandingTo(DiscoverV2Tags.MODULE_MOSAICS)
        composeRule.onAllNodesWithTag(DiscoverV2Tags.mosaic("audible")).assertCountEquals(0)
        composeRule.waitForIdle()
        assertTrue(
            "disabled Audible charts must not issue native chart requests: " +
                FakeHolder.scriptedExternalCharts.requests,
            FakeHolder.scriptedExternalCharts.requests.none { (_, measure) ->
                measure.startsWith("AUDIBLE_")
            },
        )
    }

    @Test
    fun litresDisabledHidesLitresGlanceTab() {
        seedFullLanding(litresEnabled = false)
        goToDiscover()
        scrollLandingTo(DiscoverV2Tags.MODULE_CHARTS_GLANCE)
        composeRule.onAllNodesWithTag(DiscoverV2Tags.chartsTab(ShelfSource.LITRES.key))
            .assertCountEquals(0)
        composeRule.onNodeWithTag(DiscoverV2Tags.chartsTab(ShelfSource.AUDIBLE.key)).assertExists()
        composeRule.onNodeWithTag(DiscoverV2Tags.chartsTab(ShelfSource.APPLE.key)).assertExists()
    }

    @Test
    fun zeroSourcesLandingHidesPublicModulesAndMakesNoPoolRequests() {
        FakeHolder.scriptedExternalCharts.seedSampleCharts()
        FakeHolder.settingsRepository.state.value = AppSettings(
            enabledSources = emptyList(),
            discoverySourceMode = DiscoverySourceMode.EXPLICIT,
        )
        goToDiscover()
        composeRule.awaitTag(SearchTags.NO_SOURCES)
        composeRule.onNodeWithTag(SearchTags.MANAGE_SOURCES).assertExists()
        composeRule.onAllNodesWithTag(SourceChartsTags.SHELF).assertCountEquals(0)
        for (tag in listOf(
            DiscoverV2Tags.MODULE_INTENT,
            DiscoverV2Tags.MODULE_CHARTS_GLANCE,
            DiscoverV2Tags.MODULE_MOSAICS,
            DiscoverV2Tags.MODULE_GENRE,
            DiscoverV2Tags.MODULE_NEW_RELEASES,
        )) {
            composeRule.onAllNodesWithTag(tag).assertCountEquals(0)
        }
        composeRule.waitForIdle()
        val requests = FakeHolder.scriptedExternalCharts.requests.size
        Thread.sleep(1_000)
        composeRule.waitForIdle()
        assertEquals(requests, FakeHolder.scriptedExternalCharts.requests.size)
    }

    @Test
    fun privateOriginEntrySkipsPublicLandingAndDoesNotGrowPoolRequests() {
        FakeHolder.scriptedExternalCharts.seedSampleCharts()
        FakeHolder.settingsRepository.state.value = AppSettings(
            enabledSources = emptyList(),
            discoverySourceMode = DiscoverySourceMode.EXPLICIT,
        )
        goToDiscover()
        composeRule.awaitTag(SearchTags.NO_SOURCES)
        composeRule.waitForIdle()
        val requests = FakeHolder.scriptedExternalCharts.requests.size

        composeRule.runOnUiThread {
            composeRule.activity.searchViewModel.openWith(privateOrigin = true)
        }
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag(DiscoverV2Tags.LIST).assertCountEquals(0)
        composeRule.onAllNodesWithTag(SearchTags.LANDING).assertCountEquals(0)
        Thread.sleep(1_000)
        composeRule.waitForIdle()
        assertEquals(requests, FakeHolder.scriptedExternalCharts.requests.size)
    }

    @Test
    fun genreSeeAllBackRestoresAnchorAndHasNoActiveFilterSummary() {
        seedFullLanding()
        goToDiscover()
        scrollLandingTo(DiscoverV2Tags.MODULE_GENRE)
        composeRule.awaitTag(DiscoverV2Tags.cardTag("genre", "LIBRIVOX:genre-LIBRIVOX-0"))
        scrollLandingTo(DiscoverV2Tags.SEE_ALL_GENRE)
        val anchor = composeRule.onNodeWithTag(DiscoverV2Tags.SEE_ALL_GENRE)
            .fetchSemanticsNode().boundsInRoot.top

        composeRule.onNodeWithTag(DiscoverV2Tags.SEE_ALL_GENRE).performClick()
        composeRule.awaitTag(SearchTags.FILTER_SOURCES)
        composeRule.onNodeWithTag(SearchTags.LANDING).assertDoesNotExist()
        composeRule.awaitTag("${SearchTags.CANONICAL_GENRE_CHIP}.fantasy_scifi")

        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.awaitTag(SearchTags.LANDING)
        composeRule.awaitTag(DiscoverV2Tags.SEE_ALL_GENRE)
        composeRule.onAllNodesWithTag("search.clearActiveFilters").assertCountEquals(0)
        val restored = composeRule.onNodeWithTag(DiscoverV2Tags.SEE_ALL_GENRE)
            .fetchSemanticsNode().boundsInRoot.top
        assertTrue(abs(restored - anchor) <= 2.0f)
    }

    @Test
    fun seriesSeeAllBackRestoresAnchorAndHasNoActiveFilterSummary() {
        seedFullLanding()
        goToDiscover()
        scrollLandingTo(DiscoverV2Tags.MODULE_SERIES)
        composeRule.awaitTag(DiscoverV2Tags.SEE_ALL_SERIES)
        val anchor = composeRule.onNodeWithTag(DiscoverV2Tags.SEE_ALL_SERIES)
            .fetchSemanticsNode().boundsInRoot.top

        composeRule.onNodeWithTag(DiscoverV2Tags.SEE_ALL_SERIES).performClick()
        composeRule.awaitTag(DiscoverV2Tags.COLLECTION_ROOT)
        composeRule.onNodeWithTag(SearchTags.LANDING).assertDoesNotExist()

        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.awaitTag(SearchTags.LANDING)
        composeRule.awaitTag(DiscoverV2Tags.SEE_ALL_SERIES)
        composeRule.onAllNodesWithTag("search.clearActiveFilters").assertCountEquals(0)
        val restored = composeRule.onNodeWithTag(DiscoverV2Tags.SEE_ALL_SERIES)
            .fetchSemanticsNode().boundsInRoot.top
        assertTrue(abs(restored - anchor) <= 2.0f)
    }

    private fun seedNativeRatingObservation() {
        runBlocking {
            FakeHolder.database.providerObservationDao().upsert(
                ProviderObservationEntity(
                    providerId = ExternalProviderId.AUDIBLE.name,
                    market = "US",
                    entityKind = ObservationKind.LISTING.name,
                    entityId = "B000DUNE",
                    payloadJson = """
                        {"title":"Dune","author":"Frank Herbert","detailUrl":"https://www.audible.com/pd/B000DUNE","narrator":"Scott Brick","ratingScore":4.0,"ratingScale":5.0,"ratingVotes":100}
                    """.trimIndent(),
                    observedAt = 1_000,
                    expiresAt = Long.MAX_VALUE,
                    matcherVersion = null,
                ),
            )
        }
    }

    private fun seedAppleRatingSnapshot() {
        runBlocking {
            snapshotStore.save(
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

    private fun navigateToExternalBookView(beforeClick: () -> Unit = {}) {
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.awaitTag(SearchTags.OPEN)
        composeRule.onNodeWithTag(SearchTags.OPEN).performClick()
        composeRule.awaitTag(SearchTags.FIELD)
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("dune")
        composeRule.onNodeWithTag(SearchTags.FIELD).performImeAction()
        composeRule.awaitTag(SearchTags.EXTERNAL_DISCLOSURE)
        composeRule.onNodeWithTag(SearchTags.EXTERNAL_ACCEPT).performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag(SearchTags.EXTERNAL_ROW).fetchSemanticsNodes().isNotEmpty()
        }
        beforeClick()
        composeRule.onNodeWithTag(SearchTags.EXTERNAL_ROW).performClick()
        composeRule.awaitTag(DiscoveryBookTags.TITLE)
        composeRule.awaitTag(DiscoverV2Tags.RATINGS_CARD)
        composeRule.onNodeWithTag(DiscoveryBookTags.RATING_ROW).performScrollTo()
    }

    private fun assertSingleRatingsCardAndRow() {
        composeRule.onAllNodesWithTag(DiscoverV2Tags.RATINGS_CARD).assertCountEquals(1)
        composeRule.onAllNodesWithTag(DiscoveryBookTags.RATING_ROW).assertCountEquals(1)
        val workScopeCount = composeRule.onAllNodesWithText(
            composeRule.activity.getString(R.string.rating_work_scope),
        ).fetchSemanticsNodes().size
        assertTrue("recording-only detail has at most one work-scope caption", workScopeCount <= 1)
    }

    private fun assertRatingRowsMeetMinimumTouchTarget() {
        val matcher = SemanticsMatcher("rating source rows") { node ->
            node.config.getOrElseNullable(SemanticsProperties.TestTag) { null }
                ?.startsWith("discoverV2.ratingRow.") == true
        }
        val rows = composeRule.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue("at least one provider rating row must be present", rows.isNotEmpty())
        val minPx = with(composeRule.density) { 42.dp.toPx() - 1f }
        rows.forEach { node ->
            val tag = node.config.getOrElseNullable(SemanticsProperties.TestTag) { null }.orEmpty()
            assertTrue("$tag height ${node.boundsInRoot.height} is below $minPx", node.boundsInRoot.height >= minPx)
        }
    }

    @Test
    fun nativeOnlyRatingsHaveOneCardOneRowContainerAndAccessibleTargets() {
        navigateToExternalBookView(beforeClick = ::seedNativeRatingObservation)
        assertSingleRatingsCardAndRow()
        composeRule.onAllNodesWithTag(
            DiscoverV2Tags.ratingRowTag(ExternalProviderId.AUDIBLE.name, "US"),
            useUnmergedTree = true,
        ).assertCountEquals(1)
        composeRule.onAllNodesWithTag(DiscoverV2Tags.RATINGS_COMBINED_SUMMARY).assertCountEquals(0)
        assertRatingRowsMeetMinimumTouchTarget()
    }

    @Test
    fun combinedTwoSourceRatingsHaveOneCardOneRowContainerAndAccessibleTargets() {
        navigateToExternalBookView(
            beforeClick = {
                seedNativeRatingObservation()
                seedAppleRatingSnapshot()
            },
        )
        assertSingleRatingsCardAndRow()
        composeRule.onAllNodesWithTag(
            DiscoverV2Tags.ratingRowTag(ExternalProviderId.AUDIBLE.name, "US"),
            useUnmergedTree = true,
        ).assertCountEquals(1)
        composeRule.onAllNodesWithTag(
            DiscoverV2Tags.ratingRowTag(ExternalProviderId.APPLE_BOOKS.name, "US"),
            useUnmergedTree = true,
        ).assertCountEquals(1)
        composeRule.onNodeWithTag(DiscoverV2Tags.RATINGS_COMBINED_SUMMARY).assertExists()
        assertRatingRowsMeetMinimumTouchTarget()
    }

    private fun optionalTouchBounds(node: SemanticsNode): Rect? {
        val getter = SemanticsProperties::class.java.methods.firstOrNull { method ->
            method.name == "getTouchBoundsInRoot" && method.parameterTypes.isEmpty()
        } ?: return null
        val key = runCatching { getter.invoke(SemanticsProperties) }.getOrNull() ?: return null
        @Suppress("UNCHECKED_CAST")
        val typedKey = key as? SemanticsPropertyKey<Rect> ?: return null
        return node.config.getOrElseNullable(typedKey) { null }
    }

    @Test
    fun chartTabsAndHeaderActionsMeetTouchTargetContract() {
        seedFullLanding()
        goToDiscover()
        val minPx = with(composeRule.density) { 48.dp.toPx() }
        scrollLandingTo(DiscoverV2Tags.MODULE_CHARTS_GLANCE)
        for (source in listOf(ShelfSource.AUDIBLE, ShelfSource.APPLE, ShelfSource.LITRES)) {
            val tag = DiscoverV2Tags.chartsTab(source.key)
            val bounds = composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
            assertTrue("$tag height ${bounds.height} is below $minPx", bounds.height >= minPx)
        }

        for (tag in listOf(
            DiscoverV2Tags.SEE_ALL_GENRE,
            DiscoverV2Tags.SEE_ALL_SERIES,
            DiscoverV2Tags.SEE_ALL_CHARTS_GLANCE,
            DiscoverV2Tags.SEE_ALL_NEW_RELEASES,
            DiscoverV2Tags.SEE_ALL_FOLLOWS,
        )) {
            scrollLandingTo(tag)
            val node = composeRule.onNodeWithTag(tag).fetchSemanticsNode()
            val touchBounds = optionalTouchBounds(node)
            android.util.Log.i(
                "DiscoverV2A11y",
                "$tag visualHeight=${node.boundsInRoot.height} touchHeight=${touchBounds?.height}",
            )
            if (touchBounds != null) {
                assertTrue(
                    "$tag touch height ${touchBounds.height} is below $minPx",
                    touchBounds.height >= minPx,
                )
            }
        }
    }
}
