// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.internetarchive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Solr query construction (review remediation F6.3/F6.4: H30, H31/B20, M7):
 * language clauses OR every IA-indexed 639-2 variant, and every user token is
 * escaped and phrase-quoted before it reaches the query.
 */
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
            "(title:(\"kafka\") OR creator:(\"kafka\") OR series:(\"kafka\")) AND " +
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
            "(title:(\"hobbit\") OR creator:(\"hobbit\") OR series:(\"hobbit\")) AND mediatype:audio" +
                " AND (language:ger OR language:deu)",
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
    fun preferredTagsConvertToEveryIso6392Variant() {
        // M7: IA indexes German under BOTH "ger" and "deu"; the clause ORs every
        // variant so neither spelling's items silently disappear.
        assertEquals("(language:ger OR language:deu)", InternetArchiveQuery.languageClause(listOf("de")))
        assertEquals("(language:eng)", InternetArchiveQuery.languageClause(listOf("en")))
        assertEquals(
            "(language:ger OR language:deu OR language:fre OR language:fra)",
            InternetArchiveQuery.languageClause(listOf("de", "fr")),
        )
    }

    @Test
    fun languageClauseIsAppendedToTheQuery() {
        val q = InternetArchiveQuery.build(listOf("librivoxaudio"), null, listOf("de"))
        assertEquals("(collection:librivoxaudio) AND mediatype:audio AND (language:ger OR language:deu)", q)
    }

    @Test
    fun unknownTagIsDroppedFromTheLanguageClause() {
        // A tag with no 639-2 mapping must not produce a bogus filter.
        assertNull(InternetArchiveQuery.languageClause(listOf("xx")))
    }

    @Test
    fun termIsTrimmedAndQuoted() {
        val q = InternetArchiveQuery.build(listOf("librivoxaudio"), "  kafka  ", emptyList())
        assertTrue(q.startsWith("(title:(\"kafka\")"))
    }

    // --- H31/B20: escaping and phrase-quoting ---

    @Test
    fun luceneSpecialsAreEscapedAndQuotedNotOperators() {
        // A term with query syntax must become literal text, never operators:
        // `:` would be a field separator, `(` a group, `NOT` a boolean.
        val q = InternetArchiveQuery.build(listOf("*"), "death: 1937 (film)", emptyList())
        val expectedTerm = "\"death\\:\" AND \"1937\" AND \"\\(film\\)\""
        assertEquals(
            "(title:($expectedTerm) OR " +
                "creator:($expectedTerm) OR " +
                "series:($expectedTerm)) AND mediatype:audio",
            q,
        )
    }

    @Test
    fun lowerCasedOperatorsStayTerms() {
        // "or"/"and"/"not" typed by the user are quoted terms, never operators
        // (whether IA's parser honours lower-cased operators is unconfirmed -
        // quoting sidesteps the question entirely).
        assertEquals("\"cat\" AND \"or\" AND \"dog\"", InternetArchiveQuery.quotedTerm("cat or dog"))
    }

    @Test
    fun quotesInsideTheTermAreEscaped() {
        assertEquals("\"\\\"hobbit\\\"\"", InternetArchiveQuery.quotedTerm("\"hobbit\""))
    }

    @Test
    fun wildcardCharactersStayLiteral() {
        // `*` and `?` must not turn a term into a glob.
        assertEquals("\"100\\*\\?\"", InternetArchiveQuery.quotedTerm("100*?"))
    }

    @Test
    fun blankTermProducesNoFieldClause() {
        val q = InternetArchiveQuery.build(listOf("librivoxaudio"), "   ", emptyList())
        assertEquals("(collection:librivoxaudio) AND mediatype:audio", q)
    }

    @Test
    fun primarySubtagTagsResolveToTheirVariants() {
        // Review round 2, item 8: "en-US" resolves by PRIMARY subtag - the old
        // exact map lookup filtered nothing for regional tags.
        assertEquals("(language:eng)", InternetArchiveQuery.languageClause(listOf("en-US")))
        assertEquals("(language:ger OR language:deu)", InternetArchiveQuery.languageClause(listOf("de-AT")))
    }

    @Test
    fun podcastClauseIsTheSubjectMarker() {
        val q = InternetArchiveQuery.buildWithExtras(
            listOf("librivoxaudio", "*"), "hobbit", null,
            listOf(InternetArchiveQuery.podcastClause()),
        )
        assertEquals(
            "(title:(\"hobbit\") OR creator:(\"hobbit\") OR series:(\"hobbit\")) AND mediatype:audio AND subject:(podcast)",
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
        // Review B3: the exclusions are MODE-DEPENDENT - AUDIOBOOKS excludes
        // podcasts in its rest tail; ALL keeps everything untagged.
        val audiobooksExclusions = InternetArchiveQuery.audiobookRestExclusions(
            org.readaloud.app.domain.model.IaAudioType.AUDIOBOOKS,
        )
        assertEquals(
            listOf("-collection:librivoxaudio", "-collection:folksoundomy_audiobooks",
                "-subject:audiobooks", "-subject:audiobook", "-subject:podcast"),
            audiobooksExclusions,
        )
        assertEquals(
            listOf("-collection:librivoxaudio", "-collection:folksoundomy_audiobooks",
                "-subject:audiobooks", "-subject:audiobook"),
            InternetArchiveQuery.audiobookRestExclusions(org.readaloud.app.domain.model.IaAudioType.ALL),
        )
        // The AUDIOBOOKS rest query carries the podcast exclusion; the ALL
        // mode's does not (B3).
        val qAudiobooks = InternetArchiveQuery.buildWithExtras(listOf("*"), "hobbit", null, audiobooksExclusions)
        assertTrue(
            "AUDIOBOOKS rest excludes podcasts",
            qAudiobooks.contains("-subject:podcast"),
        )
        val allExclusions = InternetArchiveQuery.audiobookRestExclusions(
            org.readaloud.app.domain.model.IaAudioType.ALL,
        )
        val qAll = InternetArchiveQuery.buildWithExtras(listOf("*"), "hobbit", null, allExclusions)
        assertFalse(
            "ALL rest keeps podcasts",
            qAll.contains("-subject:podcast"),
        )
    }
}
