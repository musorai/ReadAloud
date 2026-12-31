// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.prefs

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ListeningCategory
import org.readaloud.app.testing.InMemoryPreferencesDataStore

/**
 * M29 (F3.10): the whole-list settings are read-modify-written inside ONE
 * `edit {}`, so quick successive/concurrent updates can no longer lose each
 * other's changes, and the source-toggle collapse rule survives the move.
 */
class SettingsRepositoryImplTest {

    private fun repository() = SettingsRepositoryImpl(InMemoryPreferencesDataStore())

    @Test
    fun disabledStorefrontsPersistSeparatelyFromTheGlobalSwitch() = runBlocking {
        val data = InMemoryPreferencesDataStore()
        val repo = SettingsRepositoryImpl(data)
        val audible = org.readaloud.app.domain.model.ExternalProviderId.AUDIBLE
        val apple = org.readaloud.app.domain.model.ExternalProviderId.APPLE_BOOKS
        repo.setSearchProvider(audible, false)
        repo.setSearchExternalServices(false)
        repo.setSearchExternalServices(true)
        assertEquals(setOf(apple), SettingsRepositoryImpl(data).settings.first().searchProviders)
        repo.setSearchProvider(apple, false)
        assertTrue(SettingsRepositoryImpl(data).settings.first().searchProviders.isEmpty())
        repo.setSearchProvider(audible, true)
        assertEquals(setOf(audible), SettingsRepositoryImpl(data).settings.first().searchProviders)
    }

    @Test
    fun concurrentLanguageTogglesAllSurvive() = runBlocking {
        val repository = repository()
        // Two rapid concurrent toggles: with a read-then-whole-write each
        // would clobber the other; with single-edit RMW both land.
        (1..2).map { index ->
            async(Dispatchers.IO) {
                if (index == 1) repository.addPreferredLanguage("en") else repository.addPreferredLanguage("ru")
            }
        }.awaitAll()
        assertEquals(setOf("en", "ru"), repository.settings.first().preferredLanguages.toSet())
    }

    @Test
    fun concurrentSeriesSkipsAllSurvive() = runBlocking {
        val repository = repository()
        (1..2).map { index ->
            async(Dispatchers.IO) { repository.addSkippedSeriesId("series-$index") }
        }.awaitAll()
        assertEquals(
            setOf("series-1", "series-2"),
            repository.settings.first().skippedSeriesIds.toSet(),
        )
    }

    @Test
    fun sourceToggleCollapsesToEmptyDefaultOnlyForTheExactDefaultSet() = runBlocking {
        val repository = repository()
        // Nothing stored: every public source is enabled by default. Toggling
        // LIBRIVOX off writes the explicit remaining list.
        repository.setSourceEnabled(BookSource.LIBRIVOX.name, enabled = false)
        assertEquals(
            setOf(BookSource.AKNINGA.name, BookSource.INTERNET_ARCHIVE.name),
            repository.settings.first().enabledSources.toSet(),
        )
        // Toggling it back on restores exactly the default set -> collapses to
        // the empty "all enabled" list.
        repository.setSourceEnabled(BookSource.LIBRIVOX.name, enabled = true)
        assertEquals(emptyList<String>(), repository.settings.first().enabledSources)

        // An opt-in source in the list never collapses away (review finding 5):
        // enabling Knigavuhe from the default writes the explicit list of
        // every enabled source plus the opt-in one, so the opt-in survives.
        repository.setSourceEnabled(BookSource.KNIGAVUHE.name, enabled = true)
        assertEquals(
            setOf(
                BookSource.LIBRIVOX.name, BookSource.AKNINGA.name,
                BookSource.INTERNET_ARCHIVE.name, BookSource.KNIGAVUHE.name,
            ),
            repository.settings.first().enabledSources.toSet(),
        )
        // Toggling a public source off keeps the opt-in listed.
        repository.setSourceEnabled(BookSource.LIBRIVOX.name, enabled = false)
        assertEquals(
            setOf(
                BookSource.AKNINGA.name, BookSource.INTERNET_ARCHIVE.name,
                BookSource.KNIGAVUHE.name,
            ),
            repository.settings.first().enabledSources.toSet(),
        )
    }

