package org.readaloud.app.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import org.readaloud.app.data.local.prefs.SettingsRepositoryImpl
import org.readaloud.app.data.local.prefs.secretsDataStore
import org.readaloud.app.data.local.prefs.settingsDataStore
import org.readaloud.app.domain.repository.SettingsRepository

@Module
@InstallIn(SingletonComponent::class)
object SettingsModule {

    @Provides
    @Singleton
    fun provideSettingsDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        context.settingsDataStore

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
        context.secretsDataStore
}