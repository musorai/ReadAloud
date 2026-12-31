// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Effective discovery scope (unified catalogue design 4.1/4.3): the lenient
 * empty-list default migrates existing installs to "all enabled" without a
 * settings write, the legacy preferred source never becomes the only enabled
 * provider, ABS eligibility requires a configured server, and Knigavuhe is
 * OPT-IN (Knigavuhe provider design 2): the empty default never includes it.
 */
class DiscoveryScopeTest {

    private fun settings(
        enabled: List<String> = emptyList(),
        absUrl: String = "",
        preferredSource: SourcePreference = SourcePreference.AUTO,
    ) = AppSettings(
        enabledSources = enabled,
        absUrl = absUrl,
        absUsername = if (absUrl.isBlank()) "" else "reader",
        preferredSource = preferredSource,
    )

    @Test
    fun emptyListMeansEveryEligibleSourceEnabled() {
        // Empty list = all enabled; the unconfigured ABS stays ineligible and
        // the opt-in Knigavuhe never joins the default (review finding 6).
        val sources = DiscoveryScope.enabledSources(settings())
        assertEquals(
            (BookSource.entries - BookSource.ABS_SERVER - BookSource.KNIGAVUHE - BookSource.YANDEX_BOOKS - BookSource.LIBRO_FM - BookSource.LITRES - BookSource.YOUTUBE).toSet(),
            sources.toSet(),
        )
    }

    @Test
    fun absIsIneligibleWithoutAConfiguredServer() {
        val unconfigured = DiscoveryScope.enabledSources(settings())
        assertFalse(BookSource.ABS_SERVER in unconfigured)
        val configured = DiscoveryScope.enabledSources(settings(absUrl = "http://abs.example"))
        assertTrue(BookSource.ABS_SERVER in configured)
    }

    @Test
    fun explicitListIntersectsEnablement() {
        val sources = DiscoveryScope.enabledSources(settings(enabled = listOf("LIBRIVOX", "INTERNET_ARCHIVE")))
        assertEquals(listOf(BookSource.LIBRIVOX, BookSource.INTERNET_ARCHIVE), sources)
    }

    @Test
    fun legacyPreferredSourceNeverNarrowsTheScope() {
        // Design 4.3: migrate to the all-enabled scope; the legacy value is
        // decoded leniently but never converted into the only enabled provider.
        val sources = DiscoveryScope.enabledSources(
            settings(preferredSource = SourcePreference.AKNINGA, absUrl = "http://abs.example"),
        )
        assertEquals(
            (BookSource.entries - BookSource.KNIGAVUHE - BookSource.YANDEX_BOOKS - BookSource.LIBRO_FM - BookSource.LITRES - BookSource.YOUTUBE).toSet(),
            sources.toSet(),
        )
    }

    @Test
    fun firstEnabledFollowsEntryOrderAndNullWhenNone() {
        assertEquals(BookSource.LIBRIVOX, DiscoveryScope.firstEnabled(settings()))
        val iaOnly = DiscoveryScope.firstEnabled(settings(enabled = listOf("INTERNET_ARCHIVE")))
        assertEquals(BookSource.INTERNET_ARCHIVE, iaOnly)
        // A list naming only the unconfigured ABS source leaves zero eligible.
        assertNull(DiscoveryScope.firstEnabled(settings(enabled = listOf("ABS_SERVER"))))
    }

    @Test
    fun eligibleNamesDriveTheToggleCollapse() {
        val eligible = DiscoveryScope.eligibleNames(settings(absUrl = "http://abs.example"))
        assertEquals(
            (BookSource.entries - BookSource.KNIGAVUHE - BookSource.YANDEX_BOOKS - BookSource.LIBRO_FM - BookSource.LITRES - BookSource.YOUTUBE).map { it.name }.toSet(),
            eligible,
        )
        val withoutAbs = DiscoveryScope.eligibleNames(settings())
        assertFalse(BookSource.ABS_SERVER.name in withoutAbs)
    }

    @Test
    fun youtubeIsOptInOnly() {
        assertFalse(BookSource.YOUTUBE in DiscoveryScope.enabledSources(settings()))
        assertFalse(BookSource.YOUTUBE in DiscoveryScope.enabledSources(settings(absUrl = "http://abs.example")))
        assertEquals(
            listOf(BookSource.YOUTUBE),
            DiscoveryScope.enabledSources(settings(enabled = listOf(BookSource.YOUTUBE.name))),
        )
    }

    @Test
    fun knigavuheIsOptInOnly() {
        // Design 2: "disabled until the user opts in". The empty default never
        // includes it; an explicit list enables it.
        assertFalse(BookSource.KNIGAVUHE in DiscoveryScope.enabledSources(settings()))
        val enabled = DiscoveryScope.enabledSources(
            settings(enabled = listOf(BookSource.KNIGAVUHE.name)),
        )
        assertEquals(listOf(BookSource.KNIGAVUHE), enabled)
        // Alongside the default sources when listed with them.
        val both = DiscoveryScope.enabledSources(
            settings(enabled = listOf(BookSource.LIBRIVOX.name, BookSource.KNIGAVUHE.name)),
        )
        assertEquals(listOf(BookSource.LIBRIVOX, BookSource.KNIGAVUHE), both)
    }

