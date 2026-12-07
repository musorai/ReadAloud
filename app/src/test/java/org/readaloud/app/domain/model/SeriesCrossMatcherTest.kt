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
        // The akniga Химеролог listing is a multi-author anthology; the
        // Knigavuhe cycle shares its first author.
        val anthology = listing(
            "Химеролог",
            "Сапфир Олег, Альтергот Марк",
            "Бойер Ричард Л.",
            "Кристи Агата",
        )
        val single = listing("Химеролог", "Олег Сапфир, Марк Альтергот")
        assertTrue(SeriesCrossMatcher.matches(anthology, single))
        assertTrue(SeriesCrossMatcher.matches(single, anthology))
        // An anthology sharing NO author stays separate.
        assertFalse(
            SeriesCrossMatcher.matches(
                anthology,
                listing("Химеролог", "Шекли Роберт"),
            ),
        )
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