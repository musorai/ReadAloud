// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.time.ZoneOffset
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.R
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.entity.BookEntity
import org.readaloud.app.data.local.prefs.DiscoveryProfileStore
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.CombinedRatingGroup
import org.readaloud.app.domain.model.DiscoverySourceMode
import org.readaloud.app.domain.model.ExternalChart
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.ListingSeries
import org.readaloud.app.domain.model.PopularRanking
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.RatingsPresentation
import org.readaloud.app.domain.model.SourcePage
import org.readaloud.app.domain.model.SourceRatingGroupUi
import org.readaloud.app.domain.model.UpdateEvent
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.NotificationPermissionRule
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.ui.components.RatingsSection
import org.readaloud.app.ui.screens.discovery.DiscoverV2Tags
import org.readaloud.app.ui.screens.discovery.ShelfSource
import org.readaloud.app.ui.screens.discovery.SourceChartsTags
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.onAllNodesWithText
import org.readaloud.app.data.repository.RatingSnapshotStore
import org.readaloud.app.domain.model.RANK_SNAPSHOT_DEFAULT
import org.readaloud.app.domain.model.SourceRatingEntry
import org.readaloud.app.ui.screens.search.SearchTags
import org.readaloud.app.ui.theme.ReadAloudTheme
import org.readaloud.app.ui.theme.ThemeTestOverrides

