// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Task 15.1 acceptance: reasons match the fixture signals, the current and
 * completed books never repeat, language eligibility holds, feedback
 * suppresses, popularity is never invented, and title/author merging never
 * happens without a workKey.
 */
class RecommendationEngineTest {

    private fun book(
        id: String,
        source: BookSource = BookSource.LIBRIVOX,
        author: String = "Author",
        narrator: String? = null,
        genres: List<String> = emptyList(),
        language: String? = null,
        seriesName: String? = null,
        workKey: String? = null,
    ) = Book(
        id = id,
        source = source,
        title = "Book $id",
        author = author,
        narrator = narrator,
        genres = genres,
        language = language,
        seriesName = seriesName,
        workKey = workKey,
    )

    private fun follow(
        type: FollowEntityType,
        source: BookSource = BookSource.LIBRIVOX,
        externalId: String,
        displayName: String,
    ) = Follow(
        id = "${type.name}:${source.name}:$externalId",
        type = type,
        source = source,
        externalId = externalId,
        displayName = displayName,
        followedAt = 1L,
    )

    private val emptySignals = RecommendationSignals()

    @Test
    fun favouriteAuthorUsesOnlyMatchingKnownAuthorAmongExistingCandidates() {
        val same = Book("match", BookSource.LIBRIVOX, "Another story", "Vale, Mira")
        val unrelated = Book("different", BookSource.LIBRIVOX, "Glass Observatory", "John Fox")
        val signals = RecommendationSignals(favourites = listOf(DiscoveryFavourite("Glass Observatory", "Mira Vale")))
        val result = RecommendationEngine.plan(listOf(unrelated, same), signals).single()
        assertEquals(same, result.book)
        assertEquals(RecommendationReason.FavouriteAuthor("Mira Vale"), result.reason)
    }

    @Test
    fun followedAuthorIsAReason() {
        val candidate = book("b1", author = "Jane Doe")
        val results = RecommendationEngine.plan(
            listOf(candidate),
            emptySignals.copy(follows = listOf(follow(FollowEntityType.AUTHOR, externalId = "a1", displayName = "Jane Doe"))),
        )
        assertEquals(1, results.size)
        assertEquals(RecommendationReason.FollowedAuthor("Jane Doe"), results[0].reason)
    }

    @Test
    fun followedAuthorIsProviderScoped() {
        // A same-name author followed on another source does not match.
        val candidate = book("b1", source = BookSource.LIBRIVOX, author = "Jane Doe")
        val results = RecommendationEngine.plan(
            listOf(candidate),
            emptySignals.copy(follows = listOf(follow(FollowEntityType.AUTHOR, source = BookSource.ABS_SERVER, externalId = "a1", displayName = "Jane Doe"))),
        )
        assertTrue(results.isEmpty())
    }

    @Test
    fun reasonPriorityIsAuthorThenNarratorGenreSeriesLanguage() {
        val candidate = book(
            "b1",
            author = "Jane Doe",
            narrator = "Reads Well",
            genres = listOf("Drama"),
            seriesName = "Trilogy",
            language = "de",
        )
        val signals = RecommendationSignals(
            follows = listOf(
                follow(FollowEntityType.GENRE, externalId = "g1", displayName = "Drama"),
                follow(FollowEntityType.NARRATOR, externalId = "n1", displayName = "Reads Well"),
                follow(FollowEntityType.SERIES, externalId = "s1", displayName = "Trilogy"),
                follow(FollowEntityType.AUTHOR, externalId = "a1", displayName = "Jane Doe"),
            ),
            preferredLanguages = listOf("de"),
        )
        val results = RecommendationEngine.plan(listOf(candidate), signals)
        assertEquals(RecommendationReason.FollowedAuthor("Jane Doe"), results.single().reason)
    }

    @Test
    fun languagePreferenceAloneRecommendsMatchingBooks() {
        val german = book("de", language = "de")
        val english = book("en", language = "en")
        val results = RecommendationEngine.plan(
            listOf(german, english),
            emptySignals.copy(preferredLanguages = listOf("de")),
        )
        // Preferred language is a signal on its own: the German candidate
        // qualifies, the English one does not.
        assertEquals(listOf("de"), results.map { it.book.id })
        assertEquals(RecommendationReason.PreferredLanguage("de"), results.single().reason)
    }

    @Test
    fun unknownLanguageStaysEligibleWhileMismatchIsExcluded() {
        val unknown = book("xx", language = null, author = "Jane Doe")
        val mismatch = book("yy", language = "fr", author = "Jane Doe")
        val signals = RecommendationSignals(
            follows = listOf(follow(FollowEntityType.AUTHOR, externalId = "a1", displayName = "Jane Doe")),
            preferredLanguages = listOf("de"),
        )
        val results = RecommendationEngine.plan(listOf(unknown, mismatch), signals)
        // Unknown language is kept (never guessed from script); a known language
        // outside the preference set is excluded even with a follow match.
        assertEquals(listOf("xx"), results.map { it.book.id })
        assertEquals(RecommendationReason.FollowedAuthor("Jane Doe"), results.single().reason)
    }

    @Test
    fun currentCompletedAndDismissedBooksNeverRepeat() {
        val current = book("cur", author = "Jane Doe")
        val completed = book("done", author = "Jane Doe")
        val dismissed = book("dis", author = "Jane Doe")
        val fresh = book("new", author = "Jane Doe")
        val signals = RecommendationSignals(
            follows = listOf(follow(FollowEntityType.AUTHOR, externalId = "a1", displayName = "Jane Doe")),
            completedKeys = setOf("LIBRIVOX:done"),
            currentBookKey = "LIBRIVOX:cur",
            dismissedKeys = setOf("LIBRIVOX:dis"),
        )
        val results = RecommendationEngine.plan(listOf(current, completed, dismissed, fresh), signals)
        assertEquals(listOf("new"), results.map { it.book.id })
    }

    @Test
    fun workKeyDedupesAcrossRecordingsWithoutMergingOnTitleAuthor() {
        // Two recordings of one work (same workKey): one recommendation.
        val editionA = book("a", author = "Same Author", workKey = "OL1M")
        val editionB = book("b", author = "Same Author", workKey = "OL1M")
        val signals = RecommendationSignals(
            follows = listOf(follow(FollowEntityType.AUTHOR, externalId = "a1", displayName = "Same Author")),
        )
        val results = RecommendationEngine.plan(listOf(editionA, editionB), signals)
        assertEquals(1, results.size)

        // Without workKey, identical title/author candidates are NOT merged:
        // recording-level identity only (product doc section 7.2).
        val noWorkA = book("c", author = "Same Author")
        val noWorkB = book("d", author = "Same Author")
        val results2 = RecommendationEngine.plan(listOf(noWorkA, noWorkB), signals)
        assertEquals(2, results2.size)
    }

    @Test
    fun diversityCapsPerSignalGroupAndBoundsResults() {
        val candidates = (1..10).map { book("b$it", author = "Jane Doe") }
        val signals = RecommendationSignals(
            follows = listOf(follow(FollowEntityType.AUTHOR, externalId = "a1", displayName = "Jane Doe")),
        )
        val results = RecommendationEngine.plan(candidates, signals)
        assertEquals(RecommendationEngine.MAX_PER_REASON, results.size)
    }

    @Test
    fun noSignalMeansNoRecommendation() {
        // Nothing invented: without signals, nothing is recommended.
        val results = RecommendationEngine.plan(listOf(book("b1"), book("b2")), emptySignals)
        assertTrue(results.isEmpty())
    }
}