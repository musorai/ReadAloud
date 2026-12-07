package org.readaloud.app.ui

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ContinueItem
import org.readaloud.app.domain.model.EntityPageKind
import org.readaloud.app.domain.model.EntityRefTarget
import org.readaloud.app.domain.model.Follow
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.domain.model.SeriesPartner
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.ui.screens.detail.BookDetailTags
import org.readaloud.app.ui.screens.home.HomeTags
import org.readaloud.app.ui.screens.search.SearchTags
import org.readaloud.app.ui.screens.series.SeriesDetailTags

/**
 * E2E: cross-provider series (Knigavuhe provider design 4, K3). The follow
 * carries a pre-resolved partner (the resolver's network path is covered by
 * the unit suite on the recorded Химеролог fixtures); these tests prove the
 * merge surfaces in the two places the design names: Continue Your Series
 * plans the next instalment ACROSS sources, and the series page lists both
 * providers with per-row provenance.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class KnigavuheSeriesE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val notificationPermission = androidx.test.rule.GrantPermissionRule.grant(
        android.Manifest.permission.POST_NOTIFICATIONS,
    )

    private val kvBook = Book(
        id = "kvbook",
        source = BookSource.KNIGAVUHE,
        title = "Идеальный мир для Химеролога",
        author = "Олег Сапфир",
        seriesName = "Химеролог",
        seriesId = "khimerolog",
        language = "ru",
    )

    @Before
    fun setup() {
        FakeHolder.reset()
    }

    /** Seeds the follow with the partner already resolved (persisted state). */
    private fun seedFollowWithPartner() {
        FakeHolder.followRepository.follows.value = listOf(
            Follow(
                id = "SERIES:KNIGAVUHE:khimerolog",
                type = FollowEntityType.SERIES,
                source = BookSource.KNIGAVUHE,
                externalId = "khimerolog",
                displayName = "Химеролог",
                followedAt = System.currentTimeMillis(),
                partner = SeriesPartner(
                    source = BookSource.AKNINGA,
                    externalId = "Химеролог",
                    name = "Химеролог",
                    resolvedAt = System.currentTimeMillis(),
                ),
            ),
        )
    }

    /** Own (labelled) + partner (unlabelled, as akniga pages are) listings. */
    private fun seedSeriesBooks(
        ownFinished: Boolean = false,
    ) {
        FakeHolder.entitySearchRepository.seriesBooks = { target ->
            when {
                target.source == BookSource.KNIGAVUHE -> listOf(
                    Book(id = "kv1", source = BookSource.KNIGAVUHE, title = "Книга 1", author = "Сапфир", seriesPosition = "1.", language = "ru"),
                    Book(id = "kv2", source = BookSource.KNIGAVUHE, title = "Книга 2", author = "Сапфир", seriesPosition = "2.", language = "ru"),
                )
                target.source == BookSource.AKNINGA -> listOf(
                    Book(id = "ak1", source = BookSource.AKNINGA, title = "Идеальный мир для Химеролога. Книга 1", author = "Сапфир Олег", language = "ru"),
                )
                else -> emptyList()
            }
        }
        if (ownFinished) {
            FakeHolder.playbackRepository.continueItems.value = listOf(
                ContinueItem(
                    book = Book(id = "kv1", source = BookSource.KNIGAVUHE, title = "Книга 1", author = "Сапфир"),
                    position = PlaybackPosition("kv1", BookSource.KNIGAVUHE, "kv1-ch1", 60_000, System.currentTimeMillis()),
                    chapterIndex = 0, chapterCount = 1, progressFraction = 1f, isFinished = true,
                ),
                ContinueItem(
                    book = Book(id = "kv2", source = BookSource.KNIGAVUHE, title = "Книга 2", author = "Сапфир"),
                    position = PlaybackPosition("kv2", BookSource.KNIGAVUHE, "kv2-ch1", 60_000, System.currentTimeMillis()),
                    chapterIndex = 0, chapterCount = 1, progressFraction = 1f, isFinished = true,
                ),
            )
        }
    }

    @Test
    fun continueYourSeriesPlansAcrossSources() {
        // Design 4: "Continue Your Series should find the next eligible
        // instalment across enabled sources". Both followed-source volumes
        // are finished: the next plan must be the PARTNER's volume.
        // Seed the playback state BEFORE the follow: the lane rebuilds on the
        // follows emission and reads finished items at that moment.
        seedSeriesBooks(ownFinished = true)
        seedFollowWithPartner()

        composeRule.awaitTag("${HomeTags.SHELF_SECTION}.CONTINUE_SERIES")
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${HomeTags.CARD}.CONTINUE_SERIES.AKNINGA.ak1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        // The finished own-source volumes never come back.
        composeRule.onNodeWithTag("${HomeTags.CARD}.CONTINUE_SERIES.KNIGAVUHE.kv1").assertDoesNotExist()
        composeRule.onNodeWithTag("${HomeTags.CARD}.CONTINUE_SERIES.KNIGAVUHE.kv2").assertDoesNotExist()
    }

    @Test
    fun mergedSeriesPageLabelsEveryRow() {
        // Design 4: the series page lists both providers' volumes; each row
        // carries its provider label (never a same-name implied identity).
        seedFollowWithPartner()
        seedSeriesBooks()
        // Knigavuhe is opt-in: the search row requires explicit enablement.
        FakeHolder.settingsRepository.state.value =
            org.readaloud.app.domain.model.AppSettings(
                enabledSources = listOf("KNIGAVUHE"),
            )
        FakeHolder.bookRepository.detailsToReturn = BookDetails(
            book = kvBook,
            chapters = emptyList(),
        )
        FakeHolder.bookRepository.perSourceSearch = mapOf(
            BookSource.KNIGAVUHE to listOf(kvBook),
        )

        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.awaitTag(SearchTags.OPEN)
        composeRule.onNodeWithTag(SearchTags.OPEN).performClick()
        composeRule.awaitTag(SearchTags.FIELD)
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("Химеролог")
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.KNIGAVUHE.kvbook")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("${SearchTags.RESULT_ROW}.KNIGAVUHE.kvbook").performClick()
        composeRule.awaitTag(BookDetailTags.TITLE)
        // The series chip opens the merged series page.
        composeRule.onNodeWithTag(BookDetailTags.SERIES).performClick()
        composeRule.awaitTag(SeriesDetailTags.TITLE)

        // Rows from BOTH providers, with provider labels.
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SeriesDetailTags.BOOK_ROW}.AKNINGA.ak1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("${SeriesDetailTags.BOOK_ROW}.KNIGAVUHE.kv1").assertExists()
        composeRule.onNodeWithTag("${SeriesDetailTags.BOOK_ROW}.KNIGAVUHE.kv2").assertExists()
        // Provider labels render inside the clickable row: merged semantics
        // absorb their tags, so - like the Finished indicator - they are
        // asserted by text. The Knigavuhe label appears on both of its rows.
        composeRule.onNodeWithText("Akniga").assertExists()
        composeRule.onAllNodesWithText("Книга в Ухе")
            .assertCountEquals(2)
    }
}