// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class UpdatesDataStore

/**
 * The scope the digest schedule works on (H22). Its own qualifier - not the
 * application scope - so tests can cancel and join it in isolation without
 * touching anything else that runs on an application-wide scope.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class DigestSchedulerScope

/**
 * Dedicated store for the updates scan baseline (plan Task 15.3). Kept out of
 * the settings store: the baseline is scan machinery, not a user preference.
 * Created by the factory with the M31 corruption handler (plan F3.10); the
 * file name matches the old delegate default.
 */
@Module
@InstallIn(SingletonComponent::class)
object UpdatesModule {

    @Provides
    @Singleton
    @UpdatesDataStore
    fun provideUpdatesDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            produceFile = { File(context.filesDir, "datastore/update_prefs.preferences_pb") },
        )

    @Provides
    @Singleton
    @DigestSchedulerScope
    fun provideDigestSchedulerScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Provides
    @Singleton
    fun provideNotificationPermission(
        impl: org.readaloud.app.data.notifications.AndroidNotificationPermission,
    ): org.readaloud.app.data.notifications.NotificationPermission = impl
}
