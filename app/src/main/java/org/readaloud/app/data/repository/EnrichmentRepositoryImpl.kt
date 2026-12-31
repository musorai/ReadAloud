// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import java.io.IOException
import java.net.URLEncoder
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.readaloud.app.data.local.db.dao.EnrichmentDao
import org.readaloud.app.data.local.db.entity.EnrichmentEntity
import org.readaloud.app.data.remote.enrichment.OlDoc
import org.readaloud.app.data.remote.enrichment.OpenLibraryApi
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.EnrichmentConfidence
import org.readaloud.app.domain.model.EnrichmentRecord
import org.readaloud.app.domain.model.allowsExternalLookup
import org.readaloud.app.domain.repository.EnrichmentRepository
import org.readaloud.app.domain.repository.SettingsRepository

/**
 * Open Library enrichment with the privacy contract up front (plan Task
 * 16.1): with the setting off (default) no request is ever made; when on,
 * only the bibliographic query (title, author) leaves the device. Results
 * are cached with provenance; an exact normalized-title match links the work
 * identity, anything else stays unlinked (ambiguous), and failures are never
 * cached.
 *
 * Review remediation M51: records (exact, ambiguous AND "nothing found")
 * carry a TTL - a cached record past its [RECORD_TTL_MS] is re-looked-up,
 * so a match added to Open Library later is still found. An empty lookup is
 * cached as a [EnrichmentConfidence.NONE] record: the placeholder author
 * "Unknown" (IA's fallback) is never sent as a real author query.
 */
@Singleton
class EnrichmentRepositoryImpl internal constructor(
    private val api: OpenLibraryApi,
    private val dao: EnrichmentDao,
    private val settingsRepository: SettingsRepository,
    /** JVM/instrumented-test seam: the record TTL (M51). */
    private val recordTtlMillis: Long,
) : EnrichmentRepository {

    @Inject
    constructor(
        api: OpenLibraryApi,
        dao: EnrichmentDao,
        settingsRepository: SettingsRepository,
    ) : this(api, dao, settingsRepository, RECORD_TTL_MS)

    override fun observeFor(bookKey: String): Flow<EnrichmentRecord?> =
        dao.observe(bookKey).map { it?.toDomain() }

    override suspend fun lookup(book: Book): EnrichmentRecord? = lookupInternal(book, null)

    /** A per-book consent boundary for private-source bibliographic lookups. */
    suspend fun lookup(book: Book, explicitExternalLookupConsent: Boolean): EnrichmentRecord? =
        lookupInternal(book, explicitExternalLookupConsent)

    private suspend fun lookupInternal(
        book: Book,
        explicitExternalLookupConsent: Boolean?,
    ): EnrichmentRecord? {
        val bookKey = "${book.source.name}:${book.id}"
        // Cached results (including unlinked/ambiguous/empty ones) end the
        // lookup, until the record's TTL runs out (M51).
        val cached = dao.get(bookKey)
        if (cached != null && isFresh(cached.verifiedAt)) {
            return cached.toDomain()?.takeUnless { it.confidence == EnrichmentConfidence.NONE }
        }

        val settings = settingsRepository.settings.first()
        // Opt-in gate: default off means nothing ever leaves the device.
        if (!settings.enrichmentEnabled) return null
        // Legacy callers retain their original disclosure behavior; callers
        // with a per-book decision pass it explicitly to the overload above.
        val consent = explicitExternalLookupConsent ?: settings.expansionDisclosureAccepted
        if (!book.source.allowsExternalLookup(consent)) return null
        if (book.title.isBlank()) return null

        val query = buildString {
            append("search.json?limit=10&fields=key%2Ctitle%2Cfirst_publish_year%2Cauthor_name")
            append("&title=").append(URLEncoder.encode(book.title.trim(), "UTF-8"))
            if (hasRealAuthor(book.author)) {
                append("&author=").append(URLEncoder.encode(book.author.trim(), "UTF-8"))
            }
        }
        val response = try {
            // Relative @Url: resolves against the injected base URL (the
            // provider sets openlibrary.org; tests point it at a local server).
            api.searchWorks(query)
        } catch (e: IOException) {
            // Failures are reported by returning null; never cached.
            return null
        } catch (e: retrofit2.HttpException) {
            return null
        }
        val docs = response.docs.take(MAX_DOCS)
        if (docs.isEmpty()) {
            // M51: cache the empty lookup so the same book does not re-query
            // until the TTL expires. The UI sees no record (lookup returns
            // null), but the provider was asked once and the answer is kept.
            val empty = EnrichmentRecord(
                bookKey = bookKey,
                workKey = null,
                title = null,
                firstPublishYear = null,
                source = PROVIDER,
                confidence = EnrichmentConfidence.NONE,
                verifiedAt = System.currentTimeMillis(),
            )
            dao.upsert(empty.toEntity())
            return null
        }

        // A title match without a real author query is WEAK evidence (review
        // round 2, item 10): the author filter is what disambiguates same-name
        // works, so a title-only hit stays UNLINKED (ambiguous).
        val exact = docs.firstOrNull { doc ->
            hasRealAuthor(book.author) && normalize(doc.title) == normalize(book.title)
        }
        val record = if (exact != null) {
            EnrichmentRecord(
                bookKey = bookKey,
                workKey = exact.key.removePrefix("/works/").takeIf { it.isNotBlank() },
                title = exact.title,
                firstPublishYear = exact.firstPublishYear,
                source = PROVIDER,
                confidence = EnrichmentConfidence.EXACT,
                verifiedAt = System.currentTimeMillis(),
            )
        } else {
            // Ambiguous: recorded with provenance, never linked.
            EnrichmentRecord(
                bookKey = bookKey,
                workKey = null,
                title = docs.first().title,
                firstPublishYear = docs.first().firstPublishYear,
                source = PROVIDER,
                confidence = EnrichmentConfidence.AMBIGUOUS,
                verifiedAt = System.currentTimeMillis(),
            )
        }
        dao.upsert(record.toEntity())
        return record
    }

    /** IA's placeholder is the literal "Unknown"; never query it as an author. */
    private fun hasRealAuthor(author: String): Boolean =
        author.isNotBlank() && !author.equals("Unknown", ignoreCase = true)

    private fun isFresh(verifiedAt: Long): Boolean =
        verifiedAt >= System.currentTimeMillis() - recordTtlMillis

    private fun normalize(title: String?): String =
        title.orEmpty().lowercase(Locale.ROOT).trim().replace(Regex("\\s+"), " ")

    private fun EnrichmentRecord.toEntity() = EnrichmentEntity(
        bookKey = bookKey,
        workKey = workKey,
        title = title,
        firstPublishYear = firstPublishYear,
        source = source,
        confidence = confidence.name,
        verifiedAt = verifiedAt,
    )

    private fun EnrichmentEntity.toDomain(): EnrichmentRecord? {
        val confidence = EnrichmentConfidence.fromStored(this.confidence) ?: return null
        return EnrichmentRecord(
            bookKey = bookKey,
            workKey = workKey,
            title = title,
            firstPublishYear = firstPublishYear,
            source = source,
            confidence = confidence,
            verifiedAt = verifiedAt,
        )
    }

    private companion object {
        const val PROVIDER = "openlibrary"
        const val MAX_DOCS = 10

        /** M51: a record (any confidence) is re-looked-up after 30 days. */
        const val RECORD_TTL_MS = 30L * 24L * 60L * 60L * 1000L
    }
}