@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class DiscoverVisualLockE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val notificationPermission = NotificationPermissionRule()

    @Inject
    lateinit var profileStore: DiscoveryProfileStore

    @Inject
    lateinit var snapshotStore: RatingSnapshotStore

    @Inject
    lateinit var bookDao: BookDao

    private val visualLock: Boolean
        get() = InstrumentationRegistry.getArguments().getString("visualLock") == "1"

    @Before
    fun setup() {
        ThemeTestOverrides.staticDarkTheme = visualLock
        hiltRule.inject()
        FakeHolder.reset()
    }

    @After
    fun tearDown() {
        ThemeTestOverrides.staticDarkTheme = false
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

    @Test
    fun newReleaseDropdownOpensListsSourcesAndFiltersInPlace() {
        goToDiscover()
        scrollLandingTo(DiscoverV2Tags.MODULE_NEW_RELEASES)
        val allSources = composeRule.activity.getString(R.string.discover_filter_sources_all)
        composeRule.onNodeWithTag(DiscoverV2Tags.NEW_RELEASE_SOURCE_PILL)
            .assertTextContains(allSources)
        composeRule.onNodeWithTag(DiscoverV2Tags.NEW_RELEASE_SOURCE_PILL).performClick()
        composeRule.awaitTag(DiscoverV2Tags.NEW_RELEASES_MENU)
        for (key in listOf(
            "all",
            BookSource.LIBRIVOX.name,
            BookSource.AKNINGA.name,
            BookSource.INTERNET_ARCHIVE.name,
        )) {
            composeRule.onNodeWithTag(DiscoverV2Tags.newReleaseOption(key)).assertExists()
        }
        composeRule.onNodeWithTag(DiscoverV2Tags.NEW_RELEASE_MANAGE).assertExists()
        composeRule.onNodeWithTag(DiscoverV2Tags.newReleaseOption(BookSource.LIBRIVOX.name)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(DiscoverV2Tags.NEW_RELEASE_SOURCE_PILL)
            .assertTextContains(composeRule.activity.getString(R.string.search_source_librivox))
    }

    @Test
    fun newReleaseFilterSwitchKeepsPillTopWithinOnePixel() {
        goToDiscover()
        scrollLandingTo(DiscoverV2Tags.MODULE_NEW_RELEASES)
        val initialTop = composeRule.onNodeWithTag(DiscoverV2Tags.NEW_RELEASE_SOURCE_PILL)
            .fetchSemanticsNode().boundsInRoot.top
        composeRule.onNodeWithTag(DiscoverV2Tags.NEW_RELEASE_SOURCE_PILL).performClick()
        composeRule.onNodeWithTag(DiscoverV2Tags.newReleaseOption(BookSource.LIBRIVOX.name)).performClick()
        composeRule.waitForIdle()
        val filteredTop = composeRule.onNodeWithTag(DiscoverV2Tags.NEW_RELEASE_SOURCE_PILL)
            .fetchSemanticsNode().boundsInRoot.top
        assertTrue(abs(filteredTop - initialTop) <= 1.0f)

        composeRule.onNodeWithTag(DiscoverV2Tags.NEW_RELEASE_SOURCE_PILL).performClick()
        composeRule.onNodeWithTag(DiscoverV2Tags.newReleaseOption("all")).performClick()
        composeRule.waitForIdle()
        val restoredTop = composeRule.onNodeWithTag(DiscoverV2Tags.NEW_RELEASE_SOURCE_PILL)
            .fetchSemanticsNode().boundsInRoot.top
        assertTrue(abs(restoredTop - initialTop) <= 1.0f)
    }

    @Test
    fun litresNonFeedSelectionShowsMessageAndIssuesNoNewFeedQueries() {
        FakeHolder.settingsRepository.state.value = AppSettings(
            enabledSources = listOf(BookSource.LITRES.name),
            discoverySourceMode = DiscoverySourceMode.EXPLICIT,
        )
        goToDiscover()
        scrollLandingTo(DiscoverV2Tags.MODULE_NEW_RELEASES)
        val queriesBefore = FakeHolder.bookRepository.searchQueries.size
        val lastQuery = FakeHolder.bookRepository.lastSearchQuery
        composeRule.onNodeWithTag(DiscoverV2Tags.NEW_RELEASE_SOURCE_PILL).performClick()
        composeRule.onNodeWithTag(DiscoverV2Tags.newReleaseOption(BookSource.LITRES.name)).assertExists()
        composeRule.onNodeWithTag(DiscoverV2Tags.newReleaseOption(BookSource.LITRES.name)).performClick()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.discover_v2_no_release_feed))
            .assertExists()
        composeRule.onNodeWithTag(DiscoverV2Tags.NEW_RELEASE_MANAGE_ACTION).assertExists()
        composeRule.onNodeWithTag(DiscoverV2Tags.SEE_ALL_NEW_RELEASES).assertDoesNotExist()
        composeRule.waitForIdle()
        assertEquals(queriesBefore, FakeHolder.bookRepository.searchQueries.size)
        assertEquals(lastQuery, FakeHolder.bookRepository.lastSearchQuery)
    }

    @Test
    fun captureLockedVisualStates() {
        if (!visualLock) return
        visualFailures.clear()
        capturedNames.clear()

        val fixture = fetchFixtureSeed()
        val releases = seedVisualFixture(fixture)
        runBlocking {
            seedExpectedSnapshots(fixture)
            profileStore.setChartsEnabled(true)
        }
        goToDiscover()

        captureModule("M1", DiscoverV2Tags.MODULE_BROWSE_BY, expectedDp = 170f, toleranceDp = 4f)
        captureModule("M2", DiscoverV2Tags.MODULE_GENRE, expectedDp = 308f)
        captureModule("M3", DiscoverV2Tags.MODULE_INTENT, expectedDp = 131f)

        scrollLandingTo(SourceChartsTags.SHELF)
        composeRule.awaitTag(SourceChartsTags.SHELF_LIST)
        composeRule.awaitTag(SourceChartsTags.cardTag(0))
        composeRule.waitUntil(timeoutMillis = 20_000) {
            composeRule.onAllNodesWithText("4.78 (8.2k)").fetchSemanticsNodes().isNotEmpty()
        }
        captureModule("M4", SourceChartsTags.SHELF, expectedDp = 310.5f, toleranceDp = 4f)
        assertCardHeight(SourceChartsTags.cardTag(0), 228f)
        
        composeRule.onNodeWithTag(SourceChartsTags.MEASURE_POPULAR).performScrollTo().performClick()
        composeRule.waitForIdle()
        captureModule(
            "M4-popular-audible",
            SourceChartsTags.SHELF,
            expectedDp = 310.5f,
            toleranceDp = 4f,
        )
        selectShelfSource(ShelfSource.APPLE)
        captureModule(
            "M4-popular-apple",
            SourceChartsTags.SHELF,
            expectedDp = 310.5f,
            toleranceDp = 4f,
        )
        composeRule.onNodeWithTag(SourceChartsTags.MEASURE_TOP_RATED).performScrollTo().performClick()
        composeRule.waitForIdle()
        captureModule("M4-top-apple", SourceChartsTags.SHELF, expectedDp = 310.5f, toleranceDp = 4f)
        selectShelfSource(ShelfSource.LITRES)
        captureModule("M4-top-litres", SourceChartsTags.SHELF, expectedDp = 310.5f, toleranceDp = 4f)
        composeRule.onNodeWithTag(SourceChartsTags.MEASURE_POPULAR).performScrollTo().performClick()
        composeRule.waitForIdle()
        captureModule(
            "M4-popular-litres",
            SourceChartsTags.SHELF,
            expectedDp = 310.5f,
            toleranceDp = 4f,
        )

        captureModule("M5", DiscoverV2Tags.MODULE_MOSAICS, expectedDp = 263f)
        captureModule("M6", DiscoverV2Tags.MODULE_SERIES, expectedDp = 301f)
        captureModule("M7", DiscoverV2Tags.MODULE_CHARTS_GLANCE, expectedDp = 560f)
                composeRule.onNodeWithTag(DiscoverV2Tags.chartsTab(ShelfSource.APPLE.key)).performClick()
        composeRule.waitForIdle()
        captureModule("M7-apple", DiscoverV2Tags.MODULE_CHARTS_GLANCE, expectedDp = 560f)
        composeRule.onNodeWithTag(DiscoverV2Tags.chartsTab(ShelfSource.LITRES.key)).performClick()
        composeRule.waitForIdle()
        captureModule("M7-litres", DiscoverV2Tags.MODULE_CHARTS_GLANCE, expectedDp = 560f)
        captureModule("M8", DiscoverV2Tags.MODULE_PEOPLE, expectedDp = 217f)

        scrollLandingTo(DiscoverV2Tags.MODULE_NEW_RELEASES)
        waitForAnyReleaseCard(releases)
        captureModule("M9", DiscoverV2Tags.MODULE_NEW_RELEASES, expectedDp = 320f)
                // The dropdown popup has a separate window. Functional tests verify its
        // nodes; the module bitmap deliberately contains only the anchored module.
        recordAnyReleaseCardHeight(releases, 234f)

        selectNewReleaseSource(BookSource.KNIGAVUHE)
        captureModule("M9-knigavuhe", DiscoverV2Tags.MODULE_NEW_RELEASES, expectedDp = 320f)
        selectNewReleaseSource(BookSource.AKNINGA)
        captureModule("M9-akniga", DiscoverV2Tags.MODULE_NEW_RELEASES, expectedDp = 320f)
        selectNewReleaseSource(BookSource.LITRES)
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.discover_v2_no_release_feed))
            .assertExists()
        captureModule("M9-litres", DiscoverV2Tags.MODULE_NEW_RELEASES, expectedDp = 320f)
        captureModule("M10", DiscoverV2Tags.MODULE_FOLLOWS, expectedDp = 214f)

        FakeHolder.settingsRepository.state.value = FakeHolder.settingsRepository.state.value.copy(
            discoveryInterestGenreIds = emptyList(),
            discoveryInterestSetupDone = false,
        )
        FakeHolder.updateRepository.events.value = emptyList()
        FakeHolder.followRepository.follows.value = emptyList()
        composeRule.waitForIdle()
        captureModule("M2-cold", DiscoverV2Tags.MODULE_GENRE, expectedDp = 326f)
        captureModule("M10-cold", DiscoverV2Tags.MODULE_FOLLOWS, expectedDp = 82f)

        capturedNames += listOf("dest-5-ratings-card.png", "dest-5-ratings-card-expanded.png")
        writeCaptureIndex()
        captureRatingsCardStates()
        writeCaptureIndex()
        org.junit.Assert.assertTrue("Visual geometry mismatches: $visualFailures", visualFailures.isEmpty())
    }

    private fun fetchFixtureSeed(): JsonObject = runBlocking {
        val body = withContext(Dispatchers.IO) {
            val connection = URL("http://127.0.0.1:8765/fixture-seed.json").openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 5_000
                connection.readTimeout = 10_000
                connection.requestMethod = "GET"
                val response = connection.responseCode
                check(response == 200) { "fixture-seed.json returned HTTP $response" }
                connection.inputStream.bufferedReader().use { it.readText() }
            } finally {
                connection.disconnect()
            }
        }
        check(body.isNotBlank()) { "fixture-seed.json is empty" }
        Json.parseToJsonElement(body).jsonObject
    }

    private fun seedVisualFixture(fixture: JsonObject): List<Book> {
        val data = fixture.getValue("DATA").jsonObject
        val extra = fixture.getValue("EXTRA").jsonObject
        val enabled = listOf(
            BookSource.LIBRIVOX,
            BookSource.AKNINGA,
            BookSource.INTERNET_ARCHIVE,
            BookSource.KNIGAVUHE,
            BookSource.LITRES,
        )
        FakeHolder.settingsRepository.state.value = AppSettings(
            enabledSources = enabled.map { it.name },
            discoverySourceMode = DiscoverySourceMode.EXPLICIT,
            preferredLanguages = emptyList(),
            discoveryInterestGenreIds = listOf("fantasy_scifi"),
            discoveryInterestSetupDone = true,
        )

        val bestRows = data.array("audibleBest").filter { el ->
            val rel = el.jsonObject.text("release")
            rel == null || rel <= "2026-12-24"
        }
        val bestArray = JsonArray(bestRows)
        val topArray = data.array("audibleTop")
        val audibleBest = externalListings(bestArray, ExternalProviderId.AUDIBLE)
        val audibleTop = externalListings(topArray, ExternalProviderId.AUDIBLE)
        val seriesStarters = externalListings(data.array("seriesStarters"), ExternalProviderId.AUDIBLE)
        val travisRows = (1..2).map { index ->
            ExternalListing(
                provider = ExternalProviderId.AUDIBLE,
                storefront = "US",
                listingId = "visual-travis-$index",
                title = "Travis Spotlight $index",
                author = "Travis Spotlight Author $index",
                narrator = "Travis Baldree",
                coverUrl = "http://127.0.0.1:8765/covers/travis-$index.jpg",
                detailUrl = "https://www.audible.com/pd/visual-travis-$index",
                price = null,
                currency = null,
                rating = AttributedRating("Audible", 4.8, 5.0, 100 + index, RatingScope.RECORDING),
                language = "en",
                releaseDate = LocalDate.of(2020, 1, 1),
            )
        }
        val audibleBestWithModules = audibleBest + seriesStarters + travisRows
        FakeHolder.scriptedExternalCharts.charts = listOf(
            ExternalChart(
                measure = PopularRanking.Measure.AUDIBLE_BESTSELLERS,
                listings = audibleBestWithModules,
                sourcePositions = bestRows.mapIndexedNotNull { idx, el ->
                    val id = el.jsonObject.text("id")
                    if (id == null) null else id to idx
                }.toMap(),
            ),
            ExternalChart(
                measure = PopularRanking.Measure.AUDIBLE_TOP_RATED,
                listings = audibleTop,
                sourcePositions = topArray.mapIndexedNotNull { idx, el ->
                    val id = el.jsonObject.text("id")
                    if (id == null) null else id to idx
                }.toMap(),
            ),
        )
        val appleOriginal = externalListings(data.array("appleChart"), ExternalProviderId.APPLE_BOOKS)
        val thirdMatt = appleOriginal.first().copy(
            listingId = "visual-dcc-3",
            title = "Dungeon Crawler Carl 3",
            narrator = "Visual Extra Narrator",
            coverUrl = "http://127.0.0.1:8765/covers/dcc-3.jpg",
            detailUrl = "https://books.apple.com/us/audiobook/id1553350213",
            rating = AttributedRating("Apple Books", 4.0, 5.0, 100, RatingScope.RECORDING),
        )
        val apple = appleOriginal + thirdMatt
        FakeHolder.scriptedExternalCharts.ratings = { provider, market ->
            if (provider == ExternalProviderId.APPLE_BOOKS) {
                apple.map { it.copy(storefront = market) }
            } else {
                emptyList()
            }
        }
        val litres = data.array("litresFree").mapIndexed { index, element ->
            visualBook(element.jsonObject, BookSource.LITRES, "litres-$index").copy(
                genres = listOf("Science Fiction & Fantasy"),
            )
        }
        FakeHolder.bookRepository.popularFreeFeedPages = mapOf(0 to SourcePage(books = litres))

        val classicCoverPaths = listOf(
            "assets/thumbs/librivox-1.jpg",
            "assets/thumbs/librivox-3.jpg",
            "assets/thumbs/lv-sf-1.jpg",
            "assets/thumbs/lv-sf-4.jpg",
        )
        val classics = classicCoverPaths.mapIndexed { index, rel ->
            Book(
                id = "classic-$index",
                source = BookSource.KNIGAVUHE,
                title = "Classics cover $index",
                author = "Classics author $index",
                language = "ru",
                coverUrl = "http://127.0.0.1:8765/$rel",
            )
        }
        val genreBooks = extra.array("sfRail").mapIndexed { index, element ->
            val row = element.jsonObject
            val source = visualSource(row.text("source"))
            visualBook(row, source, row.text("ratingKey") ?: "genre-$index").copy(
                durationMs = visualDurationMs(row.text("dur")),
            )
        }
        FakeHolder.bookRepository.perSourceSearch = mapOf(
            BookSource.LIBRIVOX to genreBooks.filter { it.source == BookSource.LIBRIVOX },
            BookSource.AKNINGA to emptyList(),
            BookSource.KNIGAVUHE to classics + genreBooks.filter { it.source == BookSource.KNIGAVUHE },
        )

        val releases = extra.array("newReleases").mapIndexed { index, element ->
            val row = element.jsonObject
            val source = when (row.text("source")) {
                "Knigavuhe" -> BookSource.KNIGAVUHE
                "Internet Archive" -> BookSource.INTERNET_ARCHIVE
                "LibriVox" -> BookSource.LIBRIVOX
                else -> error("Unknown new-release fixture source: ${row.text("source")}")
            }
            visualBook(row, source, row.text("ratingKey") ?: "nr-$index")
        }
        val grouped = releases.groupBy { it.source }
        FakeHolder.bookRepository.perSourceBrowse = enabled.associateWith { source -> grouped[source].orEmpty() }

        val followRows = extra.array("followRows").mapIndexed { index, element ->
            val row = element.jsonObject
            val source = visualSource(row.text("source"))
            val bookId = "visual-follow-$index"
            Triple(row, source, bookId)
        }
        runBlocking {
            followRows.forEach { (row, source, bookId) ->
                bookDao.insertOrIgnore(
                    BookEntity(
                        id = bookId,
                        source = source.name,
                        title = checkNotNull(row.text("title")),
                        author = checkNotNull(row.text("author")),
                        genre = null,
                        description = null,
                        coverUrl = "http://127.0.0.1:8765/${row.text("cover")?.removePrefix("/")}",
                        durationMs = null,
                        workKey = null,
                    ),
                )
            }
        }
        FakeHolder.updateRepository.events.value = followRows.map { (row, source, bookId) ->
            UpdateEvent(
                id = "${source.name}:$bookId:AUTHOR",
                bookSource = source,
                bookId = bookId,
                title = checkNotNull(row.text("title")),
                author = row.text("author"),
                reasonType = FollowEntityType.AUTHOR,
                reasonLabel = checkNotNull(row.text("chip")),
                createdAt = checkNotNull(row.long("createdAt")),
                seen = false,
                dismissed = false,
            )
        }
        return releases
    }

    private fun hasCyrillic(text: String): Boolean = text.any { it in 'А'..'я' || it == 'Ё' || it == 'ё' }

    private suspend fun seedExpectedSnapshots(fixture: JsonObject) {
        val ex = fixture.getValue("expectedReferenceStates").jsonObject
        val rowArrays = mutableListOf<JsonArray>()
        ex.getValue("m4").jsonObject.values.forEach { v ->
            rowArrays.add(v.jsonObject.getValue("rows").jsonArray)
        }
        ex.getValue("m7").jsonObject.values.forEach { v -> rowArrays.add(v.jsonArray) }
        rowArrays.add(ex.getValue("m9").jsonArray)
        ex.getValue("m2")?.let { rowArrays.add(it.jsonArray) }

        val seen = linkedSetOf<String>()
        val entries = mutableListOf<SourceRatingEntry>()
        var idx = 0
        for (arr in rowArrays) {
            for (el in arr) {
                val row = el.jsonObject
                val item = row.getValue("item").jsonObject
                val expected = row["expected"]?.let { it as? JsonObject } ?: continue
                val title = checkNotNull(item.text("title"))
                val author = item.text("author")
                val language = if (hasCyrillic(title)) "ru" else "en"
                val narrator = item.text("narrator") ?: "Fixture Narrator"
                val contribs = expected.getValue("contributors").jsonArray
                for (cel in contribs) {
                    val c = cel.jsonObject
                    val pid = checkNotNull(c.text("providerId"))
                    val sf = checkNotNull(c.text("storefront"))
                    val dedupeKey = "$title|$pid|$sf"
                    if (!seen.add(dedupeKey)) continue
                    val score = checkNotNull(c.double("score"))
                    val votes = c.int("voteCount")
                    val scope = if (c.text("scope") == "WORK") RatingScope.WORK else RatingScope.RECORDING
                    val label = c.text("label") ?: pid
                    val bookSource = when (pid) {
                        BookSource.LITRES.name -> BookSource.LITRES
                        BookSource.KNIGAVUHE.name -> BookSource.KNIGAVUHE
                        else -> null
                    }
                    idx++
                    entries.add(
                        SourceRatingEntry(
                            providerId = pid,
                            storefront = sf,
                            label = label,
                            rating = org.readaloud.app.domain.model.AttributedRating(
                                provider = label,
                                score = score,
                                scale = 5.0,
                                voteCount = votes,
                                scope = scope,
                            ),
                            title = title,
                            author = author,
                            language = language,
                            source = bookSource,
                            workKey = null,
                            detailUrl = null,
                            narrator = narrator,
                            listingId = "vsnap-$idx-$pid",
                            observedAtEpochMs = System.currentTimeMillis(),
                            rankFreshness = RANK_SNAPSHOT_DEFAULT,
                        ),
                    )
                }
            }
        }
        snapshotStore.save(entries)
    }

    private fun externalListings(rows: JsonArray, provider: ExternalProviderId): List<ExternalListing> =
        rows.map { element ->
            val row = element.jsonObject
            val id = checkNotNull(row.text("id"))
            val series = row.text("series")
            ExternalListing(
                provider = provider,
                storefront = "US",
                listingId = id,
                title = checkNotNull(row.text("title")),
                author = row.text("author"),
                narrator = row.text("narrator") ?: "Fixture Narrator",
                coverUrl = visualCover(row),
                detailUrl = if (provider == ExternalProviderId.AUDIBLE) {
                    "https://www.audible.com/pd/$id"
                } else {
                    "https://books.apple.com/us/audiobook/id$id"
                },
                price = null,
                currency = null,
                rating = row.double("rating")?.let { score ->
                    AttributedRating(
                        provider = provider.displayName,
                        score = score,
                        scale = 5.0,
                        voteCount = row.int("votes"),
                        scope = RatingScope.RECORDING,
                    )
                },
                language = if (hasCyrillic(row.text("title").orEmpty())) "ru" else "en",
                series = if (series == null) {
                    emptyList()
                } else {
                    listOf(ListingSeries(id = "series-$id", name = series, position = row.text("position")))
                },
                releaseDate = row.text("release")?.let(LocalDate::parse),
                genres = listOf("Science Fiction & Fantasy"),
            )
        }

    private fun visualSource(label: String?): BookSource = when (label) {
        "LibriVox" -> BookSource.LIBRIVOX
        "Akniga" -> BookSource.AKNINGA
        "Knigavuhe" -> BookSource.KNIGAVUHE
        "Internet Archive" -> BookSource.INTERNET_ARCHIVE
        "Litres" -> BookSource.LITRES
        else -> error("Unknown visual fixture source: $label")
    }

    private fun visualDurationMs(value: String?): Long? {
        if (value == null) return null
        val hours = Regex("(\\d+)h").find(value)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val minutes = Regex("(\\d+)m").find(value)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        return (hours * 60L + minutes) * 60_000L
    }

    private fun visualBook(row: JsonObject, source: BookSource, id: String): Book = Book(
        id = id,
        source = source,
        title = checkNotNull(row.text("title")),
        author = checkNotNull(row.text("author")),
        narrator = row.text("narrator"),
        language = if (hasCyrillic(row.text("title").orEmpty())) "ru" else "en",
        coverUrl = visualCover(row),
        rating = row.double("rating"),
        ratingCount = row.int("votes"),
        addedAt = when (source) {
            BookSource.INTERNET_ARCHIVE -> LocalDate.of(2026, 12, 21)
                .atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
            BookSource.KNIGAVUHE -> LocalDate.of(2026, 12, 22)
                .atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
            else -> null
        },
        url = when (source) {
            BookSource.KNIGAVUHE -> "https://knigavuhe.org/book/$id"
            BookSource.LITRES -> "https://www.litres.ru/book/$id"
            BookSource.AKNINGA -> "https://akniga.org/book/$id"
            BookSource.INTERNET_ARCHIVE -> "https://archive.org/details/$id"
            else -> null
        },
    )

    private fun visualCover(row: JsonObject): String {
        val relative = checkNotNull(row.text("localCover")).removePrefix("/")
        return "http://127.0.0.1:8765/$relative"
    }

    private fun selectShelfSource(source: ShelfSource) {
        composeRule.onNodeWithTag(SourceChartsTags.SOURCE_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(SourceChartsTags.sourceOption(source)).performClick()
        composeRule.waitForIdle()
        settleVisualScreen()
    }

    private fun selectNewReleaseSource(source: BookSource) {
        composeRule.onNodeWithTag(DiscoverV2Tags.NEW_RELEASE_SOURCE_PILL).performClick()
        composeRule.onNodeWithTag(DiscoverV2Tags.newReleaseOption(source.name)).performClick()
        composeRule.waitForIdle()
        settleVisualScreen()
    }

    private fun dest5RatingEntry(
        providerId: String,
        storefront: String,
        label: String,
        score: Double,
        votes: Int,
        listingId: String,
        detailUrl: String,
    ) = org.readaloud.app.domain.model.SourceRatingEntry(
        providerId = providerId,
        storefront = storefront,
        label = label,
        rating = AttributedRating(label, score, 5.0, votes, RatingScope.RECORDING),
        title = "The Primal Hunter 16: A LitRPG Adventure",
        author = "Zogarth",
        language = if (providerId == BookSource.LITRES.name) "ru" else "en",
        source = if (providerId == BookSource.LITRES.name) BookSource.LITRES else null,
        detailUrl = detailUrl,
        narrator = "Travis Baldree",
        listingId = listingId,
    )

    private fun dest5Presentation(): RatingsPresentation {
        val rows = listOf(
            dest5RatingEntry(
                providerId = ExternalProviderId.AUDIBLE.name,
                storefront = "US",
                label = "Audible US",
                score = 4.9,
                votes = 1368,
                listingId = "B000000001",
                detailUrl = "https://www.audible.com/pd/B000000001",
            ),
            dest5RatingEntry(
                providerId = ExternalProviderId.APPLE_BOOKS.name,
                storefront = "US",
                label = "Apple Books US",
                score = 4.8,
                votes = 4800,
                listingId = "1553350212",
                detailUrl = "https://books.apple.com/us/audiobook/id1553350212",
            ),
            dest5RatingEntry(
                providerId = BookSource.LITRES.name,
                storefront = "RU",
                label = "Литрес",
                score = 4.65,
                votes = 2000,
                listingId = "visual-primal-hunter",
                detailUrl = "https://www.litres.ru/book/visual-primal-hunter/",
            ),
        )
        val rawMean = (4.9 * 1368 + 4.8 * 4800 + 4.65 * 2000) / 8168.0
        return RatingsPresentation(
            recording = SourceRatingGroupUi(
                rows = rows,
                combined = CombinedRatingGroup(
                    scope = RatingScope.RECORDING,
                    score = 4.78,
                    rawMean = rawMean,
                    votes = 8168,
                    mode = CombinedRatingGroup.Mode.WEIGHTED,
                    contributors = rows,
                    weightedSourceCount = 3,
                ),
            ),
            work = null,
        )
    }

    private fun captureRatingsCardStates() {
        setIsolatedComposeContent {
            ReadAloudTheme(darkTheme = true, dynamicColor = false) {
                Box(Modifier.width(390.dp).background(MaterialTheme.colorScheme.background)) {
                    RatingsSection(
                        presentation = dest5Presentation(),
                        onOpenUrl = {},
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
            }
        }
        settleVisualScreen()
        captureRatingsCard("dest-5-ratings-card")
        composeRule.onNodeWithTag(DiscoverV2Tags.RATINGS_HOW).performClick()
        composeRule.awaitTag(DiscoverV2Tags.RATINGS_HOW_BOX)
        settleVisualScreen()
        captureRatingsCard("dest-5-ratings-card-expanded")
    }

    private fun setIsolatedComposeContent(content: @androidx.compose.runtime.Composable () -> Unit) {
        val composeView = findComposeView(composeRule.activity.window.decorView)
            ?: error("ComposeView not found on MainActivity")
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            composeView.setContent { content() }
        }
        composeRule.waitForIdle()
        Thread.sleep(400)
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        composeRule.waitForIdle()
    }

    private fun findComposeView(
        view: android.view.View?,
    ): androidx.compose.ui.platform.ComposeView? {
        if (view == null) return null
        if (view is androidx.compose.ui.platform.ComposeView) return view
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) {
                val found = findComposeView(view.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    private fun captureRatingsCard(name: String) {
        val node = composeRule.onNodeWithTag(DiscoverV2Tags.RATINGS_CARD).fetchSemanticsNode()
        val actualDp = node.boundsInRoot.height / composeRule.density.density
        android.util.Log.i("DiscoverVisualLock", "$name card height ${actualDp}dp")
        val bitmap = composeRule.onNodeWithTag(DiscoverV2Tags.RATINGS_CARD)
            .captureToImage().asAndroidBitmap()
        if (bitmap.width != 1074) {
            visualFailures.add("$name width expected 1074px actual ${bitmap.width}px")
        }
        savePng("visual-lock", "$name.png", bitmap)
    }

    @Test
    fun captureEvidenceScreenshots() {
        if (!visualLock) return
        val screenshotDirectory = File(
            InstrumentationRegistry.getInstrumentation().targetContext.filesDir,
            "visual-screenshots",
        ).apply { mkdirs() }
        screenshotDirectory.listFiles()?.filter { it.extension == "png" }?.forEach { it.delete() }

        val fixture = fetchFixtureSeed()
        seedVisualFixture(fixture)
        runBlocking {
            seedExpectedSnapshots(fixture)
            profileStore.setChartsEnabled(true)
        }
        goToDiscover()
        composeRule.waitUntil(timeoutMillis = 20_000) {
            composeRule.onAllNodesWithTag(DiscoverV2Tags.MODULE_INTENT).fetchSemanticsNodes().isNotEmpty()
        }
        settleVisualScreen()
        captureRootScreenshot("landing-dark-top.png")

        scrollLandingTo(DiscoverV2Tags.MODULE_CHARTS_GLANCE)
        settleVisualScreen()
        captureRootScreenshot("landing-dark-middle.png")
        composeRule.onNodeWithTag(DiscoverV2Tags.chartsTab(ShelfSource.APPLE.key)).performClick()
        settleVisualScreen()
        captureRootScreenshot("m7-apple-tab.png")
        scrollLandingTo(DiscoverV2Tags.MODULE_FOLLOWS)
        settleVisualScreen()
        captureRootScreenshot("landing-dark-bottom.png")

        scrollLandingTo(DiscoverV2Tags.SEE_ALL_SERIES)
        composeRule.onNodeWithTag(DiscoverV2Tags.SEE_ALL_SERIES).performClick()
        composeRule.awaitTag(DiscoverV2Tags.COLLECTION_ROOT)
        settleVisualScreen()
        captureRootScreenshot("collection-page.png")
        composeRule.onNodeWithTag("nav.back").performClick()
        composeRule.awaitTag(SearchTags.LANDING)

        scrollLandingTo(DiscoverV2Tags.SEE_ALL_GENRE)
        composeRule.onNodeWithTag(DiscoverV2Tags.SEE_ALL_GENRE).performClick()
        composeRule.awaitTag(SearchTags.FILTER_SOURCES)
        settleVisualScreen()
        captureRootScreenshot("results-see-all.png")
        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.awaitTag(SearchTags.LANDING)

        try {
            ThemeTestOverrides.staticDarkTheme = false
            setDeviceNightMode(dark = false)
            composeRule.awaitTag(SearchTags.LANDING)
            settleVisualScreen()
            captureRootScreenshot("landing-light.png")
        } finally {
            setDeviceNightMode(dark = true)
            ThemeTestOverrides.staticDarkTheme = true
            composeRule.waitForIdle()
        }

        // Isolated detail-like evidence view: the locked card plus its recording title.
        setIsolatedComposeContent {
            ReadAloudTheme(darkTheme = true, dynamicColor = false) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text(
                            text = "The Primal Hunter 16: A LitRPG Adventure",
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        RatingsSection(
                            presentation = dest5Presentation(),
                            onOpenUrl = {},
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        )
                    }
                }
            }
        }
        settleVisualScreen()
        captureRootScreenshot("multi-rating-detail.png")

        // Russian locale screenshot from real app composition via per-app locale (API 35 disposable AVD).
        try {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .executeShellCommand("cmd locale set-app-locales org.readaloud.app.debug --locales ru").close()
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            composeRule.activityRule.scenario.recreate()
            Thread.sleep(1500)
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            composeRule.waitForIdle()
            org.junit.Assert.assertEquals("Каталог", composeRule.activity.getString(R.string.discover_v2_directory))
            goToDiscover()
            composeRule.onNodeWithTag(DiscoverV2Tags.LIST).performScrollToNode(
                androidx.compose.ui.test.hasTestTag(DiscoverV2Tags.MODULE_NEW_RELEASES),
            )
            composeRule.waitUntil(timeoutMillis = 15_000) {
                composeRule.onAllNodesWithText("Все источники").fetchSemanticsNodes().isNotEmpty()
            }
            settleVisualScreen()
            composeRule.onAllNodesWithText("All sources").assertCountEquals(0)
            captureRootScreenshot("russian-locale.png")
        } finally {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .executeShellCommand("cmd locale set-app-locales org.readaloud.app.debug --locales ''").close()
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        }
    }

    private fun setDeviceNightMode(dark: Boolean) {
        val mode = if (dark) "yes" else "no"
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("cmd uimode night $mode").close()
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        composeRule.waitForIdle()
        Thread.sleep(750)
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    }

    private fun captureRootScreenshot(name: String) {
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        savePng("visual-screenshots", name, bitmap)
    }

    private fun savePng(directoryName: String, name: String, bitmap: Bitmap) {
        val directory = File(
            InstrumentationRegistry.getInstrumentation().targetContext.filesDir,
            directoryName,
        ).apply { mkdirs() }
        File(directory, name).outputStream().use { output ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
        }
    }

    private fun captureModule(
        name: String,
        rootTag: String,
        expectedDp: Float,
        toleranceDp: Float = 2f,
    ) {
        scrollLandingTo(rootTag)
        composeRule.waitUntil(timeoutMillis = 15_000) {
            composeRule.onAllNodesWithTag(rootTag).fetchSemanticsNodes().isNotEmpty()
        }
        if (rootTag == SourceChartsTags.SHELF) {
            composeRule.waitUntil(timeoutMillis = 10_000) {
                composeRule.onAllNodesWithTag(SourceChartsTags.SHELF_LIST, useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag(SourceChartsTags.SHELF_LIST, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.ScrollToIndex) { action -> action(0) }
        }
        settleVisualScreen()
        val node = composeRule.onNodeWithTag(rootTag).fetchSemanticsNode()
        val density = composeRule.density.density
        val actualDp = node.boundsInRoot.height / density
        val actualWidthDp = node.boundsInRoot.width / density
        if (kotlin.math.abs(actualDp - expectedDp) > toleranceDp) {
            visualFailures.add("$name height expected $expectedDp actual $actualDp")
        }
        if (kotlin.math.abs(actualWidthDp - 390f) > 1f) {
            visualFailures.add("$name width expected 390 actual $actualWidthDp")
        }

        val root = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val bounds = node.boundsInRoot
        val left = bounds.left.roundToInt().coerceIn(0, root.width - 1)
        val top = bounds.top.roundToInt().coerceIn(0, root.height - 1)
        val right = bounds.right.roundToInt().coerceIn(left + 1, root.width)
        val bottom = bounds.bottom.roundToInt().coerceIn(top + 1, root.height)
        val cropped = Bitmap.createBitmap(root, left, top, right - left, bottom - top)
        val directory = File(
            InstrumentationRegistry.getInstrumentation().targetContext.filesDir,
            "visual-lock",
        ).apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { output ->
            check(cropped.compress(Bitmap.CompressFormat.PNG, 100, output))
        }
        capturedNames += "$name.png"
    }

    private fun settleVisualScreen() {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        composeRule.waitForIdle()
        Thread.sleep(500)
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    }

    private val visualFailures = mutableListOf<String>()

    private fun assertCardHeight(tag: String, expectedDp: Float) {
        val bounds = composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
        val actual = bounds.height / composeRule.density.density
        if (kotlin.math.abs(actual - expectedDp) > 1f) {
            visualFailures.add("card $tag height expected $expectedDp actual $actual")
        }
    }

    private fun recordAnyReleaseCardHeight(releases: List<Book>, expectedDp: Float) {
        for (book in releases) {
            val nodes = composeRule.onAllNodesWithTag(
                DiscoverV2Tags.cardTag("newReleases", "${book.source.name}:${book.id}"),
            ).fetchSemanticsNodes()
            if (nodes.isNotEmpty()) {
                val actual = nodes.first().boundsInRoot.height / composeRule.density.density
                if (kotlin.math.abs(actual - expectedDp) > 1f) {
                    visualFailures.add("M9 release card height expected $expectedDp actual $actual")
                }
                return
            }
        }
        visualFailures.add("M9 release card missing for height check")
    }

    private fun waitForAnyReleaseCard(releases: List<Book>) {
        composeRule.waitUntil(timeoutMillis = 15_000) {
            releases.any { book ->
                composeRule.onAllNodesWithTag(
                    DiscoverV2Tags.cardTag("newReleases", "${book.source.name}:${book.id}"),
                ).fetchSemanticsNodes().isNotEmpty()
            }
        }
    }

    private fun assertAnyReleaseCardHeight(releases: List<Book>, expectedDp: Float) {
        val tag = releases.first { book ->
            composeRule.onAllNodesWithTag(
                DiscoverV2Tags.cardTag("newReleases", "${book.source.name}:${book.id}"),
            ).fetchSemanticsNodes().isNotEmpty()
        }.let { book -> DiscoverV2Tags.cardTag("newReleases", "${book.source.name}:${book.id}") }
        assertCardHeight(tag, expectedDp)
    }

    private fun writeCaptureIndex() {
        val directory = File(
            InstrumentationRegistry.getInstrumentation().targetContext.filesDir,
            "visual-lock",
        ).apply { mkdirs() }
        FileOutputStream(File(directory, "capture-index.txt")).bufferedWriter().use { writer ->
            capturedNames.distinct().sorted().forEach { name ->
                writer.write(name)
                writer.newLine()
            }
        }
    }

    private val capturedNames = mutableListOf<String>()
}

private fun JsonObject.array(key: String): JsonArray = getValue(key).jsonArray
private fun JsonObject.text(key: String): String? = get(key)?.jsonPrimitive?.contentOrNull
private fun JsonObject.int(key: String): Int? = get(key)?.jsonPrimitive?.intOrNull
private fun JsonObject.long(key: String): Long? = get(key)?.jsonPrimitive?.longOrNull
private fun JsonObject.double(key: String): Double? = get(key)?.jsonPrimitive?.doubleOrNull