    @Test
    fun legacyNewReleasesSlotNoLongerConsumesAReorderStep() = runBlocking {
        val repository = repository()
        repository.setShelfOrder(listOf("SAVED_SEARCH", "RECENTLY_AVAILABLE", "RECOMMENDED", "POPULAR"))
        assertEquals(listOf("SAVED_SEARCH", "RECOMMENDED", "POPULAR"), repository.settings.first().shelfOrder)
        repository.moveShelf("RECOMMENDED", up = true)
        assertEquals(listOf("RECOMMENDED", "SAVED_SEARCH", "POPULAR"), repository.settings.first().shelfOrder)
    }

    @Test
    fun shelfMovePersistsInsideOneEdit() = runBlocking {
        val repository = repository()
        // Default order (discovery design 1): CL, REC, POPULAR, CS, SS, EG.
        // The decode also applies the idempotent POPULAR migration to every
        // explicit order.
        repository.moveShelf("EXPLORE_GENRES", up = true)
        assertEquals(
            listOf("CONTINUE_LISTENING", "RECOMMENDED", "POPULAR", "CONTINUE_SERIES", "EXPLORE_GENRES", "SAVED_SEARCH"),
            repository.settings.first().shelfOrder,
        )
        repository.moveShelf("CONTINUE_LISTENING", up = false)
        assertEquals(
            listOf("RECOMMENDED", "CONTINUE_LISTENING", "POPULAR", "CONTINUE_SERIES", "EXPLORE_GENRES", "SAVED_SEARCH"),
            repository.settings.first().shelfOrder,
        )
    }

    @Test
    fun clearAbsConnectionClearsEverythingInOneEdit() = runBlocking {
        val repository = repository()
        repository.setAbsLibrarySelection("lib1", "fol1")
        repository.setDownloadDestination(org.readaloud.app.domain.model.DownloadDestination.BOTH)
        repository.setRememberDownloadDestination(true)

        repository.clearAbsConnection()

        val settings = repository.settings.first()
        assertEquals("", settings.absUrl)
        assertEquals("", settings.absLibraryId)
        assertEquals("", settings.absFolderId)
        assertEquals(org.readaloud.app.domain.model.DownloadDestination.ASK, settings.downloadDestination)
        assertEquals(false, settings.rememberDownloadDestination)
    }

    // --- Discovery personalization settings (discovery design "Settings and
    // migration"): documented defaults for installs that predate the feature,
    // single-edit persistence, and a re-decode that mirrors a restart. ---

    @Test
    fun discoverySettingsCarryDocumentedDefaults() = runBlocking {
        val settings = repository().settings.first()
        assertTrue(settings.discoveryInterestGenreIds.isEmpty())
        assertEquals(false, settings.discoveryInterestSetupDone)
        assertEquals(false, settings.includeExternalInRecommendations)
        assertEquals(true, settings.searchExternalServices)
        assertEquals(false, settings.externalSearchDisclosureSeen)
        assertEquals("AUTO", settings.discoveryStorefront)
    }

    @Test
    fun discoverySettingsPersistThroughRestartDecode() = runBlocking {
        val store = org.readaloud.app.testing.InMemoryPreferencesDataStore()
        val writer = SettingsRepositoryImpl(store)
        writer.setDiscoveryInterestGenreIds(listOf("fantasy_scifi", "detective_thriller"))
        writer.setDiscoveryInterestSetupDone(true)
        writer.setIncludeExternalInRecommendations(true)
        writer.setSearchExternalServices(false)
        writer.setExternalSearchDisclosureSeen(true)
        writer.setDiscoveryStorefront("US")

        // A fresh repository over the SAME store = a process restart: the
        // values decode back with the stored, not the default, meanings.
        val restarted = SettingsRepositoryImpl(store)
        val settings = restarted.settings.first()
        assertEquals(listOf("fantasy_scifi", "detective_thriller"), settings.discoveryInterestGenreIds)
        assertEquals(true, settings.discoveryInterestSetupDone)
        assertEquals(true, settings.includeExternalInRecommendations)
        assertEquals(false, settings.searchExternalServices)
        assertEquals(true, settings.externalSearchDisclosureSeen)
        assertEquals("US", settings.discoveryStorefront)
    }

