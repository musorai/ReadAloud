// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import java.io.IOException
import java.net.URLEncoder
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.readaloud.app.data.remote.enrichment.OpenLibraryApi
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryQuery
import org.readaloud.app.domain.model.DiscoveryResults
import org.readaloud.app.domain.model.DiscoveryScope
import org.readaloud.app.domain.model.ExpandedDiscoveryResults
import org.readaloud.app.domain.model.MetadataAvailability
import org.readaloud.app.domain.model.MetadataWork
import org.readaloud.app.domain.model.SourceStatus
import org.readaloud.app.domain.repository.ExpandedDiscoveryRepository
import org.readaloud.app.domain.repository.SettingsRepository

/**
 * Expanded discovery over Open Library (unified catalogue design 5.4).
 *
 * Privacy contract:
 * - Only the query text leaves the device, as a bibliographic title query.
 *   No Audiobookshelf identifiers, credentials, private catalogue data or
 *   listening history are ever attached (design 5.4).
 * - A personal-only or provider-restricted scope is not sent externally
 *   without an explicit scope expansion ([confirmedPrivateScope]).
 * - The expansion itself is the per-query consent (owner decision
 *   2026-12-07); the one-time disclosure is handled by the UI.
 *
 * Honesty contract:
 * - Verified matches (normalized-title equality) belong with their existing
 *   recordings and never become a second metadata-only card.
 * - Uncertain matches stay separate; listening state never merges here.
 * - Availability is three-state: found / none in the searched sources /
 *   check incomplete (a failed or timed-out source, or no sources enabled).
 *   A timeout is never unavailability, and nothing claims the work "does not
 *   exist" globally.
 * - Failures are reported as [ExpandedDiscoveryResults.failed] and never
 *   cached; successful recording results are retained by the caller.
 */
@Singleton
class OpenLibraryDiscoveryRepository @Inject constructor(
    private val api: OpenLibraryApi,
    private val settingsRepository: SettingsRepository,
) : ExpandedDiscoveryRepository {

    /** Session-scoped raw-document cache: same query text, one request. */
    private val cache = mutableMapOf<String, List<org.readaloud.app.data.remote.enrichment.OlDoc>?>()
    private val cacheLock = Mutex()

    override suspend fun expand(
        query: DiscoveryQuery,
        available: DiscoveryResults,
        confirmedPrivateScope: Boolean,
    ): ExpandedDiscoveryResults {
        if (query.text.isBlank()) return ExpandedDiscoveryResults()

        val settings = settingsRepository.settings.first()
        val enabled = DiscoveryScope.enabledSources(settings)
        val scope = if (query.sources.isEmpty()) enabled else enabled.filter { it in query.sources }
        if (scope.isEmpty()) return ExpandedDiscoveryResults()
        val personalOnly = scope.all { it == BookSource.ABS_SERVER }
        if (personalOnly && !confirmedPrivateScope) {
            // Design 5.4: a personal-only query never silently becomes a
            // public bibliographic search; the UI must confirm the scope
            // expansion first.
            return ExpandedDiscoveryResults(scopeBlocked = true)
        }

        val docs = docsFor(query.text) ?: return ExpandedDiscoveryResults(failed = true)

        // Availability semantics from the same query's recording results.
        val incomplete = available.outcomes.isEmpty() ||
            available.outcomes.any {
                it.status == SourceStatus.FAILED ||
                    it.status == SourceStatus.TIMED_OUT ||
                    it.status == SourceStatus.OFFLINE
            }
        val availableTitles = available.books.map { normalize(it.title) }.toSet()

        val works = docs.asSequence()
            .filter { doc -> normalize(doc.title) !in availableTitles }
            .map { doc ->
                MetadataWork(
                    workKey = doc.key.removePrefix("/works/").ifBlank { doc.key },
                    title = doc.title.orEmpty(),
                    author = doc.authorName?.firstOrNull(),
                    firstPublishYear = doc.firstPublishYear,
                    provider = MetadataWork.PROVIDER_OPEN_LIBRARY,
                    availability = if (incomplete) {
                        MetadataAvailability.UNKNOWN
                    } else {
                        MetadataAvailability.NONE_IN_SOURCES
                    },
                )
            }
            .distinctBy { normalize(it.title) }
            .take(MAX_WORKS)
            .toList()
        return ExpandedDiscoveryResults(works = works)
    }

    /** Fetches (or reuses the session cache of) the raw OL docs; null = failure. */
    private suspend fun docsFor(text: String): List<org.readaloud.app.data.remote.enrichment.OlDoc>? {
        cacheLock.withLock {
            if (text in cache) return cache[text]
        }
        val result = fetchDocs(text)
        if (result != null) {
            // Failures are never cached: a later attempt retries the service.
            cacheLock.withLock { cache[text] = result }
        }
        return result
    }

    private suspend fun fetchDocs(
        text: String,
    ): List<org.readaloud.app.data.remote.enrichment.OlDoc>? {
        val url = buildString {
            append("search.json?limit=").append(MAX_WORKS)
            append("&fields=key%2Ctitle%2Cfirst_publish_year%2Cauthor_name")
            append("&title=").append(URLEncoder.encode(text.trim(), "UTF-8"))
        }
        return try {
            api.searchWorks(url).docs.take(MAX_WORKS)
        } catch (e: IOException) {
            null // never cached; reported as failed
        } catch (e: retrofit2.HttpException) {
            null
        }
    }

    private fun normalize(title: String?): String =
        title.orEmpty().lowercase(Locale.ROOT).trim().replace(Regex("\\s+"), " ")

    private companion object {
        const val MAX_WORKS = 10
    }
}