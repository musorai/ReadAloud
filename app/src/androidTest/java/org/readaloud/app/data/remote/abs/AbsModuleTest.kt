package org.readaloud.app.data.remote.abs

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.hilt.EntryPoint
import okhttp3.OkHttpClient
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Regression: the ABS Retrofit/AbsApi must run on the @AbsQualified client that
 * carries the auth interceptor, not the shared app client. A previous wiring
 * sent every ABS request without the Bearer header (401 loops against a real
 * server) because provideAbsRetrofit injected the unqualified client; MockWebServer
 * cannot catch that because it does not enforce auth, so the graph itself is
 * asserted here via an EntryPoint (test-class member injection proved unreliable
 * in this project's Hilt test setup).
 */
@HiltAndroidTest
class AbsModuleTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface AbsClientsEntryPoint {
        @AbsQualified
        fun absClient(): OkHttpClient

        fun sharedClient(): OkHttpClient
    }

    @Test
    fun absClientIsDistinctAndCarriesAuthInterceptor() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val entryPoint = EntryPointAccessors.fromApplication(context, AbsClientsEntryPoint::class.java)
        val absClient = entryPoint.absClient()
        val sharedClient = entryPoint.sharedClient()
        assertNotSame("ABS must not share the app OkHttpClient", sharedClient, absClient)
        assertTrue(
            "ABS client must carry the auth interceptor",
            absClient.interceptors.any { it is AbsAuthInterceptor },
        )
        assertFalse(
            "shared client must not carry the ABS auth interceptor",
            sharedClient.interceptors.any { it is AbsAuthInterceptor },
        )
    }
}