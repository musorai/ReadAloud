// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.prodwire

import android.util.Log
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkManager
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.data.local.prefs.SettingsRepositoryImpl
import org.readaloud.app.testing.ProdWiredRunner
import org.readaloud.app.ui.navigation.Screen

/**
 * D01.3 production-wired foundation, part 1 of 3: REAL app startup.
 *
 * Runs only under ProdWiredRunner (see [ProdwiredGraph]); the compose rule
 * launches the production `MainActivity` (@AndroidEntryPoint) on top of the
 * un-replaced `ReadAloudApplication`, so the startup path exercised here is
 * the one a user's launcher takes: eager session bootstraps, the periodic
 * updates-scan schedule, the digest re-sync, the download reconciler and the
 * cache-limit enforcement all run as in production, on file-backed stores.
 *
 * Scope: this proves startup and the production bindings only. It does NOT
 * assert discovery feed content (network-dependent - the live-network register
 * is a separate slice), and it does NOT prove process death or relaunch
 * recovery (also a separate D01.3 slice). The UI depth here is deliberately
 * the shell (bottom navigation tags); screen-by-screen depth belongs to the
 * D01.1 inventory.
 */
@RunWith(AndroidJUnit4::class)
@ProductionWired
class ProductionStartupTest {

    @get:Rule
    val composeRule = createAndroidComposeRule(MainActivity::class.java)

    @Before
    fun requireProductionApplication() {
        ProdwiredGraph.requireProductionApplication()
        // Fresh/reused fixture evidence: the label comes from the runner's
        // CAPTURED PRE-RESET STATE, not from a marker re-check - the runner
        // writes the marker during Application creation, so by test time a
        // genuinely fresh launch already carries the marker and a re-check
        // would mislabel it as reused. FRESH = this invocation's one-time
        // reset ran (the case in which Application-onCreate startup evidence
        // - first periodic schedule, first store creation - is verified from
        // scratch, after the coordinator cleared the dedicated fixture);
        // REUSED = the persisted-state path the later D01.3 slices assert.
        val state = checkNotNull(ProdWiredRunner.invocationFixtureState) {
            "ProdWiredRunner did not capture the fixture state for this invocation"
        }
        Log.i("ProdwireStartup", "Fixture is $state (captured by the runner before its reset)")
    }

    /** The real MainActivity reaches RESUMED and renders the app shell. */
    @Test
    fun realMainActivityReachesResumedHome() {
        assertTrue(
            "The production MainActivity did not reach RESUMED " +
                "(state=${composeRule.activity.lifecycle.currentState})",
            composeRule.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED),
        )
        composeRule.onNodeWithTag("nav.${Screen.Home.route}").assertExists()
        composeRule.onNodeWithTag("nav.${Screen.Search.route}").assertExists()
        composeRule.onNodeWithTag("nav.${Screen.Library.route}").assertExists()
    }

    /**
     * The bindings are the production ones: the application class is the
     * @HiltAndroidApp `ReadAloudApplication` (so no @TestInstallIn fake module
     * is active - Hilt's test modules exist only in the HiltTestApplication
     * graph), the settings binding is the file-backed `SettingsRepositoryImpl`
     * (the fake suites bind an in-memory fake here), and the real on-demand
     * WorkManager initialization of `ReadAloudApplication` resolves a
     * WorkManager instance without any test init helper.
     */
    @Test
    fun theProductionBindingsStayInPlace() {
        val graph = ProdwiredGraph.fromContext()
        assertTrue(
            "The settings binding was replaced - not the production graph",
            graph.settingsRepository() is SettingsRepositoryImpl,
        )
        // Production on-demand init (Configuration.Provider on the real
        // application): resolves the persistent WorkManager. Under the fake
        // suites there is no WorkManager at all without WorkManagerTestRule.
        WorkManager.getInstance(composeRule.activity.applicationContext)
    }
}
