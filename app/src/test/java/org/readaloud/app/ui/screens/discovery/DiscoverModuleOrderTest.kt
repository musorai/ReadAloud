// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.domain.model.BookSource

class DiscoverModuleOrderTest {

    private val phaseAKeys = listOf(
        "browse_by",
        "intent_tiles",
        "source_shelf",
        "collections_mosaics",
        "charts_glance",
        "new_releases",
    )

    private val allKeys = listOf(
        "browse_by",
        "genre_spotlight",
        "intent_tiles",
        "source_shelf",
        "collections_mosaics",
        "series_starters",
        "charts_glance",
        "people_spotlights",
        "new_releases",
        "follow_updates",
    )

    @Test
    fun phaseASevenFieldVisibilityUsesCanonicalOrderRegardlessOfFullFlag() {
        for (fullModulesEnabled in listOf(true, false)) {
            val visibility = ModuleVisibility(
                fullModulesEnabled = fullModulesEnabled,
                zeroSourcesEnabled = false,
                showGenre = false,
                showSeries = false,
                showPeople = false,
                showNewReleases = true,
                showFollows = false,
            )
            assertEquals(phaseAKeys, visibleLandingModuleKeys(visibility))
        }
    }

    @Test
    fun allFlagsTrueUseTheFullTenModuleOrder() {
        assertEquals(
            allKeys,
            visibleLandingModuleKeys(
                ModuleVisibility(
                    fullModulesEnabled = true,
                    zeroSourcesEnabled = false,
                    showGenre = true,
                    showSeries = true,
                    showPeople = true,
                    showNewReleases = true,
                    showFollows = true,
                ),
            ),
        )
    }

    @Test
    fun everyPartialPhaseBMaskIsOrderedAndSeparatesPortraitRails() {
        for (zeroSourcesEnabled in listOf(false, true)) {
            for (mask in 0 until 16) {
                val keys = visibleLandingModuleKeys(visibilityForMask(mask, zeroSourcesEnabled))
                assertEquals(allKeys.filter { it in keys }, keys)
                assertTrue(keys.all { it in allKeys })
                if (zeroSourcesEnabled) {
                    assertEquals(
                        if (mask and 8 != 0) listOf("browse_by", "follow_updates") else listOf("browse_by"),
                        keys,
                    )
                }
                assertFalse(keys.zipWithNext().any { (first, second) ->
                    first in PORTRAIT_RAIL_MODULE_KEYS && second in PORTRAIT_RAIL_MODULE_KEYS
                })
            }
        }
    }

    @Test
    fun zeroSourcesSuppressesPublicModulesButAllowsFollowUpdates() {
        for (showFollows in listOf(false, true)) {
            val visibility = ModuleVisibility(
                fullModulesEnabled = true,
                zeroSourcesEnabled = true,
                showGenre = true,
                showSeries = true,
                showPeople = true,
                showNewReleases = true,
                showFollows = showFollows,
            )
            assertEquals(
                if (showFollows) listOf("browse_by", "follow_updates") else listOf("browse_by"),
                visibleLandingModuleKeys(visibility),
            )
        }
    }

    @Test
    fun runtimeLabelsHandleEmptyMinuteAndHourDurations() {
        assertNull(runtimeLabelFor(null))
        assertNull(runtimeLabelFor(0L))
        assertNull(runtimeLabelFor(30_000L))
        assertEquals(RuntimeLabel(hours = 0, minutes = 1, isHours = false), runtimeLabelFor(60_000L))
        assertEquals(
            RuntimeLabel(hours = 8, minutes = 16, isHours = true),
            runtimeLabelFor(((8 * 60 + 16) * 60_000L)),
        )
    }

    @Test
    fun intentScopesUseOnlySourcesWithHonestMappings() {
        val enabled = listOf(
            BookSource.ABS_SERVER,
            BookSource.LIBRIVOX,
            BookSource.AKNINGA,
            BookSource.KNIGAVUHE,
            BookSource.LITRES,
        )
        assertEquals(
            listOf(BookSource.AKNINGA, BookSource.KNIGAVUHE),
            openClassicsSourcesFor(enabled),
        )
        assertEquals(
            listOf(BookSource.LIBRIVOX, BookSource.AKNINGA, BookSource.KNIGAVUHE),
            dramaComedySourcesFor(enabled),
        )
        assertEquals(
            listOf(BookSource.LIBRIVOX, BookSource.KNIGAVUHE),
            runtimeKnownSourcesFor(enabled),
        )
    }

    private fun visibilityForMask(mask: Int, zeroSourcesEnabled: Boolean) = ModuleVisibility(
        fullModulesEnabled = true,
        zeroSourcesEnabled = zeroSourcesEnabled,
        showGenre = mask and 1 != 0,
        showSeries = mask and 2 != 0,
        showPeople = mask and 4 != 0,
        showNewReleases = true,
        showFollows = mask and 8 != 0,
    )
}
