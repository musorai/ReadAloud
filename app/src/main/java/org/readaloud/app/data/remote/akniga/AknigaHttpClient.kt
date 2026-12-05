package org.readaloud.app.data.remote.akniga

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.FormBody
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * HTTP session for akniga.org: cookie persistence, security key extraction,
 * player token issuance, and book data retrieval.
 *
 * Required headers per docs/akniga-token-flow.md: realistic browser UA, Referer,
 * Origin (on POSTs), X-Requested-With, Sec-Fetch-*. Without them the server
 * answers "Hacking attemp!" or nginx 403.
 *
 * Rate limiting: a minimum gap between consecutive requests (the site sits behind
 * DDoS-Guard; personal-use policy in the plan requires minimal volume).
 */
@Singleton
class AknigaHttpClient internal constructor(
    private val crypto: AknigaCrypto,
    private val json: Json,
    internal val baseUrl: String,
) {

    @Inject
    constructor(crypto: AknigaCrypto, json: Json) : this(crypto, json, BASE_URL)

    private val cookieStore = ConcurrentHashMap<String, MutableList<Cookie>>()

    private val cookieJar = object : CookieJar {
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            cookieStore.getOrPut(url.host) { mutableListOf() }.apply {
                removeAll { old -> cookies.any { it.name == old.name } }
                addAll(cookies)
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> =
            cookieStore[url.host]?.filter { it.expiresAt > System.currentTimeMillis() } ?: emptyList()
    }

    private val client: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val mutex = Mutex()
    private var lastRequestAt = 0L

    @Volatile
    private var securityKey: String? = null

    private val tokenCache = ConcurrentHashMap<String, CachedToken>()

    private data class CachedToken(val token: String, val obtainedAt: Long)

    // --- Public API ---

    suspend fun fetchHtml(url: String, referer: String = BASE_URL): String = withContext(Dispatchers.IO) {
        throttle()
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Referer", referer)
            .header("Accept", "text/html,application/xhtml+xml")
            .header("Accept-Language", "ru,en;q=0.8")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw AknigaException("HTTP ${response.code} for $url")
            }
            response.body?.string() ?: throw AknigaException("Empty body for $url")
        }
    }

    /**
     * Ensures we hold a security key, fetching one from [pageUrl] if needed.
     *
     * Threading: the public methods acquire [mutex] and delegate to private
     * *Locked internals. NEVER call a public (locking) method from inside a
     * *Locked method - kotlinx Mutex is not reentrant and that self-deadlocks
     * (this exact bug hung akniga book detail loading in v0.0.1/v0.0.2).
     */
    suspend fun ensureSecurityKey(pageUrl: String = baseUrl): String = mutex.withLock {
        ensureSecurityKeyLocked(pageUrl)
    }

    private suspend fun ensureSecurityKeyLocked(pageUrl: String): String {
        securityKey?.let { return it }
        val html = fetchHtml(pageUrl)
        val key = extractSecurityKey(html)
            ?: throw AknigaException("LIVESTREET_SECURITY_KEY not found on page")
        securityKey = key
        return key
    }

    /** Player token for a book, cached for [TOKEN_TTL_MS]. */
    suspend fun getToken(bookId: String, referer: String): String = mutex.withLock {
        getTokenLocked(bookId, referer)
    }

    private suspend fun getTokenLocked(bookId: String, referer: String): String {
        tokenCache[bookId]?.let { cached ->
            if (System.currentTimeMillis() - cached.obtainedAt < TOKEN_TTL_MS) return cached.token
        }
        val key = ensureSecurityKeyLocked(referer)
        throttle()
        val form = FormBody.Builder()
            .add("bid", bookId)
            .add("ts", System.currentTimeMillis().toString())
            .add("security_ls_key", key)
            .build()
        val request = Request.Builder()
            .url("$baseUrl/ajax/player/token")
            .header("User-Agent", USER_AGENT)
            .header("Referer", referer)
            .header("Origin", ORIGIN)
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Sec-Fetch-Mode", "cors")
            .header("Sec-Fetch-Site", "same-origin")
            .post(form)
            .build()
        val body = executeForBody(request)
        val token = json.parseToJsonElement(body).jsonObject["token"]?.let {
            (it as? kotlinx.serialization.json.JsonPrimitive)?.content
        }
        if (token.isNullOrBlank() || body.contains("Hacking")) {
            // Key may have rotated; drop caches and retry once
            securityKey = null
            tokenCache.remove(bookId)
            throw AknigaException("Token request failed: ${body.take(80)}")
        }
        tokenCache[bookId] = CachedToken(token, System.currentTimeMillis())
        return token
    }

    /**
     * Book data for [bookId]: res blob, srv, items, metadata. Throws [AknigaException]
     * on failure; callers fall back to the browser path.
     */
    suspend fun getBookData(bookId: String, referer: String): AknigaBookData = mutex.withLock {
        getBookDataLocked(bookId, referer)
    }

    private suspend fun getBookDataLocked(bookId: String, referer: String): AknigaBookData {
        val token = getTokenLocked(bookId, referer)
        throttle()
        val form = FormBody.Builder()
            .add("bid", bookId)
            .add("token", token)
            .add("hls", "false")
            .add("security_ls_key", ensureSecurityKeyLocked(referer))
            .build()
        val request = Request.Builder()
            .url("$baseUrl/ajax/b/$bookId")
            .header("User-Agent", USER_AGENT)
            .header("Referer", referer)
            .header("Origin", ORIGIN)
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Sec-Fetch-Mode", "cors")
            .header("Sec-Fetch-Site", "same-origin")
            .post(form)
            .build()
        val body = executeForBody(request)
        if (body.contains("Hacking") || !body.trimStart().startsWith("{")) {
            throw AknigaException("Book data request blocked: ${body.take(80)}")
        }
        val dto = json.decodeFromString(AknigaBookDataDto.serializer(), body)
        val items = parseItems(dto.items)
        val resUrl = dto.res?.let { crypto.decryptRes(it) }
        return AknigaBookData(
            title = dto.title,
            titleOnly = dto.titleonly,
            author = dto.author,
            performer = dto.performer,
            slug = dto.slug,
            bookUrl = dto.bookurl,
            previewUrl = dto.preview,
            srv = dto.srv,
            items = items,
            audioUrl = resUrl,
        )
    }

    /** Drops cached security key/tokens after a blocked response. */
    fun invalidateSession() {
        securityKey = null
        tokenCache.clear()
        cookieStore.clear()
    }

    // --- Internals ---

    private suspend fun executeForBody(request: Request): String = withContext(Dispatchers.IO) {
        client.newCall(request).execute().use { response ->
            val body = response.body?.string() ?: ""
            if (!response.isSuccessful && response.code != 404) {
                throw AknigaException("HTTP ${response.code}: ${body.take(80)}")
            }
            body
        }
    }

    private suspend fun throttle() {
        val elapsed = System.currentTimeMillis() - lastRequestAt
        if (elapsed < MIN_REQUEST_GAP_MS) {
            kotlinx.coroutines.delay(MIN_REQUEST_GAP_MS - elapsed)
        }
        lastRequestAt = System.currentTimeMillis()
    }

    private fun parseItems(raw: kotlinx.serialization.json.JsonElement?): List<AknigaBookItem> {
        if (raw == null) return emptyList()
        val arrayElement = when {
            raw is kotlinx.serialization.json.JsonArray -> raw
            raw is kotlinx.serialization.json.JsonPrimitive && raw.content.trimStart().startsWith("[") ->
                json.parseToJsonElement(raw.content) as? kotlinx.serialization.json.JsonArray
            else -> null
        } ?: return emptyList()
        return arrayElement.map { element ->
            val obj = element.jsonObject
            AknigaBookItem(
                file = obj["file"]?.jsonStringOrNull(),
                title = obj["title"]?.jsonStringOrNull(),
                time = obj["time"]?.jsonLongOrNull(),
                duration = obj["duration"]?.jsonLongOrNull(),
                timeFromStart = obj["time_from_start"]?.jsonLongOrNull(),
                timeFinish = obj["time_finish"]?.jsonLongOrNull(),
            )
        }
    }

    private fun kotlinx.serialization.json.JsonElement?.jsonStringOrNull(): String? =
        (this as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeIf { it != "null" }

    private fun kotlinx.serialization.json.JsonElement?.jsonLongOrNull(): Long? =
        (this as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull()

    private fun extractSecurityKey(html: String): String? =
        SECURITY_KEY_REGEX.find(html)?.groupValues?.getOrNull(1)

    class AknigaException(message: String) : Exception(message)

    companion object {
        const val BASE_URL = "https://akniga.org"
        private const val ORIGIN = "https://akniga.org"
        private const val USER_AGENT =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private const val TOKEN_TTL_MS = 15 * 60 * 1000L
        private const val MIN_REQUEST_GAP_MS = 2_000L
        private val SECURITY_KEY_REGEX = Regex("LIVESTREET_SECURITY_KEY\\s*=\\s*'([a-fA-F0-9]+)'")
    }
}

// --- Data transfer shapes ---

@kotlinx.serialization.Serializable
data class AknigaBookDataDto(
    val res: String? = null,
    val srv: String? = null,
    val title: String? = null,
    val titleonly: String? = null,
    val author: String? = null,
    val performer: String? = null,
    val slug: String? = null,
    val version: Int? = null,
    val bookurl: String? = null,
    val preview: String? = null,
    val items: kotlinx.serialization.json.JsonElement? = null,
    val bStateError: Boolean? = null,
    val sMsg: String? = null,
)

data class AknigaBookItem(
    val file: String?,
    val title: String?,
    val time: Long?,
    val duration: Long?,
    val timeFromStart: Long?,
    val timeFinish: Long?,
)

/** Decrypted, ready-to-use book data. [audioUrl] is null when decryption failed. */
data class AknigaBookData(
    val title: String?,
    val titleOnly: String?,
    val author: String?,
    val performer: String?,
    val slug: String?,
    val bookUrl: String?,
    val previewUrl: String?,
    val srv: String?,
    val items: List<AknigaBookItem>,
    val audioUrl: String?,
)