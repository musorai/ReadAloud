// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The shared title+author matcher for tracked-work availability (review
 * remediation F8.7, finding M44; test register row "Work identity").
 * Linkage rules: normalised titles must match; a known author on BOTH sides
 * must match too (no false merges across homonymous titles); an unknown
 * author on either side cannot disprove the identity.
 */
class WorkIdentityTest {

    @Test
    fun sameTitleAndAuthorMatches() {
        assertTrue(
            WorkIdentity.matches(
                workTitle = "Dune",
                workAuthor = "Frank Herbert",
                candidateTitle = "Dune",
                candidateAuthor = "Frank Herbert",
            ),
        )
    }

    @Test
    fun titlesCompareCaseAndWhitespaceInsensitively() {
        assertTrue(
            WorkIdentity.matches(
                workTitle = "  the   count OF monte cristo ",
                workAuthor = "Dumas",
                candidateTitle = "The Count of Monte Cristo",
                candidateAuthor = "dumas",
            ),
        )
    }

    @Test
    fun titlePunctuationIsStripped() {
        // F8.7 review round: \p{P} folding - a trailing "!" or a colon in a
        // subtitle must not break the identity.
        assertTrue(
            WorkIdentity.matches(
                workTitle = "Мост троллей!",
                workAuthor = "Пратчетт",
                candidateTitle = "Мост троллей",
                candidateAuthor = "Пратчетт",
            ),
        )
        assertTrue(
            WorkIdentity.matches(
                workTitle = "Dune: Part One",
                workAuthor = null,
                candidateTitle = "Dune Part One",
                candidateAuthor = null,
            ),
        )
    }

    @Test
    fun authorsCompareOrderInsensitively() {
        // F8.7 review round: "Толстой Лев" and "Лев Толстой" are the same
        // person; providers disagree on given/family order.
        assertTrue(
            WorkIdentity.matches(
                workTitle = "Война и мир",
                workAuthor = "Толстой Лев",
                candidateTitle = "Война и мир",
                candidateAuthor = "Лев Толстой",
            ),
        )
        assertTrue(
            WorkIdentity.matches(
                workTitle = "Dune",
                workAuthor = "Herbert, Frank",
                candidateTitle = "Dune",
                candidateAuthor = "Frank Herbert",
            ),
        )
    }

    @Test
    fun ёFoldsToеInTitlesAndAuthors() {
        // F8.7 review round: the same ё->е folding the series matcher uses.
        assertTrue(
            WorkIdentity.matches(
                workTitle = "Алёша",
                workAuthor = "Леонов",
                candidateTitle = "Алеша",
                candidateAuthor = "Леонов",
            ),
        )
        assertTrue(
            WorkIdentity.matches(
                workTitle = "Алеша",
                workAuthor = "Алёша Леонов",
                candidateTitle = "Алёша",
                candidateAuthor = "АЛЕША Леонов",
            ),
        )
    }

    @Test
    fun aDifferentTitleNeverMatches() {
        assertFalse(
            WorkIdentity.matches(
                workTitle = "Dune",
                workAuthor = "Frank Herbert",
                candidateTitle = "Dune Messiah",
                candidateAuthor = "Frank Herbert",
            ),
        )
        // Punctuation folding must not erase digits: "Work 1" is not "Work 2".
        assertFalse(
            WorkIdentity.matches(
                workTitle = "Work 1",
                workAuthor = null,
                candidateTitle = "Work 2",
                candidateAuthor = null,
            ),
        )
    }

    @Test
    fun theSameTitleWithADifferentKnownAuthorIsRejected() {
        // M44's false merge: "Dune" by another author is NOT the tracked work.
        assertFalse(
            WorkIdentity.matches(
                workTitle = "Dune",
                workAuthor = "Frank Herbert",
                candidateTitle = "Dune",
                candidateAuthor = "Someone Else",
            ),
        )
    }

    @Test
    fun anUnknownAuthorOnTheWorkSideCannotDisproveTheMatch() {
        // Works can be tracked without an author (metadata-only identity).
        assertTrue(
            WorkIdentity.matches(
                workTitle = "Dune",
                workAuthor = null,
                candidateTitle = "Dune",
                candidateAuthor = "Frank Herbert",
            ),
        )
    }

    @Test
    fun anUnknownAuthorOnTheCatalogueSideCannotDisproveTheMatch() {
        // Some catalogue cards omit the author.
        assertTrue(
            WorkIdentity.matches(
                workTitle = "Dune",
                workAuthor = "Frank Herbert",
                candidateTitle = "Dune",
                candidateAuthor = null,
            ),
        )
    }

    @Test
    fun blankAuthorsCountAsUnknown() {
        assertTrue(
            WorkIdentity.matches(
                workTitle = "Dune",
                workAuthor = "  ",
                candidateTitle = "Dune",
                candidateAuthor = "",
            ),
        )
    }

    @Test
    fun blankTitlesNeverMatch() {
        assertFalse(
            WorkIdentity.matches(
                workTitle = "Dune",
                workAuthor = null,
                candidateTitle = "  ",
                candidateAuthor = null,
            ),
        )
        // F8.7 review round: a blank title matches nothing - not even itself.
        assertFalse(
            WorkIdentity.matches(
                workTitle = "",
                workAuthor = null,
                candidateTitle = "",
                candidateAuthor = null,
            ),
        )
    }
}
