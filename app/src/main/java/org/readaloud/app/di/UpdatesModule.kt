package org.readaloud.app.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Qualifier
import javax.inject.Singleton
import org.readaloud.app.data.local.prefs.updatePrefsDataStore

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class UpdatesDataStore

@Module
@InstallIn(SingletonComponent::class)
object UpdatesModule {

    @Provides
    @Singleton
    @UpdatesDataStore
    fun provideUpdatesDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        context.updatePrefsDataStore
}