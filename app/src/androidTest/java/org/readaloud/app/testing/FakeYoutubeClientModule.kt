// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.testing

import dagger.Module
import dagger.Provides
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import javax.inject.Singleton
import org.readaloud.app.data.remote.youtube.YouTubeHttpClient
import org.readaloud.app.di.YoutubeClientModule

/** Test override slot for YouTube's Hilt-provided HTTP client. */
object YoutubeTestClientHolder {
    @Volatile
    var client: YouTubeHttpClient? = null
}

@Module
@TestInstallIn(
    components = [SingletonComponent::class],
    replaces = [YoutubeClientModule::class],
)
object FakeYoutubeClientModule {
    @Provides
    @Singleton
    fun provideYoutubeHttpClient(): YouTubeHttpClient =
        YoutubeTestClientHolder.client ?: YouTubeHttpClient()
}