    // --- D02 source-scope policy (plan "Discovery policy and provider
    // evidence"): the final provider switched off persists EXPLICIT empty
    // across restart; re-enabling one restores only that one; the legacy
    // absent-key decode stays the lenient default. ---

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun lastProviderOffPersistsExplicitEmptyAcrossRestart() = runBlocking {
        val file = temp.root.resolve("settings.preferences_pb")
        suspend fun readWithNewStore(disableSources: Boolean): org.readaloud.app.domain.model.AppSettings {
            val job = Job()
            val repository = SettingsRepositoryImpl(
                PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { file },
            )
            return try {
                if (disableSources) {
                    listOf(BookSource.LIBRIVOX, BookSource.INTERNET_ARCHIVE, BookSource.AKNINGA)
                        .forEach { repository.setSourceEnabled(it.name, enabled = false) }
                }
                repository.settings.first()
            } finally {
                job.cancelAndJoin()
            }
        }

        val beforeRestart = readWithNewStore(disableSources = true)
        val afterRestart = readWithNewStore(disableSources = false)
        assertEquals(beforeRestart, afterRestart)
        assertEquals(org.readaloud.app.domain.model.DiscoverySourceMode.EXPLICIT, afterRestart.discoverySourceMode)
        assertTrue(afterRestart.enabledSources.isEmpty())
        assertTrue(org.readaloud.app.domain.model.DiscoveryScope.enabledSources(afterRestart).isEmpty())
    }

    @Test
    fun priorityOrdersPersistIndependentlyAcrossRestart() = runBlocking {
        val file = temp.root.resolve("priority.preferences_pb")
        suspend fun withStore(action: suspend (SettingsRepositoryImpl) -> Unit) {
            val job = Job()
            val repository = SettingsRepositoryImpl(
                PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { file },
            )
            try {
                action(repository)
            } finally {
                job.cancelAndJoin()
            }
        }

        withStore { repository ->
            repository.moveSourcePriority(ListeningCategory.FREE, null, -2)
            repository.moveSourcePriority(ListeningCategory.FREE, BookSource.INTERNET_ARCHIVE, -1)
        }
        withStore { repository ->
            val settings = repository.settings.first()
            val priority = settings.sourcePriority
            assertEquals(ListeningCategory.FREE, priority.categories.first())
            assertEquals(BookSource.INTERNET_ARCHIVE, priority.providersIn(ListeningCategory.FREE).first())
            assertEquals(BookSource.LIBRIVOX, priority.providersIn(ListeningCategory.DOWNLOADS).first())
            assertTrue(settings.enabledSources.isEmpty())
        }
    }

    @Test
    fun sourceTogglePreservesDisconnectedAudiobookshelfChoice() = runBlocking {
        val repository = repository()
        repository.setEnabledSources(listOf(BookSource.ABS_SERVER.name, BookSource.LIBRIVOX.name))
        repository.setSourceEnabled(BookSource.LIBRIVOX.name, false)
        val settings = repository.settings.first()
        assertEquals(listOf(BookSource.ABS_SERVER.name), settings.enabledSources)
        val scope = org.readaloud.app.domain.model.DiscoveryScope
        assertTrue(scope.enabledSources(settings).isEmpty())
        assertEquals(
            listOf(BookSource.ABS_SERVER),
            scope.enabledSources(settings.copy(absUrl = "http://example", absUsername = "reader")),
        )
    }

    @Test
    fun reEnablingOneProviderFromExplicitEmptyRestoresOnlyThatOne() = runBlocking {
        val store = org.readaloud.app.testing.InMemoryPreferencesDataStore()
        val repository = SettingsRepositoryImpl(store)
        repository.setSourceEnabled(BookSource.LIBRIVOX.name, enabled = false)
        repository.setSourceEnabled(BookSource.INTERNET_ARCHIVE.name, enabled = false)
        repository.setSourceEnabled(BookSource.AKNINGA.name, enabled = false)
        // Explicit re-enable: exactly one provider comes back - never the
        // whole default set.
        repository.setSourceEnabled(BookSource.INTERNET_ARCHIVE.name, enabled = true)
        val settings = repository.settings.first()
        assertEquals(listOf(BookSource.INTERNET_ARCHIVE.name), settings.enabledSources)
        assertEquals(
            listOf(BookSource.INTERNET_ARCHIVE),
            org.readaloud.app.domain.model.DiscoveryScope.enabledSources(settings),
        )
        // And it decodes the same way after a restart.
        val restarted = SettingsRepositoryImpl(store).settings.first()
        assertEquals(
            listOf(BookSource.INTERNET_ARCHIVE),
            org.readaloud.app.domain.model.DiscoveryScope.enabledSources(restarted),
        )
    }

