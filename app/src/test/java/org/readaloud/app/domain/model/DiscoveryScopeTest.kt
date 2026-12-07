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
 * provider, and ABS eligibility requires a configured server.
 */
class DiscoveryScopeTest {

    private fun settings(
        enabled: List<String> = emptyList(),
        absUrl: String = "",
        preferredSource: SourcePreference = SourcePreference.AUTO,
    ) = AppSettings(
        enabledSources = enabled,
        absUrl = absUrl,
        preferredSource = preferredSource,
    )

    @Test
    fun emptyListMeansEveryEligibleSourceEnabled() {
        // Empty list = all enabled; the unconfigured ABS stays ineligible.
        val sources = DiscoveryScope.enabledSources(settings())
        assertEquals(
            (BookSource.entries - BookSource.ABS_SERVER).toSet(),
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
        assertEquals(BookSource.entries.toSet(), sources.toSet())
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
        assertEquals(BookSource.entries.map { it.name }.toSet(), eligible)
        val withoutAbs = DiscoveryScope.eligibleNames(settings())
        assertFalse(BookSource.ABS_SERVER.name in withoutAbs)
    }
}