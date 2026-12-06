package org.readaloud.app.di

import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import org.readaloud.app.data.remote.RetryInterceptor
import org.readaloud.app.data.remote.internetarchive.InternetArchiveApi
import org.readaloud.app.data.remote.librivox.LibriVoxApi
import retrofit2.Retrofit
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    private const val LIBRIVOX_BASE_URL = "https://librivox.org/api/feed/"
    private const val INTERNET_ARCHIVE_BASE_URL = "https://archive.org/"
    private const val OPEN_LIBRARY_BASE_URL = "https://openlibrary.org/"
    private const val USER_AGENT = "ReadAloud/0.1 (personal audiobook app)"

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
    }

    @Provides
    @Singleton
    fun provideOkHttp(): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(RetryInterceptor())
        .addInterceptor { chain ->
            val request = chain.request().newBuilder()
                .header("User-Agent", USER_AGENT)
                .build()
            chain.proceed(request)
        }
        .addInterceptor(HttpLoggingInterceptor().apply {
            level = HttpLoggingInterceptor.Level.BASIC
        })
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    @Provides
    @Singleton
    fun provideLibriVoxApi(client: OkHttpClient, json: Json): LibriVoxApi =
        Retrofit.Builder()
            .baseUrl(LIBRIVOX_BASE_URL)
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(LibriVoxApi::class.java)

    @Provides
    @Singleton
    fun provideOpenLibraryApi(client: OkHttpClient, json: Json):
        org.readaloud.app.data.remote.enrichment.OpenLibraryApi =
        Retrofit.Builder()
            .baseUrl(OPEN_LIBRARY_BASE_URL)
            .client(client) // shared client carries the descriptive User-Agent + 429/5xx retry
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(org.readaloud.app.data.remote.enrichment.OpenLibraryApi::class.java)

    @Provides
    @Singleton
    fun provideInternetArchiveApi(client: OkHttpClient, json: Json): InternetArchiveApi =
        Retrofit.Builder()
            .baseUrl(INTERNET_ARCHIVE_BASE_URL)
            .client(client) // shared client carries the descriptive User-Agent + 429/5xx retry
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(InternetArchiveApi::class.java)
}