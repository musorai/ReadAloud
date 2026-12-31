// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.di

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import org.readaloud.app.data.remote.youtube.YouTubeHttpClient

/**
 * Bound in a module (rather than bare `@Inject constructor`) so instrumented
 * tests can `@TestInstallIn(replaces = ...)` a fake-gateway `YouTubeHttpClient`
 * without touching NPE statics or live YouTube.
 */
@Module
@InstallIn(SingletonComponent::class)
object YoutubeClientModule {
    @Provides
    @Singleton
    fun provideYoutubeHttpClient(): YouTubeHttpClient = YouTubeHttpClient()
}
