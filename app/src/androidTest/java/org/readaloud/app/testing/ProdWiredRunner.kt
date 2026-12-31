// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.testing

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.test.runner.AndroidJUnitRunner
import java.io.File
import org.readaloud.app.ReadAloudApplication

/**
 * The production-wired instrumentation route (D01.3,
 * DISCOVERY_SINGLE_RELEASE_E2E register "Harness" row - bounded foundation
 * slice). Unlike [HiltTestRunner], which swaps in `HiltTestApplication` so
 * the @TestInstallIn fake modules take over, this runner keeps the REAL
 * application: production `ReadAloudApplication`, the file-backed Room
 * database, the file-backed DataStore stores, every production provider
 * binding and the real persistent WorkManager. Nothing is replaced.
 *
 * ISOLATION (hard boundary): this runner is built only into the `-Pprodwired`
 * androidTest APK, whose app APK installs as the dedicated, test-only
 * application `org.readaloud.app.prodwire` (launcher label "ReadAloud
 * Prodwire") - a package that exists solely as this route's fixture and can
 * never hold real user data. [newApplication] REFUSES any other package
 * before touching anything: pointing this runner at a debug or release
 * install is a build/config error and fails the instrumentation loudly
 * instead of erasing someone's data. Default (`org.readaloud.app.debug`) and
 * release (`org.readaloud.app`) application IDs are untouched by the switch.
 *
 * RESET BOUNDARY (explicit, marker-based): the fixture data directories are
 * wiped exactly ONCE per fixture lifetime - on the first instrumented start
 * whose data dir carries no fixture marker (the normal case right after
 * `pm clear` or a fresh install). The marker lives in the data-dir ROOT
 * (outside every wiped directory), so afterwards NOTHING in this runner
 * resets again:
 *
 *  - an in-run process restart keeps its state (no re-wipe),
 *  - a relaunch through `am start` runs the real, uninstrumented app - no
 *    runner, no reset,
 *  - a follow-up instrumented run keeps the previous run's persisted state,
 *    which is exactly what the persistence-across-death/relaunch slices
 *    assert against.
 *
 * A FRESH fixture is an explicit operator action:
 * `adb shell pm clear org.readaloud.app.prodwire` (or uninstall + reinstall)
 * before the run. The production-wired cases never rely on a fresh state
 * (they create and clean their own rows), so they pass on a fresh fixture
 * and on a reused one.
 *
 * Scope honesty (the D01.3 acceptance line is NOT claimed by this slice):
 * this route does not prove external process death, PID exit/relaunch
 * recovery, worker re-execution after force-stop, or any live network
 * behaviour. It only proves that the real graph starts and that writes and
 * scheduling land in real files.
 *
 * This runner is never the manifest runner of the DEFAULT test APK (that
 * stays [HiltTestRunner], so every fake suite keeps its graph). It becomes
 * the runner of the androidTest APK built with `-Pprodwired` (the
 * `testInstrumentationRunner` switch in app/build.gradle.kts), whose
 * manifest runner args bake in a positive `package` filter for
 * `org.readaloud.app.prodwire` - the explicit `am instrument` command in
 * docs/e2e-testing.md therefore enumerates exactly the production-wired
 * classes; fake suites and every other androidTest class never execute
 * under it.
 */
class ProdWiredRunner : AndroidJUnitRunner() {

    override fun newApplication(
        cl: ClassLoader,
        className: String,
        context: Context,
    ): Application {
        resetFixtureOnce(context)
        return super.newApplication(cl, ReadAloudApplication::class.java.name, context)
    }

    /**
     * Resets the fixture data exactly once per fixture lifetime, after the
     * hard package guard passed. The guard runs FIRST: on any non-dedicated
     * package this throws before a single file is deleted.
     */
    private fun resetFixtureOnce(context: Context) {
        val packageName = context.packageName
        check(packageName == DEDICATED_PACKAGE) {
            "ProdWiredRunner refuses to run against '$packageName': it may only " +
                "instrument the dedicated fixture package '$DEDICATED_PACKAGE' " +
                "(the -Pprodwired app APK). That package holds no user data; any " +
                "other package might, so nothing is ever wiped there."
        }
        val dataDir = context.applicationInfo.dataDir ?: return
        val marker = File(dataDir, FIXTURE_MARKER)
        // The PRE-reset state is the authoritative fresh/reused label for
        // this invocation - captured before anything is created or deleted.
        val markerWasPresent = marker.exists()
        invocationFixtureState = if (markerWasPresent) FixtureState.REUSED else FixtureState.FRESH
        if (markerWasPresent) {
            Log.i(TAG, "Fixture already reset; keeping existing state (marker $marker) - " +
                "restart/relaunch persistence stays verifiable")
            return
        }
        for (name in WIPED_DIRECTORIES) {
            val dir = File(dataDir, name)
            if (!dir.exists()) continue
            // FAILS CLOSED: a partially deleted directory means the fixture is
            // NOT the fresh state the route promises - the marker must not be
            // written, the failure surfaces, and the next start re-attempts
            // the reset instead of building on a half-wiped fixture.
            check(dir.deleteRecursively()) {
                "Fixture reset could not delete $dir - refusing to mark the " +
                    "fixture fresh; the next instrumented start re-attempts the reset"
            }
            Log.i(TAG, "Fixture reset removed $dir")
        }
        marker.writeText(ROUTE_NAME)
        Log.i(TAG, "Fixture reset once for $packageName; marker $marker - " +
            "a fresh fixture is `adb shell pm clear $packageName`")
    }

    companion object {
        const val TAG = "ProdWiredRunner"

        /** The dedicated, test-only fixture package; mirrors the
         *  `-Pprodwired` applicationId in app/build.gradle.kts. */
        const val DEDICATED_PACKAGE = "org.readaloud.app.prodwire"

        /**
         * The fixture state of THIS instrumentation invocation, captured
         * BEFORE the reset decision: [FixtureState.FRESH] = the marker was
         * absent at process start (the one-time reset ran);
         * [FixtureState.REUSED] = the marker was already present (persisted
         * state kept). Null only before `newApplication` ran. Tests log THIS
         * value as their fresh/reused evidence - re-checking the marker after
         * Application creation would always see the freshly written marker
         * and mislabel a fresh launch.
         */
        internal var invocationFixtureState: FixtureState? = null
            private set

        internal enum class FixtureState { FRESH, REUSED }

        /**
         * The fixture marker, at the data-dir ROOT (outside every wiped
         * directory): present means the fixture was already reset at least
         * once (reused); absent means fresh. Internal so the production-wired
         * cases can log the fresh/reused distinction as run evidence.
         */
        internal const val FIXTURE_MARKER = ".prodwired-fixture"

        /** Value written into the marker (route bookkeeping in `adb shell ls`). */
        private const val ROUTE_NAME = "prodwired-d01.3"

        /** Room (`databases/`), DataStore (`files/datastore/`), WorkManager
         *  (`no_backup/androidx.work.workdb`) and every preference file live
         *  under these roots on a fresh install. */
        val WIPED_DIRECTORIES = listOf("databases", "shared_prefs", "files", "cache", "no_backup")
    }
}
