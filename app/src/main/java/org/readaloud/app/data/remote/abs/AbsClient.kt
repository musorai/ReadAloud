package org.readaloud.app.data.remote.abs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.IOException
import org.readaloud.app.data.local.prefs.SecureSecretStore
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.HttpException

class AbsAuthException : Exception("Audiobookshelf rejected the credentials")
class AbsUnreachableException : Exception("Audiobookshelf server unreachable", )

/**
 * Facade over [AbsApi]: normalizes the user-entered base URL, attaches auth with
 * one silent re-login on 401 (the server has no refresh tokens, so the password
 * is kept in [SecureSecretStore]).
 */
@Singleton
class AbsClient @Inject constructor(
    private val api: AbsApi,
    private val json: Json,
    private val dataStore: DataStore<Preferences>,
    private val tokenHolder: AbsTokenHolder,
    private val secretStore: SecureSecretStore,
) {
    suspend fun configuredUrl(): String = dataStore.data.first()[KEY_ABS_URL] ?: ""

    suspend fun baseUrl(): String = normalize(configuredUrl())

    fun normalize(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return ""
        val withScheme = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "http://$trimmed"
        }
        return if (withScheme.endsWith("/")) withScheme else "$withScheme/"
    }

    suspend fun fileUrl(itemId: String, ino: Long): String =
        baseUrl() + "api/items/$itemId/file/$ino"

    suspend fun coverUrl(itemId: String): String = baseUrl() + "api/items/$itemId/cover"

    suspend fun login(url: String, username: String, password: String): String {
        val base = normalize(url)
        val response = api.login(
            base + "login",
            AbsLoginRequest(username = username, password = password),
        )
        run {
            if (!response.isSuccessful()) {
                if (response.code() == 401 || response.code() == 403) throw AbsAuthException()
                throw AbsUnreachableException()
            }
            val parsed = json.decodeFromString<AbsLoginResponse>(response.body()?.string().orEmpty())
            val token = parsed.user?.token ?: throw AbsAuthException()
            tokenHolder.set(token)
            dataStore.edit { prefs ->
                prefs[KEY_ABS_URL] = url.trim()
                prefs[KEY_TOKEN] = token
            }
            secretStore.saveSecret(password)
            return token
        }
    }

    suspend fun storedPassword(): String? = secretStore.readSecret()

    suspend fun libraries(): AbsLibrariesResponse = withAuthRetry { base ->
        api.libraries(base + "api/libraries")
    }

    suspend fun items(
        libraryId: String,
        page: Int,
        limit: Int,
        sort: String,
        sortDesc: Boolean,
        filter: String? = null,
    ): AbsItemsResponse = withAuthRetry { base ->
        // The server reads `desc` ('1'/'0'), NOT `sortDesc`; sending sortDesc is
        // silently ignored and the sort direction stays ascending (v0.0.13 fix).
        // `filter` uses the server's dot syntax (verified 2026-12-06):
        // filter=authors.<id>, series.<id>, narrators.<name>, genres.<genre>.
        val filterPart = if (filter != null) "&filter=${filter.encodeUrlComponent()}" else ""
        api.items(
            base + "api/libraries/$libraryId/items?limit=$limit&page=$page&sort=$sort&desc=${if (sortDesc) 1 else 0}$filterPart",
        )
    }

    suspend fun search(libraryId: String, query: String): AbsSearchResponse = withAuthRetry { base ->
        api.search(base + "api/libraries/$libraryId/search?q=${query.encodeUrlComponent()}")
    }

    suspend fun item(itemId: String): AbsItem = withAuthRetry { base ->
        api.item(base + "api/items/$itemId")
    }

    /**
     * Phase 12/13 reuse surface (plan Task 10.7): the server computes these;
     * the client never reimplements shelf logic, series ordering, or filter
     * vocabularies. All verified against ABS v2.38.0 on 2026-12-06.
     */
    suspend fun personalizedShelves(libraryId: String): List<AbsShelf> = withAuthRetry { base ->
        api.personalized(base + "api/libraries/$libraryId/personalized")
    }

    suspend fun series(libraryId: String, page: Int = 0, limit: Int = 20): AbsSeriesListResponse =
        withAuthRetry { base ->
            api.series(base + "api/libraries/$libraryId/series?limit=$limit&page=$page")
        }

    suspend fun filterData(libraryId: String): AbsFilterData = withAuthRetry { base ->
        api.filterData(base + "api/libraries/$libraryId/filterdata")
    }

    suspend fun itemsInProgress(): AbsItemsInProgress = withAuthRetry { base ->
        api.itemsInProgress(base + "api/me/items-in-progress")
    }

    suspend fun progressAll(): List<AbsProgress> = withAuthRetry { base ->
        api.progressAll(base + "api/me/progress")
    }

    /** currentTimeMs/durationMs are milliseconds; the API stores seconds. */
    suspend fun reportProgress(itemId: String, currentTimeMs: Long, durationMs: Long) {
        withAuthRetry { base ->
            api.progressUpdate(
                base + "api/me/progress/batch/update",
                AbsProgressBatch(
                    mediaProgress = listOf(
                        AbsProgressUpdate(
                            libraryItemId = itemId,
                            currentTime = currentTimeMs / 1000.0,
                            duration = durationMs / 1000.0,
                        ),
                    ),
                ),
            )
        }
    }

    suspend fun downloadItem(itemId: String): Response<ResponseBody> = withAuthRetry { base ->
        api.downloadItem(base + "api/items/$itemId/download")
    }

    suspend fun upload(
        title: String,
        author: String,
        libraryId: String,
        folderId: String,
        files: List<Pair<String, java.io.File>>,
        cover: java.io.File? = null,
    ): Response<ResponseBody> = withAuthRetry { base ->
        val parts = mutableListOf<MultipartBody.Part>()
        val text = { value: String -> value.toRequestBody("text/plain".toMediaType()) }
        parts.add(MultipartBody.Part.createFormData("title", null, text(title)))
        parts.add(MultipartBody.Part.createFormData("author", null, text(author)))
        parts.add(MultipartBody.Part.createFormData("library", null, text(libraryId)))
        parts.add(MultipartBody.Part.createFormData("folder", null, text(folderId)))
        files.forEach { (name, file) ->
            parts.add(
                MultipartBody.Part.createFormData(
                    "files",
                    name,
                    file.asRequestBody("application/octet-stream".toMediaType()),
                ),
            )
        }
        cover?.let {
            parts.add(
                MultipartBody.Part.createFormData("cover", it.name, it.asRequestBody("image/jpeg".toMediaType())),
            )
        }
        api.upload(base + "api/upload", parts)
    }

    private suspend fun <T> withAuthRetry(block: suspend (base: String) -> T): T {
        try {
            return block(baseUrl())
        } catch (e: HttpException) {
            if (e.code() != 401) throw e
        } catch (e: IOException) {
            throw AbsUnreachableException()
        }
        // One silent re-login, then a single retry.
        val url = configuredUrl()
        val password = secretStore.readSecret() ?: throw AbsAuthException()
        val username = dataStore.data.first()[KEY_ABS_USER] ?: throw AbsAuthException()
        login(url, username, password)
        return block(baseUrl())
    }

    private companion object {
        val KEY_ABS_URL = stringPreferencesKey("abs_url")
        val KEY_ABS_USER = stringPreferencesKey("abs_user")
        val KEY_TOKEN = stringPreferencesKey("abs_token")

        fun String.encodeUrlComponent(): String = java.net.URLEncoder.encode(this, "UTF-8")
    }
}