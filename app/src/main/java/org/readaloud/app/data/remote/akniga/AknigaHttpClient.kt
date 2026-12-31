// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.akniga

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.FormBody
import org.readaloud.app.data.remote.ScraperCookieJar
import org.readaloud.app.util.await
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
 *
 * Locking (review remediation M12): TWO mutexes with a fixed order.
 * - [mutex] (the session mutex) serializes the token/book-data flows.
 * - [throttleMutex] serializes the last-request timestamp, which the unlocked
 *   fetch paths (listing pages) also touch.
 * [throttleMutex] is NEVER acquired before [mutex]: code holding the session
 * mutex may enter the throttle, the throttle never calls back into the
 * session. Holding the throttle while waiting for the session would deadlock
 * against a session holder entering the throttle (the v0.0.1/0.0.2 deadlock
 * was the same non-reentrancy, then with one mutex self-nested).
 *
 * Cancellation (review remediation F5.2): requests run through `Call.await()`
 * with a per-call timeout ([call.timeout]); there is no client-wide
 * callTimeout. Cancelling the calling coroutine cancels the OkHttp call.
 */
@Singleton
class AknigaHttpClient internal constructor(
    private val crypto: AknigaCrypto,
    private val json: Json,
    internal val baseUrl: String,
    base: OkHttpClient,
    /** Test seam: the per-call timeout (the helper's configured value). */
    private val callTimeoutMs: Long = CALL_TIMEOUT_MS,
) {

    @Inject
    constructor(crypto: AknigaCrypto, json: Json, base: OkHttpClient) :
        this(crypto, json, BASE_URL, base, CALL_TIMEOUT_MS)

    private val cookieJar = ScraperCookieJar()

    /** Exposed (internal) for the F6.6 client-graph test. */
    internal val client: OkHttpClient = base.newBuilder()
        // F6.6: derived from the bare base client (shared pool/dispatcher),
        // with THIS site's own cookie jar. No shared RetryInterceptor (the
        // client's own throttled flows decide about repeats) and no ReadAloud
        // User-Agent - the browser UA goes on every request individually,
        // because akniga answers a non-browser UA with 403/"Hacking attemp!".
        .cookieJar(cookieJar)
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    /**
     * Every scraper request carries a PER-CALL timeout (review remediation
     * F5.2, rule 0.2): `call.timeout()` bounds the whole request including the
     * body read, there is no client-wide callTimeout, and the federation's
     * per-source timeout bounds the wall time of a whole page.
     */
    private fun newCall(request: Request): okhttp3.Call =
        client.newCall(request).apply {
            timeout().timeout(callTimeoutMs, TimeUnit.MILLISECONDS)
        }

    private val mutex = Mutex()
    private val throttleMutex = Mutex()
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
        // F5 review fix 7: through the [newCall] helper, so every listing
        // request carries the per-call timeout (the direct client.newCall
        // call bypassed it).
        newCall(request).await().use { response ->
            // F5 review fix 12: read the body BEFORE classifying, so a 403
            // that IS a DDoS-Guard challenge is typed as a challenge, not a
            // plain HTTP failure.
            val body = response.body?.string() ?: ""
            if (!response.isSuccessful) {
                throw challengeOrHttp(response, url, body)
            }
            if (body.isEmpty()) {
                throw AknigaException("Empty body for $url")
            }
            if (looksLikeChallenge(body)) {
                throw AknigaChallengeException("DDoS-Guard challenge page at $url")
            }
            if (body.contains("Hacking attemp")) {
                // The site's protection answer on a GET page: an honest
                // failure, never an empty listing (review remediation F5.6).
                throw AknigaException("Protection answer for $url: ${body.take(80)}")
            }
            body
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

    /**
     * Token flow with session recovery (review remediation F5.3, finding H26):
     * a non-JSON, "Hacking" or key-rotated answer resets the security key and
     * retries ONCE inside the lock (a fresh key page fetch + token post). A
     * `bStateError` answer is a real server-side refusal ([AknigaRefusalException]:
     * [sMsg] is surfaced, nothing retried); an HTTP-level failure
     * ([AknigaHttpException]) is never retried either - the repository
     * invalidates the session instead. Two session failures raise the last
     * [AknigaException].
     */
    private suspend fun getTokenLocked(bookId: String, referer: String): String {
        tokenCache[bookId]?.let { cached ->
            if (System.currentTimeMillis() - cached.obtainedAt < TOKEN_TTL_MS) return cached.token
        }
        var lastError: AknigaException? = null
        for (attempt in 0 until TOKEN_ATTEMPTS) {
            try {
                return requestTokenLocked(bookId, referer)
            } catch (e: AknigaRefusalException) {
                throw e // a server-side refusal is final
            } catch (e: AknigaHttpException) {
                throw e // transport-level failures are final here
            } catch (e: AknigaChallengeException) {
                // F5 review fix 12: a challenge is FINAL - retrying one hammers
                // the protection edge (it reads as an attack, not a hiccup).
                throw e
            } catch (e: AknigaException) {
                // Key may have rotated; drop caches and retry once with a
                // fresh key (still inside the session lock).
                securityKey = null
                tokenCache.remove(bookId)
                lastError = e
            }
        }
        throw lastError ?: AknigaException("Token request failed")
    }

    private suspend fun requestTokenLocked(bookId: String, referer: String): String {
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
        // Defensive parse (review remediation F5.3): a challenge page, an HTML
        // error or any other non-JSON body is a failure, never a crash.
        val root: JsonObject = catchingParse(body)
            ?: throw AknigaException("Token response is not JSON: ${body.take(80)}")
        if (root.bStateError()) {
            throw AknigaRefusalException(
                root.sMsg()?.takeIf { it.isNotBlank() } ?: "Token request refused",
            )
        }
        val token = root["token"]?.let {
            (it as? kotlinx.serialization.json.JsonPrimitive)?.content
        }
        if (token.isNullOrBlank() || body.contains("Hacking")) {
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
        if (dto.bStateError == true) {
            // Surface the site's own message (review remediation F5.3).
            throw AknigaRefusalException(
                dto.sMsg?.takeIf { it.isNotBlank() } ?: "akniga refused the request",
            )
        }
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

    /** Drops cached security key/tokens and THIS site's cookies after a blocked response. */
    fun invalidateSession() {
        securityKey = null
        tokenCache.clear()
        cookieJar.clear()
    }

    // --- Internals ---

    private suspend fun executeForBody(request: Request): String = withContext(Dispatchers.IO) {
        newCall(request).await().use { response ->
            val body = response.body?.string() ?: ""
            if (!response.isSuccessful && response.code != 404) {
                throw challengeOrHttp(response, request.url.toString(), body)
            }
            body
        }
    }

    /** Typed failure for a blocked answer: challenge pages get their own class. */
    private fun challengeOrHttp(response: Response, url: String, body: String = ""): AknigaException {
        if (response.code == 403 || response.code == 503) {
            if (looksLikeChallenge(body)) {
                return AknigaChallengeException("DDoS-Guard challenge at $url (HTTP ${response.code})")
            }
        }
        return AknigaHttpException("HTTP ${response.code}: ${body.take(80)}", response.code)
    }

    /** DDoS-Guard interstitial markers, same heuristic as the Knigavuhe client. */
    private fun looksLikeChallenge(body: String): Boolean {
        val head = body.take(4000).lowercase()
        return head.contains("__ddg") &&
            (head.contains("checking your browser") || head.contains("challenge"))
    }

    private fun catchingParse(body: String): JsonObject? = try {
        json.parseToJsonElement(body) as? JsonObject
    } catch (t: Throwable) {
        null
    }

    private fun JsonObject.bStateError(): Boolean =
        (this["bStateError"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "true"

    private fun JsonObject.sMsg(): String? =
        (this["sMsg"] as? kotlinx.serialization.json.JsonPrimitive)?.content

    private suspend fun throttle() {
        throttleMutex.withLock {
            val elapsed = System.currentTimeMillis() - lastRequestAt
            if (elapsed < MIN_REQUEST_GAP_MS) {
                kotlinx.coroutines.delay(MIN_REQUEST_GAP_MS - elapsed)
            }
            lastRequestAt = System.currentTimeMillis()
        }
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

    open class AknigaException(message: String) : Exception(message)

    /** DDoS-Guard challenge: reported, never bypassed, never retried blindly. */
    class AknigaChallengeException(message: String) : AknigaException(message)

    /** A JSON `bStateError` refusal: the site's own message is surfaced. */
    class AknigaRefusalException(message: String) : AknigaException(message)

    /**
     * An HTTP-level failure (403, 404, 500, ...): final, the caller resets
     * the session. [code] carries the response code, so a caller can tell a
     * 404 ("does not exist" - a verdict, not a failure) from the rest.
     */
    class AknigaHttpException(message: String, val code: Int = 0) : AknigaException(message)

    companion object {
        const val BASE_URL = "https://akniga.org"
        private const val ORIGIN = "https://akniga.org"
        private const val USER_AGENT =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private const val TOKEN_TTL_MS = 15 * 60 * 1000L
        private const val MIN_REQUEST_GAP_MS = 2_000L
        /** Per-call wall bound; the federation's per-source timeout bounds pages. */
        private const val CALL_TIMEOUT_MS = 20_000L
        /** Token flow attempts: one failure resets the key, the second is final. */
        private const val TOKEN_ATTEMPTS = 2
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
