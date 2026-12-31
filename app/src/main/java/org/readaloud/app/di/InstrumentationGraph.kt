// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.di

import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.SettingsRepository

/**
 * The singleton graph's entry point: static access to the SAME bindings the
 * UI uses, for callers outside the injection graph.
 *
 * It exists for the production-wired instrumentation route (D01.3,
 * `ProdWiredRunner` - see docs/e2e-testing.md, "Production-wired suite"),
 * whose cases assert against the REAL production graph (file Room, file
 * DataStore, provider bindings, persistent WorkManager) and must therefore
 * reach its bindings directly. The D01.3 follow-on slices (outbound request
 * observation and process-death recovery) build on the same seam.
 *
 * It MUST live in the main source set: entry points are woven into the
 * generated component of their own compilation, and the androidTest APK
 * never repackages the app's classes - a test-source-set entry point would
 * not exist on the real application's component. Declaring it here changes
 * no runtime behavior: nothing in the app calls it; it only adds accessor
 * methods to the generated component.
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface InstrumentationGraph {

    fun database(): ReadAloudDatabase

    fun bookDao(): BookDao

    fun settingsRepository(): SettingsRepository

    fun bookRepository(): BookRepository
}
