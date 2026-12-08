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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.readaloud.app.data.local.prefs.updatePrefsDataStore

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

@Module
@InstallIn(SingletonComponent::class)
object UpdatesModule {

    @Provides
    @Singleton
    @UpdatesDataStore
    fun provideUpdatesDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        context.updatePrefsDataStore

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
