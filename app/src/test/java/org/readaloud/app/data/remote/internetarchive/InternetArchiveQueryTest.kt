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
    fun searchQueryAndsTheTerm() {
        val q = InternetArchiveQuery.build(listOf("librivoxaudio"), "kafka", emptyList())
        assertEquals("kafka AND (collection:librivoxaudio) AND mediatype:audio", q)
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
        assertTrue(q.startsWith("kafka AND"))
    }
}