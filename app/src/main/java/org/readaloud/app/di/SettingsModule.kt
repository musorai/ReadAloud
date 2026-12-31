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
import javax.inject.Singleton
import org.readaloud.app.data.local.prefs.SettingsRepositoryImpl
import org.readaloud.app.domain.repository.SettingsRepository

@Module
@InstallIn(SingletonComponent::class)
object SettingsModule {

    /**
     * The stores are created by the factory (not the `preferencesDataStore`
     * delegate) so every one carries the M31 corruption handler (plan F3.10):
     * a corrupt file degrades to empty preferences instead of crashing every
     * reader. File names match the old delegate defaults exactly, so existing
     * installs keep their data.
     */
    private fun Context.preferencesStore(name: String): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            produceFile = { File(filesDir, "datastore/$name.preferences_pb") },
        )

    @Provides
    @Singleton
    fun provideSettingsDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        context.preferencesStore("settings")

    @Provides
    @Singleton
    fun provideSettingsRepository(dataStore: DataStore<Preferences>): SettingsRepository =
        SettingsRepositoryImpl(dataStore)

    @Provides
    @Singleton
    fun provideSecretCipher(): org.readaloud.app.data.local.prefs.SecretCipher =
        org.readaloud.app.data.local.prefs.AndroidSecretCipher()

    @Provides
    @Singleton
    @SecretsDataStore
    fun provideSecretsDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        context.preferencesStore("secrets")
}
