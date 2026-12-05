package org.readaloud.app.di

import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * Application-wide bindings. Real bindings (OkHttp, Retrofit, Room, DataStore) are added
 * in Phase 1 (local storage) and Phase 2 (networking) per IMPLEMENTATION_PLAN.md.
 */
@Module
@InstallIn(SingletonComponent::class)
object AppModule