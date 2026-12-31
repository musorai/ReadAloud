// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.data.local.prefs.DiscoveryProfileStore
import org.readaloud.app.domain.model.DiscoveryProfiles
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.testing.hasHomeShelf
import org.readaloud.app.testing.scrollToHomeShelf

@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
class DiscoveryProfilesE2ETest {
    @get:Rule(order = 0) val hiltRule = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()
    @Inject lateinit var store: DiscoveryProfileStore

    @Before
    fun setup() {
        hiltRule.inject()
        FakeHolder.reset()
        runBlocking { store.editProfiles { DiscoveryProfiles(pinnedIds = listOf("default-balanced")) } }
    }

    @After
    fun resetProfiles() = runBlocking { store.editProfiles { DiscoveryProfiles(pinnedIds = listOf("default-balanced")) } }

    @Test
    fun onlyPinnedProfilesAppearOnHome() {
        val ids = listOf("default-bestsellers", "default-new_releases")
        fun checkPins(pinned: Boolean) {
            compose.awaitTag("home.shelves")
            compose.waitUntil(5000) {
                compose.hasHomeShelf("DISCOVERY_PROFILE:default-balanced") &&
                    ids.all { compose.hasHomeShelf("DISCOVERY_PROFILE:$it") == pinned }
            }
            check(!compose.hasHomeShelf("RECENTLY_AVAILABLE"))
            for (market in listOf("GB", "US")) {
                check(!compose.hasHomeShelf("NATIVE_CHART:$market:AUDIBLE_BESTSELLERS"))
            }
        }
        checkPins(false)
        for (pin in listOf(true, false)) {
            compose.scrollToHomeShelf("manage_profiles")
            compose.onNodeWithTag("home.profiles").performClick()
            compose.awaitTag("profiles.new")
            for (id in ids) {
                val tag = "profiles.pin.$id"
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasTestTag(tag))
                compose.onNodeWithTag(tag).performScrollTo().performClick()
                compose.waitUntil(5000) { (id in runBlocking { store.profiles.first() }.pinnedIds) == pin }
            }
            compose.onNodeWithTag("nav.back").performClick()
            checkPins(pin)
        }
    }

    @Test
    fun topRatedIsEditableAndCanBePinnedWithSpecificSources() {
        runBlocking { store.editProfiles { DiscoveryProfiles.initial() } }
        compose.scrollToHomeShelf("manage_profiles")
        compose.onNodeWithTag("home.profiles").performClick()
        compose.awaitTag("profiles.edit.default-top_rated")
        compose.onNodeWithTag("profiles.edit.default-top_rated").performScrollTo().performClick()
        compose.awaitTag("profiles.name")
        compose.onNodeWithTag("profiles.rating.GOODREADS").performScrollTo().performClick()
        compose.onNodeWithTag("profiles.weight.0").assertDoesNotExist()
        compose.onNodeWithTag("profiles.save").performScrollTo().performClick()
        compose.awaitTag("profiles.new")
        val stored = runBlocking { store.profiles.first() }
        val top = stored.profiles.single { it.id == "default-top_rated" }
        assertEquals(setOf("APPLE_BOOKS", "AUDIBLE"), top.ratingProviders.map { it.name }.toSet())
        assertEquals(true, top.id in stored.pinnedIds)
    }

    @Test
    fun savesTemporaryPicksFilterAsAnIndependentProfile() {
        compose.scrollToHomeShelf("manage_profiles")
        compose.onNodeWithTag("home.profiles").performClick()
        compose.awaitTag("profiles.openPicks")
        compose.onNodeWithTag("profiles.openPicks").performClick()
        compose.awaitTag("picks.filter")
        compose.onNodeWithText(compose.activity.getString(org.readaloud.app.R.string.profile_sort_title)).performClick()
        compose.onNodeWithTag("picks.filter").performTextInput("Mara & tide")
        compose.onNodeWithText(compose.activity.getString(org.readaloud.app.R.string.picks_save_profile)).performClick()
        compose.awaitTag("profiles.name")
        compose.onNodeWithTag("profiles.save").performScrollTo().performClick()
        val profiles = runBlocking { store.profiles.first() }
        val saved = profiles.profiles.single { it.additionalTitleFilters.isNotEmpty() }
        assertEquals(listOf("Mara & tide"), saved.additionalTitleFilters)
        assertEquals(true, saved.sortByTitle)
        assertEquals(false, profiles.profiles.first().sortByTitle)
        assertEquals("", profiles.profiles.first().titleFilter)
    }

    @Test
    fun createPinAndOpenTheSameProfileFromHomeAndDiscover() {
        compose.scrollToHomeShelf("manage_profiles")
        compose.onNodeWithTag("home.profiles").performClick()
        compose.awaitTag("profiles.new")
        compose.onNodeWithTag("profiles.new").performClick()
        compose.awaitTag("profiles.name")
        compose.onNodeWithTag("profiles.name").performTextInput("English favourites")
        compose.onNodeWithTag("profiles.save").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("profiles.language.en").performScrollTo().performClick()
        compose.onNodeWithTag("profiles.language.en").performClick()
        compose.onNodeWithTag("profiles.save").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("profiles.language.en").performScrollTo().performClick()
        compose.onNodeWithTag("profiles.editor.pin").performScrollTo().performClick()
        compose.onNodeWithTag("profiles.save").performScrollTo().performClick()

        compose.awaitTag("profiles.new")
        val saved = runBlocking { store.profiles.first() }
        val id = saved.profiles.single { it.name == "English favourites" }.id
        assertEquals(listOf("default-balanced", id), saved.pinnedIds)
        assertEquals(listOf("en"), saved.profiles.single { it.id == id }.languages)
        compose.onNodeWithTag("nav.back").performClick()
        compose.onNodeWithTag("home.shelves").performScrollToNode(hasText("English favourites"))
        compose.onNodeWithTag("home.seeAll.DISCOVERY_PROFILE.$id").performClick()
        compose.onNodeWithText("English favourites").assertExists()

        compose.onNodeWithTag("nav.back").performClick()
        compose.scrollToHomeShelf("manage_profiles")
        compose.onNodeWithTag("home.profiles").performClick()
        compose.awaitTag("profiles.openPicks")
        compose.onNodeWithTag("profiles.openPicks").performClick()
        compose.awaitTag("picks.profile")
        compose.onNodeWithTag("picks.profile").performClick()
        compose.onNodeWithText("English favourites").performClick()
        compose.onNodeWithText("English favourites").assertExists()
        assertEquals(id, runBlocking { store.profiles.first().activeId })
    }
}
