// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.prodwire

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.EntryPointAccessors
import org.readaloud.app.ReadAloudApplication
import org.readaloud.app.di.InstrumentationGraph

/**
 * Access to the REAL production singleton graph while it runs under the
 * [org.readaloud.app.testing.ProdWiredRunner] route (D01.3 production-wired
 * foundation). The application is the un-replaced `ReadAloudApplication`
 * (@HiltAndroidApp), so this entry point reads the same graph the UI uses -
 * file Room database, file DataStore stores, production provider bindings,
 * real persistent WorkManager. No @TestInstallIn fake module is active on
 * this route (those apply only inside the HiltTestApplication graph the
 * default runner swaps in).
 *
 * Suite selection is structural, not assumed: the default APK's manifest
 * runner args exclude the [ProductionWired] classes, and the -Pprodwired
 * APK's runner args exclude every @HiltAndroidTest fake suite, so a class
 * here only ever executes under the runner that put the real application in
 * place. [requireProductionApplication] is therefore a hard precondition -
 * reaching it with any other application is a failure, never a skip and
 * never a pass against fakes.
 *
 * The entry point itself ([InstrumentationGraph]) is declared in the MAIN
 * source set: entry points are woven into the generated component of their
 * own compilation, and the androidTest APK never repackages the app's
 * classes, so a test-source-set entry point would never exist on the real
 * application's component.
 */
object ProdwiredGraph {

    /** Hard precondition: the production application must be in place. */
    fun requireProductionApplication() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        check(context is ReadAloudApplication) {
            "The production-wired route needs the real ReadAloudApplication " +
                "(the -Pprodwired APK + ProdWiredRunner, docs/e2e-testing.md); " +
                "the current application is ${context::class.java.name}, so the " +
                "production graph is not in place"
        }
    }

    fun fromContext(): InstrumentationGraph {
        requireProductionApplication()
        val context = ApplicationProvider.getApplicationContext<Context>()
        return EntryPointAccessors.fromApplication(context, InstrumentationGraph::class.java)
    }
}
