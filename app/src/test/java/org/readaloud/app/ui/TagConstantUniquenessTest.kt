// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.ui.components.InterestSheetTags
import org.readaloud.app.ui.screens.home.HomeTags

class TagConstantUniquenessTest {
    @Test
    fun productionTagConstantsAreGloballyUnique() {
        val declarations = discoverProductionTagObjects().flatMap { tagObject ->
            tagObject.constants.map { (field, value) -> Triple(value, tagObject.name, field) }
        }
        val duplicates = declarations.groupBy { it.first }
            .filterValues { declarationsForValue -> declarationsForValue.size > 1 }
            .mapValues { (_, declarationsForValue) ->
                declarationsForValue.map { "${it.second}.${it.third}" }
            }

        assertTrue("Production testTag values must be globally unique: $duplicates", duplicates.isEmpty())
    }

    @Test
    fun legacyHomeInterestAccessorsKeepCanonicalTagValues() {
        assertEquals(InterestSheetTags.SHEET, HomeTags.INTEREST_SHEET)
        assertEquals(InterestSheetTags.CHIP, HomeTags.INTEREST_CHIP)
        assertEquals(InterestSheetTags.SAVE, HomeTags.INTEREST_SAVE)
        assertEquals(InterestSheetTags.SKIP, HomeTags.INTEREST_SKIP)
    }
}