    @Test
    fun libroFmIsOptInOnly() {
        // LIBROFM provider design 4: the same opt-in gate as Knigavuhe/Yandex -
        // the empty default never includes it; an explicit list enables it.
        assertFalse(BookSource.LIBRO_FM in DiscoveryScope.enabledSources(settings()))
        val enabled = DiscoveryScope.enabledSources(
            settings(enabled = listOf(BookSource.LIBRO_FM.name)),
        )
        assertEquals(listOf(BookSource.LIBRO_FM), enabled)
        // Entry order is preserved when listed alongside an earlier source.
        val both = DiscoveryScope.enabledSources(
            settings(enabled = listOf(BookSource.LIBRO_FM.name, BookSource.LIBRIVOX.name)),
        )
        assertEquals(listOf(BookSource.LIBRIVOX, BookSource.LIBRO_FM), both)
    }

    @Test
    fun litresIsOptInOnly() {
        // LITRES_PROVIDER_DESIGN 4: the same opt-in gate as
        // Knigavuhe/Yandex/libro.fm - the empty default never includes it;
        // an explicit list enables it; entry order is preserved.
        assertFalse(BookSource.LITRES in DiscoveryScope.enabledSources(settings()))
        val enabled = DiscoveryScope.enabledSources(
            settings(enabled = listOf(BookSource.LITRES.name)),
        )
        assertEquals(listOf(BookSource.LITRES), enabled)
        val both = DiscoveryScope.enabledSources(
            settings(enabled = listOf(BookSource.LITRES.name, BookSource.LIBRIVOX.name)),
        )
        assertEquals(listOf(BookSource.LIBRIVOX, BookSource.LITRES), both)
    }

    @Test
    fun defaultEnabledNamesExcludeOptInSources() {
        // The settings collapse condition (review finding 5): the default set
        // holds no opt-in source, so enabling Knigavuhe persists an explicit
        // list instead of collapsing back to empty.
        // With a configured server, ABS joins the default set; only the opt-in
        // source is excluded.
        val defaults = DiscoveryScope.defaultEnabledNames(settings(absUrl = "http://abs.example"))
        assertEquals(
            (BookSource.entries - BookSource.KNIGAVUHE - BookSource.YANDEX_BOOKS - BookSource.LIBRO_FM - BookSource.LITRES - BookSource.YOUTUBE).map { it.name }.toSet(),
            defaults,
        )
        val defaultsNoAbs = DiscoveryScope.defaultEnabledNames(settings())
        assertFalse(BookSource.ABS_SERVER.name in defaultsNoAbs)
        assertFalse(BookSource.KNIGAVUHE.name in defaultsNoAbs)
    }

    // --- D02 policy (plan "Discovery policy and provider evidence"): DEFAULT
    // and EXPLICIT decode separately, including EXPLICIT with zero members. ---

    @Test
    fun explicitEmptyMeansZeroSources() {
        // "Final provider switched off": EXPLICIT empty persists as the
        // all-off state - zero eligible sources, nothing enabled anywhere.
        val off = settings().copy(discoverySourceMode = DiscoverySourceMode.EXPLICIT)
        assertTrue(DiscoveryScope.enabledSources(off).isEmpty())
        assertNull(DiscoveryScope.firstEnabled(off))
        BookSource.entries.forEach { source ->
            assertFalse(DiscoveryScope.isEnabled(source, off))
        }
    }

    @Test
    fun legacyEmptyListWithoutModeKeepsTheLenientDefault() {
        // The absent legacy key decodes as DEFAULT: an empty list keeps the
        // historical "all default-enabled" meaning (D02 policy rows "Legacy
        // empty list with no mode" / "Fresh install").
        assertEquals(
            DiscoveryScope.enabledSources(settings().copy(discoverySourceMode = DiscoverySourceMode.DEFAULT)),
            DiscoveryScope.enabledSources(settings()),
        )
        assertTrue(DiscoveryScope.enabledSources(settings()).isNotEmpty())
    }

    @Test
    fun explicitNonEmptyListIsTheWholeTruth() {
        // A non-empty explicit list decodes identically under both modes -
        // the list itself decides, the opt-in/ABS gates still apply.
        for (mode in DiscoverySourceMode.entries) {
            val s = settings(enabled = listOf("LIBRIVOX")).copy(discoverySourceMode = mode)
            assertEquals(listOf(BookSource.LIBRIVOX), DiscoveryScope.enabledSources(s))
            val optIn = settings(enabled = listOf("KNIGAVUHE")).copy(discoverySourceMode = mode)
            assertEquals(listOf(BookSource.KNIGAVUHE), DiscoveryScope.enabledSources(optIn))
        }
    }

    @Test
    fun reEnablingOneProviderFromExplicitEmptyRestoresOnlyThatOne() {
        // "Only explicit re-enable ... changes this": re-enabling one provider
        // from the all-off state brings back exactly that provider.
        val off = settings().copy(discoverySourceMode = DiscoverySourceMode.EXPLICIT)
        val one = off.copy(enabledSources = listOf(BookSource.INTERNET_ARCHIVE.name))
        assertEquals(listOf(BookSource.INTERNET_ARCHIVE), DiscoveryScope.enabledSources(one))
    }

    @Test
    fun defaultEnabledNamesNeverInheritExplicitEmpty() {
        // The collapse rule reads the default set even from an EXPLICIT-empty
        // settings object: the forced-DEFAULT copy must not resolve to the
        // empty set (otherwise the first re-enable would collapse again).
        val off = settings().copy(discoverySourceMode = DiscoverySourceMode.EXPLICIT)
        assertEquals(
            DiscoveryScope.defaultEnabledNames(settings()),
            DiscoveryScope.defaultEnabledNames(off),
        )
        assertTrue(DiscoveryScope.defaultEnabledNames(off).isNotEmpty())
    }
}