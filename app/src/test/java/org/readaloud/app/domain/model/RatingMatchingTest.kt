// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RatingMatchingTest {

    private fun target(
        title: String = "Dune",
        author: String? = "Frank Herbert",
        narrator: String? = "Known Narrator",
        language: String? = "en",
        source: BookSource? = BookSource.LIBRIVOX,
        workKey: String? = null,
        storefront: String? = "US",
        providerId: String? = null,
        listingId: String? = null,
    ) = RatingMatchTarget(
        title = title,
        author = author,
        narrator = narrator,
        language = language,
        source = source,
        workKey = workKey,
        storefront = storefront,
        providerId = providerId,
        listingId = listingId,
    )

    private fun entry(
        providerId: String = ExternalProviderId.AUDIBLE.name,
        storefront: String = "US",
        title: String = "Dune",
        author: String? = "Frank Herbert",
        narrator: String? = "Known Narrator",
        language: String? = "en",
        source: BookSource? = null,
        workKey: String? = null,
        listingId: String? = "audible-1",
        scope: RatingScope = RatingScope.RECORDING,
        score: Double = 4.5,
        votes: Int? = 100,
    ) = SourceRatingEntry(
        providerId = providerId,
        storefront = storefront,
        label = providerId,
        rating = AttributedRating(
            provider = providerId,
            score = score,
            scale = 5.0,
            voteCount = votes,
            scope = scope,
        ),
        title = title,
        author = author,
        language = language,
        source = source,
        workKey = workKey,
        narrator = narrator,
        listingId = listingId,
    )

    @Test
    fun languageSubtagsNormalizeCodesAndDisplayNames() {
        assertEquals("en", langSubtag("English"))
        assertEquals("en", langSubtag("en-US"))
        assertEquals("ru", langSubtag("ru-RU"))
        assertEquals("ru", langSubtag("Russian"))
        assertEquals(
            LanguageTags.normalize("Русский")?.tag?.let(LanguageTags::primarySubtag),
            langSubtag("Русский"),
        )
        assertNull(langSubtag(null))
        assertNull(langSubtag("Klingon"))
    }

    @Test
    fun englishDisplayNamePassesRecordingAndWorkLanguageGates() {
        val recording = entry(language = "English")
        assertTrue(sameRecordingForRating(target(language = "en"), recording))
        assertTrue(
            matchesWorkForRating(
                target(language = "en"),
                recording.copy(
                    rating = recording.rating.copy(scope = RatingScope.WORK),
                ),
            ),
        )
    }

    @Test
    fun strictMatchRequiresNonEmptyEqualAuthorTokens() {
        assertFalse(
            strictTitleAuthorMatch("Dune", null, BookSource.LIBRIVOX, "Dune", "Frank Herbert", null),
        )
        assertFalse(
            strictTitleAuthorMatch("Dune", "Frank Herbert", BookSource.LIBRIVOX, "Dune", null, null),
        )
        assertFalse(
            strictTitleAuthorMatch("Dune", " ", BookSource.LIBRIVOX, "Dune", " ", null),
        )
        assertFalse(
            strictTitleAuthorMatch("Dune", "Frank Herbert", BookSource.LIBRIVOX, "Dune", "Brian Herbert", null),
        )
        assertFalse(sameRecordingForRating(target(author = null), entry()))
        assertFalse(sameRecordingForRating(target(), entry(author = "")))
    }

    @Test
    fun authorNamesMatchIndependentlyOfOrderAndInitials() {
        assertEquals(
            setOf("brandon", "sanderson"),
            SeriesCrossMatcher.authorTokens("Sanderson, Brandon"),
        )
        assertTrue(
            strictTitleAuthorMatch(
                "Mistborn",
                "Brandon Sanderson",
                BookSource.LIBRIVOX,
                "Mistborn",
                "Sanderson, Brandon",
                null,
            ),
        )

        val reversed = SeriesCrossMatcher.authorTokens("Tolkien, J.R.R.")
        val reordered = SeriesCrossMatcher.authorTokens("J. R. R. Tolkien")
        assertEquals(setOf("tolkien"), reversed)
        assertEquals(reversed, reordered)
        assertTrue(
            strictTitleAuthorMatch(
                "The Hobbit",
                "Tolkien, J.R.R.",
                BookSource.LIBRIVOX,
                "The Hobbit",
                "J. R. R. Tolkien",
                null,
            ),
        )
    }

    @Test
    fun safeSubtitlesMatchButBookAndVolumeSuffixesDoNot() {
        assertTrue(isSafeSubtitleSuffix(" A Study of Provincial Life"))
        assertTrue(isSafeSubtitleSuffix(""))
        assertFalse(isSafeSubtitleSuffix(" Book Two"))
        assertFalse(isSafeSubtitleSuffix(" Книга вторая"))
        assertFalse(isSafeSubtitleSuffix(" Part 2"))

        assertTrue(
            strictTitleAuthorMatch(
                "Middlemarch: A Study of Provincial Life",
                "George Eliot",
                BookSource.LIBRIVOX,
                "Middlemarch",
                "Eliot, George",
                null,
            ),
        )
        assertFalse(
            strictTitleAuthorMatch(
                "Dungeon Crawler Carl: Book 2",
                "Matt Dinniman",
                BookSource.LIBRIVOX,
                "Dungeon Crawler Carl",
                "Matt Dinniman",
                null,
            ),
        )
        assertFalse(
            sameRecordingForRating(
                target(title = "Dungeon Crawler Carl: Book 2", author = "Matt Dinniman"),
                entry(title = "Dungeon Crawler Carl", author = "Matt Dinniman"),
            ),
        )
    }

    @Test
    fun youtubeIsRejectedOnEitherSideEvenWithExactIds() {
        val exactTarget = target(
            source = BookSource.YOUTUBE,
            providerId = ExternalProviderId.AUDIBLE.name,
            listingId = "same-id",
        )
        val exactEntry = entry(listingId = "same-id")
        assertFalse(sameRecordingForRating(exactTarget, exactEntry))
        assertFalse(
            sameRecordingForRating(
                exactTarget.copy(source = BookSource.LIBRIVOX),
                exactEntry.copy(source = BookSource.YOUTUBE),
            ),
        )
        assertFalse(
            strictTitleAuthorMatch(
                "Dune",
                "Frank Herbert",
                BookSource.YOUTUBE,
                "Dune",
                "Frank Herbert",
                null,
            ),
        )
        assertFalse(
            strictTitleAuthorMatch(
                "Dune",
                "Frank Herbert",
                null,
                "Dune",
                "Frank Herbert",
                BookSource.YOUTUBE,
            ),
        )
    }

    @Test
    fun exactAppleListingIdBypassesMissingLanguageAndNarrator() {
        val exactTarget = target(
            language = null,
            narrator = null,
            providerId = ExternalProviderId.APPLE_BOOKS.name,
            listingId = "1553350212",
        )
        val exactEntry = entry(
            providerId = ExternalProviderId.APPLE_BOOKS.name,
            language = "en-US",
            narrator = "A Different Narrator",
            listingId = "1553350212",
        )

        assertTrue(sameRecordingForRating(exactTarget, exactEntry))
        assertTrue(
            sameRecordingForRating(
                exactTarget.copy(narrator = "Target Narrator"),
                exactEntry.copy(narrator = null),
            ),
        )
    }

    @Test
    fun exactLitresBookIdMatchesSnapshotWithoutEntryNarrator() {
        val bookTarget = target(
            language = "ru",
            narrator = "Book Narrator",
            source = BookSource.LITRES,
            storefront = "RU",
            providerId = BookSource.LITRES.name,
            listingId = "123",
        )
        val snapshot = entry(
            providerId = BookSource.LITRES.name,
            storefront = "RU",
            narrator = null,
            language = null,
            source = BookSource.LITRES,
            listingId = "123",
        )

        assertTrue(sameRecordingForRating(bookTarget, snapshot))
    }

    @Test
    fun differentStorefrontIsNotExactAndFallsThroughToStrictRules() {
        val appleTarget = target(
            narrator = null,
            providerId = ExternalProviderId.APPLE_BOOKS.name,
            listingId = "1553350212",
            storefront = "US",
        )
        val gbEntry = entry(
            providerId = ExternalProviderId.APPLE_BOOKS.name,
            narrator = null,
            listingId = "1553350212",
            storefront = "GB",
        )

        assertFalse(sameRecordingForRating(appleTarget, gbEntry))
        assertTrue(
            sameRecordingForRating(
                appleTarget.copy(narrator = "Known Narrator"),
                gbEntry.copy(narrator = "Known Narrator"),
            ),
        )
        assertFalse(
            sameRecordingForRating(
                appleTarget.copy(listingId = " ", storefront = "US"),
                gbEntry.copy(storefront = "US", listingId = " "),
            ),
        )
    }

    @Test
    fun recordingNarratorMustMatchConservatively() {
        val multiReaderTarget = target(narrator = "Reader One, Reader Two, Reader Three")
        assertFalse(sameRecordingForRating(multiReaderTarget, entry(narrator = "Known Narrator")))

        assertTrue(sameRecordingForRating(target(narrator = "Known Narrator"), entry(narrator = "Known Narrator")))
        assertFalse(sameRecordingForRating(target(), entry(narrator = " ")))
        assertFalse(sameRecordingForRating(target(narrator = null), entry()))
        assertTrue(
            sameRecordingForRating(
                target(narrator = " known   narrator "),
                entry(narrator = "KNOWN NARRATOR"),
            ),
        )
        assertTrue(
            sameRecordingForRating(
                target(narrator = "Narrator, Known"),
                entry(narrator = "Known Narrator"),
            ),
        )
    }

    @Test
    fun emptyNarratorTokenSetsNeverCompareEqual() {
        assertEquals(emptySet<String>(), SeriesCrossMatcher.authorTokens("J."))
        assertEquals(emptySet<String>(), SeriesCrossMatcher.authorTokens("R."))
        assertFalse(
            sameRecordingForRating(
                target(narrator = "J."),
                entry(narrator = "R."),
            ),
        )
        assertFalse(
            sameRecordingForRating(
                target(narrator = "'"),
                entry(narrator = "“”"),
            ),
        )
    }

    @Test
    fun recordingRejectsMismatchedKnownLanguages() {
        assertFalse(
            sameRecordingForRating(
                target(language = "en"),
                entry(language = "ru"),
            ),
        )
        assertTrue(
            sameRecordingForRating(
                target(language = "en"),
                entry(language = "en-GB"),
            ),
        )
    }

    @Test
    fun verifiedWorkKeyMatchesAcrossLanguages() {
        val workEntry = entry(
            scope = RatingScope.WORK,
            workKey = "work:dune",
            language = "ru",
            narrator = null,
        )

        assertTrue(
            matchesWorkForRating(
                target(workKey = "work:dune", language = "en"),
                workEntry,
            ),
        )
        assertFalse(
            matchesWorkForRating(
                target(workKey = "work:other", language = "en"),
                workEntry,
            ),
        )
        assertFalse(sameRecordingForRating(target(workKey = "work:dune"), workEntry))
        assertFalse(matchesWorkForRating(target(workKey = "work:dune"), entry()))
    }

    @Test
    fun workWithoutVerifiedKeyRequiresEqualKnownLanguages() {
        val workEntry = entry(scope = RatingScope.WORK, language = "en", workKey = null)

        assertFalse(matchesWorkForRating(target(language = "ru"), workEntry))
        assertTrue(matchesWorkForRating(target(language = "English"), workEntry))
        assertFalse(matchesWorkForRating(target(language = null), workEntry))
        assertFalse(
            matchesWorkForRating(
                target(language = "en"),
                workEntry.copy(language = null),
            ),
        )
    }

    @Test
    fun nonWhitelistAndUnpublishedEntriesNeverMatch() {
        val goodreads = entry(
            providerId = ExternalProviderId.GOODREADS.name,
            scope = RatingScope.WORK,
            workKey = "work:dune",
        )
        assertFalse(matchesWorkForRating(target(workKey = "work:dune"), goodreads))
        assertFalse(
            sameRecordingForRating(
                target(),
                entry(providerId = BookSource.ABS_SERVER.name, source = BookSource.ABS_SERVER),
            ),
        )
        assertFalse(sameRecordingForRating(target(), entry(score = 0.0)))
        assertFalse(
            matchesWorkForRating(
                target(workKey = "work:dune"),
                entry(scope = RatingScope.WORK, workKey = "work:dune", votes = 0),
            ),
        )
    }
}
