// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performScrollToNode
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
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.data.imports.LibraryAudioOption
import org.readaloud.app.data.imports.LibraryFileFormat
import org.readaloud.app.data.imports.LibraryFiles
import org.readaloud.app.data.imports.LibraryHoldingKey
import org.readaloud.app.data.imports.LibraryImportRepository
import org.readaloud.app.data.imports.LibraryImportResult
import org.readaloud.app.data.imports.libraryPersonalOrigin
import org.readaloud.app.domain.model.AppSettings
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
import org.readaloud.app.testing.NotificationPermissionRule
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.testing.scrollToHomeShelf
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

    // F8.5 review round: the reset runs BEFORE the activity launches (order
    // 1 vs 2), so the fresh HomeViewModel fetches THIS test's state instead
    // of the previous test's (a same-identity seed would otherwise be
    // deduped by the follows StateFlow and planned from a stale cache).
    @get:Rule(order = 1)
    val reset = org.readaloud.app.testing.FakeHolderResetRule()

    @get:Rule(order = 2)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val notificationPermission = NotificationPermissionRule()

    private val kvBook = Book(
        id = "kvbook",
        source = BookSource.KNIGAVUHE,
        title = "Идеальный мир для Химеролога",
        author = "Олег Сапфир",
        seriesName = "Химеролог",
        seriesId = "khimerolog",
        language = "ru",
    )

    @Inject lateinit var imports: LibraryImportRepository

    @Before
    fun setup() {
        hiltRule.inject()
    }

    /** Seeds the follow with the partner already resolved (persisted state). */
    private fun seedFollowWithPartner(): List<Follow> {
        val follows = listOf(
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
        FakeHolder.followRepository.follows.value = follows
        return follows
    }

    /** Own (labelled) + partner listings; the partner is unlabelled, as real
     *  akniga pages are, unless [partnerLabelled] models a labelled cycle. */
    private fun seedSeriesBooks(
        ownFinished: Boolean = false,
        partnerLabelled: Boolean = false,
    ) {
        FakeHolder.entitySearchRepository.seriesBooks = { target ->
            when {
                target.source == BookSource.KNIGAVUHE -> listOf(
                    Book(id = "kv1", source = BookSource.KNIGAVUHE, title = "Книга 1", author = "Сапфир", seriesPosition = "1.", language = "ru", workKey = "series-work-one"),
                    Book(id = "kv2", source = BookSource.KNIGAVUHE, title = "Книга 2", author = "Сапфир", seriesPosition = "2.", language = "ru"),
                )
                target.source == BookSource.AKNINGA -> listOfNotNull(
                    if (partnerLabelled) Book(
                        id = "alternate-one", source = BookSource.AKNINGA, title = "Книга 1",
                        author = "Сапфир Олег", seriesPosition = "1", workKey = "series-work-one",
                    ) else null,
                    Book(
                        id = "ak1",
                        source = BookSource.AKNINGA,
                        title = "Идеальный мир для Химеролога. Книга 1",
                        author = "Сапфир Олег",
                        seriesPosition = if (partnerLabelled) "3." else null,
                        language = "ru",
                    ),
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
        // The same verified work appears at position 1 on both providers.
        // With volumes 1 and 2 finished, only the partner carries volume 3.
        seedSeriesBooks(ownFinished = true, partnerLabelled = true)
        seedFollowWithPartner()

        // The reset rule (order 1) now reseeds BEFORE the activity launches,
        // so the lane loads this test's state deterministically - the batch
        // timeout bumps are reverted (e6753c8).
        composeRule.scrollToHomeShelf("CONTINUE_SERIES")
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
    fun anUnlabelledPartnerIsNotGuessedAsTheNext() {
        // K3.5: akniga pages are unlabelled, so the merge is provider-grouped
        // and the partner's order is ambiguous against the own one. With the
        // own volumes exhausted the lane offers no guess at all - the series
        // page is where the provider-grouped listing is picked explicitly.
        // A SECOND followed series (ABS, unambiguous) anchors the wait on a
        // POSITIVE signal first: the lane is planned, its rows rendered -
        // then the absence is meaningful, not just a slow start.
        seedSeriesBooks(ownFinished = true, partnerLabelled = false)
        FakeHolder.entitySearchRepository.seriesBooks = { target ->
            when {
                target.source == BookSource.KNIGAVUHE -> listOf(
                    Book(id = "kv1", source = BookSource.KNIGAVUHE, title = "Книга 1", author = "Сапфир", seriesPosition = "1.", language = "ru"),
                    Book(id = "kv2", source = BookSource.KNIGAVUHE, title = "Книга 2", author = "Сапфир", seriesPosition = "2.", language = "ru"),
                )
                target.source == BookSource.AKNINGA -> listOf(
                    Book(id = "ak1", source = BookSource.AKNINGA, title = "Идеальный мир для Химеролога. Книга 1", author = "Сапфир Олег", language = "ru"),
                )
                target.source == BookSource.ABS_SERVER -> listOf(
                    Book(id = "abs1", source = BookSource.ABS_SERVER, title = "Abs Cycle 1", author = "Author", seriesPosition = "1."),
                )
                else -> emptyList()
            }
        }
        FakeHolder.followRepository.follows.value = listOf(
            seedFollowWithPartner().first(),
            Follow(
                id = "SERIES:ABS_SERVER:abs1",
                type = FollowEntityType.SERIES,
                source = BookSource.ABS_SERVER,
                externalId = "abs1",
                displayName = "Abs Cycle",
                followedAt = System.currentTimeMillis(),
            ),
        )

        composeRule.awaitTag("nav.home", timeoutMs = 8000)
        // The positive signal: the unambiguous series' card is rendered.
        composeRule.scrollToHomeShelf("CONTINUE_SERIES", timeoutMs = 12000)
        composeRule.awaitTag("${HomeTags.CARD}.CONTINUE_SERIES.ABS_SERVER.abs1", timeoutMs = 12000)
        // Then the absence: the ambiguous partner is never guessed.
        composeRule.onNodeWithTag("${HomeTags.CARD}.CONTINUE_SERIES.AKNINGA.ak1").assertDoesNotExist()
        composeRule.onNodeWithTag("${HomeTags.CARD}.CONTINUE_SERIES.KNIGAVUHE.kv1").assertDoesNotExist()
        composeRule.onNodeWithTag("${HomeTags.CARD}.CONTINUE_SERIES.KNIGAVUHE.kv2").assertDoesNotExist()
    }

    @Test
    fun mergedSeriesPageLabelsEveryRow() {
        // Design 4: the series page lists both providers' volumes; each row
        // carries its provider label (never a same-name implied identity).
        seedFollowWithPartner()
        seedSeriesBooks()
        // The search needs Knigavuhe explicitly enabled (opt-in); the partner
        // merge needs akniga enabled too (F8.5: a disabled partner's source
        // withholds the partner's rows - anEnabledPartnerMerges covers that).
        FakeHolder.settingsRepository.state.value =
            org.readaloud.app.domain.model.AppSettings(
                enabledSources = listOf("KNIGAVUHE", "AKNINGA"),
            )
        openSeriesFromSearch(kvBook)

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

    @Test
    fun aConfirmedWorkCanJoinThePersonalListingAndShowAnImportedOnlyVolume() {
        val settings = AppSettings(
            enabledSources = listOf("KNIGAVUHE", "ABS_SERVER"), absUrl = "http://127.0.0.1:1/",
            absUsername = "test-user", absLibraryId = "mine",
        )
        val one = kvBook.copy(seriesPosition = "1", workKey = "cycle-one")
        val three = one.copy(id = "kv-three", title = "Third volume", seriesPosition = "3", workKey = "cycle-three")
        val absOne = one.copy(id = "abs-one", source = BookSource.ABS_SERVER, seriesId = "personal-cycle", workKey = null)
        val absTwo = absOne.copy(id = "abs-two", title = "Second volume", seriesPosition = "2")
        FakeHolder.entitySearchRepository.seriesBooks = { target ->
            when (target.source) {
                BookSource.KNIGAVUHE -> listOf(one, three)
                BookSource.ABS_SERVER -> listOf(absOne, absTwo)
                else -> emptyList()
            }
        }
        FakeHolder.settingsRepository.state.value = settings
        val file = runBlocking { LibraryFiles.parse((
            "title,author,id,library,series,series_position\n" +
                "First volume,Олег Сапфир,one,Cycle comparison,Химеролог,1\n" +
                "Third volume,Олег Сапфир,three,Cycle comparison,Химеролог,3\n" +
                "Imported fourth volume,Олег Сапфир,four,Cycle comparison,Химеролог,4"
        ).byteInputStream()) }
        fun holding(id: String) = LibraryHoldingKey(LibraryFileFormat.CSV, "Cycle comparison", "id:$id")
        val batch = runBlocking {
            val preview = imports.preview(file, file.defaultMapping)
            val saved = imports.commit(file, file.defaultMapping, preview) as LibraryImportResult.Saved
            imports.setLinkedRecording(holding("one"), LibraryAudioOption(
                absOne.id, absOne.source, absOne.title, null, one.workKey, "personal-cycle", "Химеролог",
                libraryPersonalOrigin(settings),
            ))
            imports.setLinkedRecording(holding("three"), LibraryAudioOption(
                three.id, three.source, three.title, null, three.workKey, three.seriesId, three.seriesName,
            ))
            saved.batchId
        }
        try {
            openSeriesFromSearch(one)
            val personalRow = "${SeriesDetailTags.BOOK_ROW}.ABS_SERVER.abs-two"
            composeRule.onNodeWithTag(personalRow).assertDoesNotExist()
            composeRule.onNodeWithText("Compare with Audiobookshelf: Химеролог").performClick()
            composeRule.awaitTag(personalRow)
            composeRule.onNodeWithTag("${SeriesDetailTags.BOOK_ROW}.ABS_SERVER.abs-one").assertDoesNotExist()
            composeRule.onNodeWithTag("${SeriesDetailTags.FIND_BOOK}.2").assertDoesNotExist()

            val imported = "seriesDetail.import.${holding("four").routeId}"
            composeRule.onNodeWithTag(SeriesDetailTags.LIST).performScrollToNode(hasTestTag(imported))
            composeRule.onNodeWithTag(imported).performClick()
            composeRule.awaitTag("myBooks.detail")
            composeRule.onNodeWithText("Imported fourth volume").assertExists()
        } finally {
            runBlocking {
                imports.setLinkedRecording(holding("one"), null)
                imports.setLinkedRecording(holding("three"), null)
                imports.undo(batch)
            }
        }
    }

    private fun openSeriesFromSearch(book: Book) {
        FakeHolder.bookRepository.detailsToReturn = BookDetails(
            book = book,
            chapters = emptyList(),
        )
        FakeHolder.bookRepository.perSourceSearch = mapOf(
            BookSource.KNIGAVUHE to listOf(book),
        )

        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.awaitTag(SearchTags.OPEN)
        composeRule.onNodeWithTag(SearchTags.OPEN).performClick()
        composeRule.awaitTag(SearchTags.FIELD)
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("Химеролог")
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.KNIGAVUHE.${book.id}")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("${SearchTags.RESULT_ROW}.KNIGAVUHE.${book.id}").performClick()
        composeRule.awaitTag(BookDetailTags.TITLE)
        // The series chip opens the merged series page.
        composeRule.onNodeWithTag(BookDetailTags.SERIES).performClick()
        composeRule.awaitTag(SeriesDetailTags.TITLE)

    }
}