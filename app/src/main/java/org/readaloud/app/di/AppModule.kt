// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.di

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Application-wide bindings. Real bindings (OkHttp, Retrofit, Room, DataStore) are added
 * in Phase 1 (local storage) and Phase 2 (networking) per IMPLEMENTATION_PLAN.md.
 */
@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    /**
     * Application-scoped coroutine scope (review remediation plan F2.5):
     * outlives any service or screen, so teardown work (the exit position
     * save before the session holder clears) survives an imminent onDestroy.
     * Inject it with the [ApplicationScope] qualifier. Lives HERE, not in the
     * replaceable repository module: the test graph swaps that module out and
     * the long-lived PlaybackService must keep its scope binding.
     */
    @Provides
    @Singleton
    @ApplicationScope
    fun provideApplicationScope(): kotlinx.coroutines.CoroutineScope =
        kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default,
        )
}
