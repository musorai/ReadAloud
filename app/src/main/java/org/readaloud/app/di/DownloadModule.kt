// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.di

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import org.readaloud.app.data.download.DownloadForegroundStarter
import org.readaloud.app.data.download.RealDownloadForegroundStarter
import javax.inject.Singleton

/**
 * Download-specific bindings. The instrumented-test graph swaps the repository
 * module out for fakes but leaves this module alone, so the download workers
 * keep every binding they need under the fakes.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class DownloadModule {

    @Binds
    @Singleton
    abstract fun bindDownloadForegroundStarter(impl: RealDownloadForegroundStarter): DownloadForegroundStarter
}
