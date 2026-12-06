package org.readaloud.app.data.remote.internetarchive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InternetArchiveQueryTest {

    @Test
    fun browseQueryRestrictsToApprovedCollectionAndAudio() {
        val q = InternetArchiveQuery.build(listOf("librivoxaudio"), null, emptyList())
        assertEquals("(collection:librivoxaudio) AND mediatype:audio", q)
    }

    @Test
    fun searchQueryMatchesIdentityFieldsOnly() {
        // IA's default full-text matching is fuzzy to the point of noise; the
        // term is matched in title/creator/series only (verified live 2026-12-06).
        val q = InternetArchiveQuery.build(listOf("librivoxaudio"), "kafka", emptyList())
        assertEquals(
            "(title:(kafka) OR creator:(kafka) OR series:(kafka)) AND " +
                "(collection:librivoxaudio) AND mediatype:audio",
            q,
        )
    }

    @Test
    fun wildcardApprovesAllCollectionsAndDropsTheClause() {
        val browse = InternetArchiveQuery.build(listOf("librivoxaudio", "*"), null, emptyList())
        assertEquals("mediatype:audio", browse)
        val search = InternetArchiveQuery.build(listOf("*"), "hobbit", listOf("de"))
        assertEquals(
            "(title:(hobbit) OR creator:(hobbit) OR series:(hobbit)) AND mediatype:audio AND language:ger",
            search,
        )
    }

    @Test
    fun multipleCollectionsAreOred() {
        val q = InternetArchiveQuery.build(listOf("librivoxaudio", "other"), null, emptyList())
        assertEquals("(collection:librivoxaudio OR collection:other) AND mediatype:audio", q)
    }

    @Test
    fun noLanguageMeansNoLanguageClause() {
        assertNull(InternetArchiveQuery.languageClause(emptyList()))
    }

    @Test
    fun preferredTagsConvertToIso6392() {
        // The user's normalised tag becomes IA's native 639-2 code (plan risk F1).
        assertEquals("language:ger", InternetArchiveQuery.languageClause(listOf("de")))
        assertEquals("language:eng", InternetArchiveQuery.languageClause(listOf("en")))
        assertEquals("(language:ger OR language:fre)", InternetArchiveQuery.languageClause(listOf("de", "fr")))
    }

    @Test
    fun languageClauseIsAppendedToTheQuery() {
        val q = InternetArchiveQuery.build(listOf("librivoxaudio"), null, listOf("de"))
        assertEquals("(collection:librivoxaudio) AND mediatype:audio AND language:ger", q)
    }

    @Test
    fun unknownTagIsDroppedFromTheLanguageClause() {
        // A tag with no 639-2 mapping must not produce a bogus filter.
        assertNull(InternetArchiveQuery.languageClause(listOf("xx")))
    }

    @Test
    fun termIsTrimmed() {
        val q = InternetArchiveQuery.build(listOf("librivoxaudio"), "  kafka  ", emptyList())
        assertTrue(q.startsWith("(title:(kafka)"))
    }

    @Test
    fun podcastClauseIsTheSubjectMarker() {
        val q = InternetArchiveQuery.buildWithExtras(
            listOf("librivoxaudio", "*"), "hobbit", null,
            listOf(InternetArchiveQuery.podcastClause()),
        )
        assertEquals(
            "(title:(hobbit) OR creator:(hobbit) OR series:(hobbit)) AND mediatype:audio AND subject:(podcast)",
            q,
        )
    }

    @Test
    fun taggedAudiobookClauseCoversCollectionsAndSelfTags() {
        val clause = InternetArchiveQuery.audiobookTaggedClause()
        assertEquals(
            "(collection:(librivoxaudio OR folksoundomy_audiobooks) OR subject:(audiobooks OR audiobook))",
            clause,
        )
    }

    @Test
    fun restExclusionsNegateExactlyTheTaggedSignal() {
        // The exclusions are the De Morgan complement of the tagged clause's
        // positive signals, which is what makes the merged list duplication-free.
        val exclusions = InternetArchiveQuery.audiobookRestExclusions()
        assertEquals(
            listOf("-collection:librivoxaudio", "-collection:folksoundomy_audiobooks",
                "-subject:audiobooks", "-subject:audiobook"),
            exclusions,
        )
        val q = InternetArchiveQuery.buildWithExtras(listOf("*"), "hobbit", null, exclusions)
        assertEquals(
            "(title:(hobbit) OR creator:(hobbit) OR series:(hobbit)) AND mediatype:audio" +
                " -collection:librivoxaudio -collection:folksoundomy_audiobooks" +
                " -subject:audiobooks -subject:audiobook",
            q,
        )
    }
}