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
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.EnrichmentConfidence
import org.readaloud.app.domain.model.EnrichmentRecord
import org.readaloud.app.domain.repository.EnrichmentRepository
import org.readaloud.app.domain.repository.SettingsRepository

/**
 * Open Library enrichment with the privacy contract up front (plan Task
 * 16.1): with the setting off (default) no request is ever made; when on,
 * only the bibliographic query (title, author) leaves the device. Results
 * are cached with provenance; an exact normalized-title match links the work
 * identity, anything else stays unlinked (ambiguous), and failures are never
 * cached.
 */
@Singleton
class EnrichmentRepositoryImpl @Inject constructor(
    private val api: OpenLibraryApi,
    private val dao: EnrichmentDao,
    private val settingsRepository: SettingsRepository,
) : EnrichmentRepository {

    override fun observeFor(bookKey: String): Flow<EnrichmentRecord?> =
        dao.observe(bookKey).map { it?.toDomain() }

    override suspend fun lookup(book: Book): EnrichmentRecord? {
        val bookKey = "${book.source.name}:${book.id}"
        // Cached results (including unlinked/ambiguous ones) end the lookup.
        dao.get(bookKey)?.toDomain()?.let { return it }

        val settings = settingsRepository.settings.first()
        // Opt-in gate: default off means nothing ever leaves the device.
        if (!settings.enrichmentEnabled) return null
        // S5 (plan F3.11): the user's own Audiobookshelf server is private
        // scope. Sending its titles/Authors to a public provider needs the
        // same private-scope confirmation as expanded discovery; without it,
        // server books are skipped entirely.
        if (book.source == BookSource.ABS_SERVER && !settings.expansionDisclosureAccepted) return null
        if (book.title.isBlank()) return null

        val query = buildString {
            append("search.json?limit=10&fields=key%2Ctitle%2Cfirst_publish_year%2Cauthor_name")
            append("&title=").append(URLEncoder.encode(book.title.trim(), "UTF-8"))
            if (book.author.isNotBlank()) {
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
        if (docs.isEmpty()) return null

        val exact = docs.firstOrNull { normalize(it.title) == normalize(book.title) }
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
    }
}