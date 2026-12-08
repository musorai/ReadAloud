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
    fun aDifferentTitleNeverMatches() {
        assertFalse(
            WorkIdentity.matches(
                workTitle = "Dune",
                workAuthor = "Frank Herbert",
                candidateTitle = "Dune Messiah",
                candidateAuthor = "Frank Herbert",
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
    }
}
