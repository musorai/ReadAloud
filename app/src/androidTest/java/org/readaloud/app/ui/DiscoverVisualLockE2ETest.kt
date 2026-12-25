package org.readaloud.app.ui

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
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
import org.readaloud.app.data.local.prefs.DiscoveryProfileStore
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoverySourceMode
import org.readaloud.app.domain.model.ExternalChart
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.ListingSeries
import org.readaloud.app.domain.model.PopularRanking
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.SourcePage
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.NotificationPermissionRule
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.ui.screens.discovery.DiscoverV2Tags
import org.readaloud.app.ui.screens.discovery.ShelfSource
import org.readaloud.app.ui.screens.discovery.SourceChartsTags
import org.readaloud.app.ui.screens.search.SearchTags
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
        if (InstrumentationRegistry.getArguments().getString("visualLock") != "1") return

        val fixture = fetchFixtureSeed()
        val releases = seedVisualFixture(fixture)
        runBlocking { profileStore.setChartsEnabled(true) }
        goToDiscover()

        captureModule("M1", DiscoverV2Tags.MODULE_BROWSE_BY, expectedDp = 170f, toleranceDp = 4f)
        captureModule("M3", DiscoverV2Tags.MODULE_INTENT, expectedDp = 131f)

        scrollLandingTo(SourceChartsTags.SHELF)
        composeRule.awaitTag(SourceChartsTags.SHELF_LIST)
        composeRule.awaitTag(SourceChartsTags.cardTag(0))
        captureModule("M4", SourceChartsTags.SHELF, expectedDp = 310.5f, toleranceDp = 4f)
        assertCardHeight(SourceChartsTags.cardTag(0), 228f)
        captureModule("M4-top-audible", SourceChartsTags.SHELF, expectedDp = 310.5f, toleranceDp = 4f)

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
        captureModule("M7", DiscoverV2Tags.MODULE_CHARTS_GLANCE, expectedDp = 560f)
        captureModule("M7-audible", DiscoverV2Tags.MODULE_CHARTS_GLANCE, expectedDp = 560f)
        composeRule.onNodeWithTag(DiscoverV2Tags.chartsTab(ShelfSource.APPLE.key)).performClick()
        composeRule.waitForIdle()
        captureModule("M7-apple", DiscoverV2Tags.MODULE_CHARTS_GLANCE, expectedDp = 560f)
        composeRule.onNodeWithTag(DiscoverV2Tags.chartsTab(ShelfSource.LITRES.key)).performClick()
        composeRule.waitForIdle()
        captureModule("M7-litres", DiscoverV2Tags.MODULE_CHARTS_GLANCE, expectedDp = 560f)

        scrollLandingTo(DiscoverV2Tags.MODULE_NEW_RELEASES)
        waitForAnyReleaseCard(releases)
        captureModule("M9", DiscoverV2Tags.MODULE_NEW_RELEASES, expectedDp = 320f)
        captureModule("M9-all", DiscoverV2Tags.MODULE_NEW_RELEASES, expectedDp = 320f)
        // The dropdown popup has a separate window. Functional tests verify its
        // nodes; the module bitmap deliberately contains only the anchored module.
        assertAnyReleaseCardHeight(releases, 234f)

        selectNewReleaseSource(BookSource.KNIGAVUHE)
        captureModule("M9-knigavuhe", DiscoverV2Tags.MODULE_NEW_RELEASES, expectedDp = 320f)
        selectNewReleaseSource(BookSource.AKNINGA)
        captureModule("M9-akniga", DiscoverV2Tags.MODULE_NEW_RELEASES, expectedDp = 320f)
        selectNewReleaseSource(BookSource.LITRES)
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.discover_v2_no_release_feed))
            .assertExists()
        captureModule("M9-litres", DiscoverV2Tags.MODULE_NEW_RELEASES, expectedDp = 320f)

        writeCaptureIndex()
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
        )

        val audibleBest = externalListings(data.array("audibleBest"), ExternalProviderId.AUDIBLE)
        val audibleTop = externalListings(data.array("audibleTop"), ExternalProviderId.AUDIBLE)
        FakeHolder.scriptedExternalCharts.charts = listOf(
            ExternalChart(
                measure = PopularRanking.Measure.AUDIBLE_BESTSELLERS,
                listings = audibleBest,
                sourcePositions = data.array("audibleBest").mapNotNull { element ->
                    val row = element.jsonObject
                    val id = row.text("id")
                    val position = row.int("feedPos")
                    if (id == null || position == null) null else id to position
                }.toMap(),
            ),
            ExternalChart(
                measure = PopularRanking.Measure.AUDIBLE_TOP_RATED,
                listings = audibleTop,
                sourcePositions = data.array("audibleTop").mapNotNull { element ->
                    val row = element.jsonObject
                    val id = row.text("id")
                    val position = row.int("chartIndex")?.minus(1)
                    if (id == null || position == null) null else id to position
                }.toMap(),
            ),
        )
        val apple = externalListings(data.array("appleChart"), ExternalProviderId.APPLE_BOOKS)
        FakeHolder.scriptedExternalCharts.ratings = { provider, market ->
            if (provider == ExternalProviderId.APPLE_BOOKS) {
                apple.map { it.copy(storefront = market) }
            } else {
                emptyList()
            }
        }
        val litres = data.array("litresFree").mapIndexed { index, element ->
            visualBook(element.jsonObject, BookSource.LITRES, "litres-$index")
        }
        FakeHolder.bookRepository.popularFreeFeedPages = mapOf(0 to SourcePage(books = litres))

        val classics = data.array("categoryMix").mapIndexedNotNull { index, element ->
            val row = element.jsonObject
            if (row.text("source") == "Knigavuhe") {
                visualBook(row, BookSource.KNIGAVUHE, "classic-$index")
            } else {
                null
            }
        }
        FakeHolder.bookRepository.perSourceSearch = mapOf(
            BookSource.AKNINGA to emptyList(),
            BookSource.KNIGAVUHE to classics,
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
        return releases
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
                narrator = row.text("narrator"),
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
                language = if (provider == ExternalProviderId.AUDIBLE) "en" else null,
                series = if (series == null) {
                    emptyList()
                } else {
                    listOf(ListingSeries(id = "series-$id", name = series, position = row.text("position")))
                },
                releaseDate = row.text("release")?.let(LocalDate::parse),
            )
        }

    private fun visualBook(row: JsonObject, source: BookSource, id: String): Book = Book(
        id = id,
        source = source,
        title = checkNotNull(row.text("title")),
        author = checkNotNull(row.text("author")),
        narrator = row.text("narrator"),
        language = if (source == BookSource.LIBRIVOX) "en" else "ru",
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
        settleVisualScreen()
        val node = composeRule.onNodeWithTag(rootTag).fetchSemanticsNode()
        val density = composeRule.density.density
        val actualDp = node.boundsInRoot.height / density
        assertEquals("$name module height", expectedDp, actualDp, toleranceDp)
        assertEquals("$name module width", 390f, node.boundsInRoot.width / density, 1f)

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

    private fun assertCardHeight(tag: String, expectedDp: Float) {
        val bounds = composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
        assertEquals(expectedDp, bounds.height / composeRule.density.density, 1f)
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
private fun JsonObject.double(key: String): Double? = get(key)?.jsonPrimitive?.doubleOrNull