    @Test
    fun restoringTheExactDefaultSetCollapsesToLegacyDefault() = runBlocking {
        val store = org.readaloud.app.testing.InMemoryPreferencesDataStore()
        val repository = SettingsRepositoryImpl(store)
        repository.setSourceEnabled(BookSource.LIBRIVOX.name, enabled = false)
        repository.setSourceEnabled(BookSource.INTERNET_ARCHIVE.name, enabled = false)
        repository.setSourceEnabled(BookSource.AKNINGA.name, enabled = false)
        // Re-enable each default source; the exact default set collapses back
        // to the legacy DEFAULT empty list (mode marker returns to DEFAULT).
        repository.setSourceEnabled(BookSource.LIBRIVOX.name, enabled = true)
        repository.setSourceEnabled(BookSource.INTERNET_ARCHIVE.name, enabled = true)
        repository.setSourceEnabled(BookSource.AKNINGA.name, enabled = true)
        val restored = repository.settings.first()
        assertTrue(restored.enabledSources.isEmpty())
        assertEquals(
            org.readaloud.app.domain.model.DiscoverySourceMode.DEFAULT,
            restored.discoverySourceMode,
        )
        assertEquals(
            org.readaloud.app.domain.model.DiscoveryScope.defaultEnabledNames(restored),
            org.readaloud.app.domain.model.DiscoveryScope.enabledSources(restored).map { it.name }.toSet(),
        )
    }

    @Test
    fun legacyStoreWithoutModeKeyDecodesAsDefaults() = runBlocking {
        // An install that predates the mode key: the stored list (or its
        // absence) alone decides, exactly as before D02.
        val legacyEmpty = androidx.datastore.preferences.core.mutablePreferencesOf(
            androidx.datastore.preferences.core.stringPreferencesKey("enabled_sources") to "",
        )
        val emptySettings = SettingsRepositoryImpl(
            org.readaloud.app.testing.InMemoryPreferencesDataStore(legacyEmpty),
        ).settings.first()
        assertEquals(
            org.readaloud.app.domain.model.DiscoverySourceMode.DEFAULT,
            emptySettings.discoverySourceMode,
        )
        assertEquals(
            org.readaloud.app.domain.model.DiscoveryScope.defaultEnabledNames(emptySettings),
            org.readaloud.app.domain.model.DiscoveryScope.enabledSources(emptySettings).map { it.name }.toSet(),
        )
        // A nonempty legacy allowlist is preserved verbatim (policy row
        // "Legacy nonempty list or explicit disables").
        val legacyNonEmpty = androidx.datastore.preferences.core.mutablePreferencesOf(
            androidx.datastore.preferences.core.stringPreferencesKey("enabled_sources") to "LIBRIVOX,KNIGAVUHE",
        )
        val nonEmptySettings = SettingsRepositoryImpl(
            org.readaloud.app.testing.InMemoryPreferencesDataStore(legacyNonEmpty),
        ).settings.first()
        assertEquals(
            listOf(BookSource.LIBRIVOX.name, BookSource.KNIGAVUHE.name),
            nonEmptySettings.enabledSources,
        )
        assertEquals(
            listOf(BookSource.LIBRIVOX, BookSource.KNIGAVUHE),
            org.readaloud.app.domain.model.DiscoveryScope.enabledSources(nonEmptySettings),
        )
    }
    @Test
    fun youtubeCopyToServerDefaultsOffAndPersistsToggle() = runBlocking {
        val data = InMemoryPreferencesDataStore()
        val repo = SettingsRepositoryImpl(data)
        assertEquals(false, repo.settings.first().youtubeCopyToServerEnabled)
        repo.setYoutubeCopyToServerEnabled(true)
        assertEquals(true, repo.settings.first().youtubeCopyToServerEnabled)
        assertEquals(true, SettingsRepositoryImpl(data).settings.first().youtubeCopyToServerEnabled)
        repo.setYoutubeCopyToServerEnabled(false)
        assertEquals(false, repo.settings.first().youtubeCopyToServerEnabled)
    }
}
