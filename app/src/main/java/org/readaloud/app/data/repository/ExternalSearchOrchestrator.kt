package org.readaloud.app.data.repository

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.ExternalProviderOutcome
import org.readaloud.app.domain.model.ExternalProviderStatus
import org.readaloud.app.domain.model.SubmittedQueryToken
import org.readaloud.app.domain.repository.ExternalCatalogRepository
import org.readaloud.app.domain.repository.ObservationKind
import org.readaloud.app.domain.repository.ProviderObservationRepository

/** One event of the external search stream (design section 3). */
sealed interface ExternalSearchEvent {
    data class ProviderPending(val provider: ExternalProviderId) : ExternalSearchEvent
    data class ProviderMatches(
        val provider: ExternalProviderId,
        val listings: List<ExternalListing>,
    ) : ExternalSearchEvent

    data class ProviderNoMatch(val provider: ExternalProviderId) : ExternalSearchEvent
    data class ProviderUnavailable(val provider: ExternalProviderId, val detail: String?) : ExternalSearchEvent
}

/**
 * The external search stream (discovery design sections 3/8):
 *
 * - Only a [SubmittedQueryToken] enters here — no other path reaches
 *   external providers.
 * - One storefront partition per provider; providers without a verified
 *   storefront for the query's market are NOT queried at all (P0 matrix).
 * - A confirmed no-match answer is negative-cached 15 minutes by normalized
 *   query + provider + storefront; timeouts and failures are NEVER
 *   negative-cached (a provider outage can never serve a cached negative).
 * - Verified listing observations are retained 24 hours per provider/market.
 * - Identical in-flight requests coalesce: concurrent callers of the same
 *   (provider, storefront, query) share one transport call.
 * - Per-provider failures isolate: other providers' results still land.
 */
@Singleton
class ExternalSearchOrchestrator @Inject constructor(
    private val providers: Set<@JvmSuppressWildcards ExternalCatalogRepository>,
    private val observations: ProviderObservationRepository,
    private val json: Json,
) {

    /**
     * In-flight coalescing: key -> deferred page. The winner performs the
     * transport call; concurrent identical callers await the same result.
     * Children live on a singleton scope so a second caller can await a
     * request the first caller started; failures stay contained to the
     * outcome type.
     */
    private val sharedScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight = mutableMapOf<String, Deferred<PageOutcome>>()
    private val inFlightMutex = Mutex()

    private sealed interface PageOutcome {
        data class Page(val page: org.readaloud.app.domain.model.ExternalSearchPage) : PageOutcome
        data class Failed(val detail: String?) : PageOutcome
    }

    fun stream(token: SubmittedQueryToken, generation: Long): Flow<ExternalSearchEvent> = flow {
        coroutineScope {
            val events = Channel<ExternalSearchEvent>(Channel.UNLIMITED)
            val queryKey = normalizedQuery(token.text)
            val jobs = providers.filter { it.supports(token.storefront) }.map { repo ->
                launch {
                    events.send(ExternalSearchEvent.ProviderPending(repo.provider))
                    val cachedNoMatch = observations.fresh(
                        repo.provider.name, token.storefront,
                        ObservationKind.NO_MATCH, queryKey,
                    )
                    if (cachedNoMatch != null) {
                        // Confirmed within the 15-minute window: no request.
                        events.send(ExternalSearchEvent.ProviderNoMatch(repo.provider))
                        return@launch
                    }
                    when (val outcome = sharedSearch(repo, token, queryKey)) {
                        is PageOutcome.Page -> {
                            if (outcome.page.listings.isEmpty()) {
                                observations.put(
                                    repo.provider.name, token.storefront,
                                    ObservationKind.NO_MATCH, queryKey, "{}",
                                )
                                events.send(ExternalSearchEvent.ProviderNoMatch(repo.provider))
                            } else {
                                retainListings(repo.provider, token.storefront, outcome.page.listings)
                                events.send(
                                    ExternalSearchEvent.ProviderMatches(repo.provider, outcome.page.listings),
                                )
                            }
                        }
                        is PageOutcome.Failed -> events.send(
                            ExternalSearchEvent.ProviderUnavailable(repo.provider, outcome.detail),
                        )
                    }
                }
            }
            val closer = launch {
                jobs.joinAll()
                events.close()
            }
            for (event in events) {
                emit(event)
            }
            closer.join()
        }
    }

    private suspend fun sharedSearch(
        repo: ExternalCatalogRepository,
        token: SubmittedQueryToken,
        queryKey: String,
    ): PageOutcome {
        val key = "${repo.provider.name}|${token.storefront}|$queryKey"
        inFlightMutex.withLock {
            inFlight[key]?.let { existing -> return awaitOutcome(existing) }
            val deferred = sharedScope.async { performSearch(repo, token) }
            inFlight[key] = deferred
            deferred.invokeOnCompletion {
                // Best-effort removal; the next identical caller after
                // completion rebuilds from the observation caches instead.
                CoroutineScope(Dispatchers.Default).launch {
                    inFlightMutex.withLock { inFlight.remove(key) }
                }
            }
            return awaitOutcome(deferred)
        }
    }

    private suspend fun awaitOutcome(deferred: Deferred<PageOutcome>): PageOutcome = try {
        deferred.await()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        PageOutcome.Failed(e.message)
    }

    private suspend fun performSearch(repo: ExternalCatalogRepository, token: SubmittedQueryToken): PageOutcome =
        try {
            PageOutcome.Page(repo.search(token.text, token.storefront, page = 0))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Failures degrade to the typed outcome; never a crash, never a
            // negative cache row.
            PageOutcome.Failed(e.message)
        }

    private suspend fun retainListings(
        provider: ExternalProviderId,
        storefront: String,
        listings: List<ExternalListing>,
    ) {
        for (listing in listings) {
            observations.put(
                provider.name,
                storefront,
                ObservationKind.LISTING,
                listing.listingId,
                json.encodeToString(ListingPayload.serializer(), ListingPayload(
                    title = listing.title,
                    author = listing.author,
                    detailUrl = listing.detailUrl,
                )),
            )
        }
    }

    /** Minimal retained payload; the full listing stays in the live stream. */
    @kotlinx.serialization.Serializable
    private data class ListingPayload(val title: String, val author: String?, val detailUrl: String)

    private fun normalizedQuery(text: String): String =
        text.trim().lowercase().replace(Regex("\\s+"), " ")

    /** Coverage snapshot for a fresh submission before any event lands. */
    fun initialOutcomes(storefront: String): List<ExternalProviderOutcome> =
        providers.map {
            ExternalProviderOutcome(
                it.provider,
                if (it.supports(storefront)) ExternalProviderStatus.PENDING else ExternalProviderStatus.NOT_QUERIED,
            )
        }
}
