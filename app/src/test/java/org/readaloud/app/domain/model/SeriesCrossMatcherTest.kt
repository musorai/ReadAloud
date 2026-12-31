// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Cross-provider series matching (Knigavuhe provider design 4, review
 * finding 3): the conservative rules, the normalization the providers force
 * (name order, ё/е, quotes), and the anthology separation.
 *
 * F5.1 premise note: the akniga Химеролог listing is a co-authored cycle
 * (Сапфир Олег, Альтергот Марк), not an anthology - the old series parse
 * leaked sidebar picks into the listing, which manufactured the anthology
 * appearance (finding C5). The conservative rules themselves are unchanged.
 */
class SeriesCrossMatcherTest {

    private fun listing(name: String, vararg authors: String) =
        SeriesCrossMatcher.Listing(name, authors.toList())

    @Test
    fun singleAuthorCyclesMergeOnEqualTokenSets() {
        // Name order differs across providers (akniga "Фамилия Имя",
        // Knigavuhe "Имя Фамилия"): token-set comparison, not string equality.
        assertTrue(
            SeriesCrossMatcher.matches(
                listing("Плоский мир", "Пратчетт Терри"),
                listing("Плоский мир", "Терри Пратчетт"),
            ),
        )
        assertTrue(
            SeriesCrossMatcher.matches(
                listing("Плоский мир", "Терри Пратчетт"),
                listing("плоский  мир", "Пратчетт, Терри"),
            ),
        )
    }

    @Test
    fun sameNameDifferentAuthorNeverMerges() {
        // The design's core conservatism: a similarly named cycle by another
        // author is a different identity.
        assertFalse(
            SeriesCrossMatcher.matches(
                listing("Химеролог", "Сапфир Олег"),
                listing("Химеролог", "Кристи Агата"),
            ),
        )
    }

    @Test
    fun anthologyMergesOnlyWithSharedAuthorToken() {
        // F5.1 premise fix: the akniga Химеролог listing is NOT a multi-author
        // anthology - the series parse used to leak sidebar books into the
        // listing, which made it look like one. It is a co-authored cycle
        // ("Сапфир Олег, Альтергот Марк"), and the Knigavuhe cycle shares its
        // first author (Олег Сапфир / Марк Альтергот): one author STRING per
        // side, several tokens - the multi-author branch decides on shared
        // tokens and keeps authorless sides separate.
        val coAuthored = listing(
            "Химеролог",
            "Сапфир Олег, Альтергот Марк",
        )
        val single = listing("Химеролог", "Олег Сапфир, Марк Альтергот")
        assertTrue(SeriesCrossMatcher.matches(coAuthored, single))
        assertTrue(SeriesCrossMatcher.matches(single, coAuthored))
        // A multi-author listing sharing NO author stays separate.
        assertFalse(
            SeriesCrossMatcher.matches(
                coAuthored,
                listing("Химеролог", "Шекли Роберт"),
            ),
        )
        // A true anthology (several distinct author strings) still merges only
        // through a shared author token - the conservative rule is unchanged.
        val anthology = listing(
            "Антология",
            "Бойер Ричард Л.",
            "Кристи Агата",
        )
        assertTrue(SeriesCrossMatcher.matches(anthology, listing("Антология", "Кристи Агата")))
        assertFalse(SeriesCrossMatcher.matches(anthology, listing("Антология", "Шекли Роберт")))
    }

    @Test
    fun nameMustMatchAfterNormalization() {
        assertFalse(
            SeriesCrossMatcher.matches(
                listing("Плоский мир", "Пратчетт Терри"),
                listing("Дискорид", "Пратчетт Терри"),
            ),
        )
        // ё/е unification and quote stripping.
        assertTrue(
            SeriesCrossMatcher.matches(
                listing("Ёжик-Ёж", "Иванов И."),
                listing("ежик еж", "Иванов И."),
            ),
        )
    }

    @Test
    fun missingAuthorsNeverMerge() {
        // Unverified stays separate: a side without authors cannot corroborate.
        assertFalse(
            SeriesCrossMatcher.matches(
                listing("Химеролог"),
                listing("Химеролог", "Сапфир Олег"),
            ),
        )
    }

    @Test
    fun initialsAreDroppedFromTokenSets() {
        // "Бойер Ричард Л." vs "Ричард Бойер": the initial "Л." corroborates
        // nothing but must not block the surname+given match either.
        assertTrue(
            SeriesCrossMatcher.matches(
                listing("Х", "Бойер Ричард Л."),
                listing("Х", "Ричард Бойер"),
            ),
        )
    }

    @Test
    fun positionLabelsParseForOrderingOnly() {
        assertEquals(1.0, SeriesCrossMatcher.parsePosition("1.")!!, 0.0001)
        assertEquals(4.1, SeriesCrossMatcher.parsePosition("4.1.")!!, 0.0001)
        assertEquals(1.5, SeriesCrossMatcher.parsePosition("1.5")!!, 0.0001)
        assertEquals(2.0, SeriesCrossMatcher.parsePosition("(2)")!!, 0.0001)
        assertEquals(13.1, SeriesCrossMatcher.parsePosition("13.1.")!!, 0.0001)
        assertNull(SeriesCrossMatcher.parsePosition(null))
        assertNull(SeriesCrossMatcher.parsePosition("бесконечность"))
    }
}