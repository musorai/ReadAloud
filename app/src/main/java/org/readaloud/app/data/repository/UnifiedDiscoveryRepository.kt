package org.readaloud.app.data.repository

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.readaloud.app.data.remote.NetworkMonitor
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryFocus
import org.readaloud.app.domain.model.DiscoveryQuery
import org.readaloud.app.domain.model.DiscoveryResults
import org.readaloud.app.domain.model.DiscoveryScope
import org.readaloud.app.domain.model.DiscoverySort
import org.readaloud.app.domain.model.DurationFacet
import org.readaloud.app.domain.model.ListeningFacet
import org.readaloud.app.domain.model.LanguageTags
import org.readaloud.app.domain.model.NarrationType
import org.readaloud.app.domain.model.EntityRef
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.model.SourceOutcome
import org.readaloud.app.domain.model.SourceStatus
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.DiscoveryRepository
import org.readaloud.app.domain.repository.EntitySearchRepository
import org.readaloud.app.domain.repository.PlaybackRepository
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.util.catching

/**
 * The unified catalogue boundary (unified catalogue design section 7): one
 * query composes every enabled source with bounded concurrency, then merges
 * deterministically. Rules honoured here:
 *
 * - Scope: the facet intersects with enablement; a scope that intersects to
 *   nothing is explained (scopeNote), never silently broadened (design 7.1).
 * - Merge: round-robin interleave of the per-source pages in each source's
 *   native order; no cross-source score comparison (design 7.2).
 * - Dedupe: workKey when known, else "source:recordingId".
 * - Isolation: per-source timeout/failure becomes a SourceOutcome; successful
 *   sources survive (design 7.3).
 * - Genre honesty: a source without the selected genre in its own vocabulary
 *   is reported UNSUPPORTED for the query, never silently unfiltered
 *   (design 5.3).
 * - Language honesty: IA enforces natively via the 639-2 clause; other sources
 *   post-filter locally, keeping unknown-language books (never guessed).
 */
@Singleton
class UnifiedDiscoveryRepository @Inject constructor(
    private val bookRepository: BookRepository,
    private val entitySearchRepository: EntitySearchRepository,
    private val settingsRepository: SettingsRepository,
    private val networkMonitor: NetworkMonitor,
    private val playbackRepository: PlaybackRepository,
) : DiscoveryRepository {

    override suspend fun enabledSources(): List<BookSource> =
        DiscoveryScope.enabledSources(settingsRepository.settings.first())

    override suspend fun search(query: DiscoveryQuery): DiscoveryResults {
        val settings = settingsRepository.settings.first()
        val enabled = DiscoveryScope.enabledSources(settings)
        val scoped = if (query.sources.isEmpty()) {
            enabled
        } else {
            enabled.filter { it in query.sources }
        }
        if (query.sources.isNotEmpty() && scoped.isEmpty()) {
            // Design 7.1: explain, with a way to manage sources; never fall back.
            return DiscoveryResults(
                outcomes = query.sources.map {
                    SourceOutcome(it, SourceStatus.UNSUPPORTED, "disabled-or-unconfigured")
                },
                scopeNote = "disabled-or-unconfigured",
            )
        }
        if (scoped.isEmpty()) {
            // Zero enabled sources: the screen shows the manage-sources CTA.
            return DiscoveryResults()
        }

        val fetches = coroutineScope {
            scoped.map { source ->
                async { fetchSource(source, query, settings) }
            }.awaitAll()
        }

        // Round-robin interleave keeps every source's page visible early and
        // starves none; dedupe preserves the first (highest-ranked) copy.
        val merged = mutableListOf<Book>()
        val seen = mutableSetOf<String>()
        val maxLength = fetches.maxOfOrNull { it.books.size } ?: 0
        for (i in 0 until maxLength) {
            for (fetch in fetches) {
                val book = fetch.books.getOrNull(i) ?: continue
                val dedupeKey = book.workKey?.takeIf { it.isNotBlank() }
                    ?: "${book.source.name}:${book.id}"
                if (seen.add(dedupeKey)) merged.add(book)
            }
        }

        // Local facets filter the merged page (sources cannot all enforce
        // them); the coverage flag tells the UI results are page-local.
        val localActive = query.narration == NarrationType.HUMAN ||
            query.duration != DurationFacet.ANY ||
            query.listening != ListeningFacet.ANY
        val filtered = applyLocalFacets(merged, query)
        // Sorting: unknown values place consistently AFTER known ones, never
        // invented (design 5.3).
        val sorted = when (query.sort) {
            DiscoverySort.TITLE -> filtered.sortedBy { it.title.lowercase() }
            DiscoverySort.AUTHOR -> filtered.sortedBy { it.author.lowercase() }
            DiscoverySort.DURATION ->
                filtered.sortedWith(compareBy({ it.durationMs == null }, { it.durationMs ?: 0L }))
            DiscoverySort.RECENT ->
                filtered.sortedWith(compareBy({ it.addedAt == null }, { -(it.addedAt ?: 0L) }))
            DiscoverySort.RELEASE ->
                filtered.sortedWith(compareBy({ it.releaseDate == null }, { -(it.releaseDate ?: 0L) }))
            else -> filtered // RELEVANCE keeps the merge order
        }

        val entityRefs = fetches.flatMap { it.entityRefs }
        val textMode = query.text.isNotBlank() || query.genres.isNotEmpty()
        return DiscoveryResults(
            books = sorted,
            authors = entityRefs.filter { it.kind == org.readaloud.app.domain.model.EntityPageKind.AUTHOR }
                .distinctBy { "${it.source.name}:${it.id}" }.take(ENTITY_GROUP_CAP),
            series = entityRefs.filter { it.kind == org.readaloud.app.domain.model.EntityPageKind.SERIES }
                .distinctBy { "${it.source.name}:${it.id}" }.take(ENTITY_GROUP_CAP),
            narrators = entityRefs.filter { it.kind == org.readaloud.app.domain.model.EntityPageKind.NARRATOR }
                .distinctBy { "${it.source.name}:${it.id}" }.take(ENTITY_GROUP_CAP),
            genres = entityRefs.filter { it.kind == org.readaloud.app.domain.model.EntityPageKind.GENRE }
                .distinctBy { "${it.source.name}:${it.id}" }.take(ENTITY_GROUP_CAP),
            outcomes = fetches.map { it.outcome },
            entityFailures = fetches.flatMap { it.entityFailures },
            hasMore = if (textMode) {
                // Review remediation F5.0: fullPage comes from the page's own
                // raw fullness, never from books.size >= pageSize.
                fetches.any { it.fullPage }
            } else {
                fetches.any { it.books.isNotEmpty() }
            },
            cached = !networkMonitor.isCurrentlyOnline(),
            // F5 review fix 2: cache HITS while online are their own note -
            // the old `cached` flag claimed the device was offline.
            fromCache = fetches.any { it.fromCache },
            // F5 review fix 8: partial pages surface as a coverage note.
            partialPages = fetches.any { it.partial },
            coverageNote = coverageNote(fetches, query),
            localFacetCoverage = localActive,
        )
    }

    /**
     * Local facet filtering on the merged page (design 5.3): narration keeps
     * unknown explicit, duration ranges never fold unknowns in, and listening
     * status is recording-level local state.
     */
    private suspend fun applyLocalFacets(books: List<Book>, query: DiscoveryQuery): List<Book> {
        var result = books
        if (query.narration == NarrationType.HUMAN) {
            result = result.filter { it.narrationType != NarrationType.SYNTHETIC }
        }
        when (query.duration) {
            DurationFacet.SHORT ->
                result = result.filter { it.durationMs != null && it.durationMs!! < SHORT_MS }
            DurationFacet.MEDIUM ->
                result = result.filter {
                    it.durationMs != null && it.durationMs!! in MEDIUM_RANGE
                }
            DurationFacet.LONG ->
                result = result.filter { it.durationMs != null && it.durationMs!! > LONG_MS }
            DurationFacet.UNKNOWN -> result = result.filter { it.durationMs == null }
            DurationFacet.ANY -> Unit
        }
        if (query.listening != ListeningFacet.ANY) {
            // Design 4.2 (UNCHANGED by contract): the listening facet reflects
            // true listening state - removal must not flip a book's
            // started/finished classification.
            val started = playbackRepository.observeAllPositions().first()
                .map { "${it.bookSource.name}:${it.bookId}" }.toSet()
            val finished = playbackRepository.observeContinueListening(includeFinished = true).first()
                .filter { it.isFinished }
                .map { "${it.book.source.name}:${it.book.id}" }
                .toSet()
            result = result.filter { book ->
                val key = book.source.name + ":" + book.id
                when (query.listening) {
                    ListeningFacet.NOT_STARTED -> key !in started
                    ListeningFacet.IN_PROGRESS -> key in started && key !in finished
                    ListeningFacet.COMPLETED -> key in finished
                    ListeningFacet.ANY -> true
                }
            }
        }
        return result
    }

    /** One source's slice of the fan-out: books, entity refs, outcome. */
    private class SourceFetch(
        val books: List<Book>,
        val entityRefs: List<EntityRef>,
        val entityFailures: List<org.readaloud.app.domain.model.EntitySearchFailure>,
        val outcome: SourceOutcome,
        val fullPage: Boolean,
        val fromCache: Boolean = false,
        /** F5 review fix 8: the page knew it was incomplete; the outcome reports it. */
        val partial: Boolean = false,
        /** Review round 2, major 5: the NEXT SOURCE PAGE the page names (its
         *  cursor as an int); null when the page names none. */
        val nextSourcePage: Int? = null,
    )

    private suspend fun fetchSource(
        source: BookSource,
        query: DiscoveryQuery,
        settings: AppSettings,
    ): SourceFetch {
        val failed: (SourceStatus, String) -> SourceFetch = { status, detail ->
            SourceFetch(emptyList(), emptyList(), emptyList(), SourceOutcome(source, status, detail), false)
        }
        // Review remediation M13: the per-source timeout is raised for
        // Knigavuhe, whose page includes candidate validation (its budget is
        // shared across the query's genres, not multiplied per genre).
        val timeout = if (source == BookSource.KNIGAVUHE) KNIGAVUHE_TIMEOUT_MS else SOURCE_TIMEOUT_MS
        // Review round 2, major 5: a load-more page passes the source the
        // cursor its LAST page returned; a source whose index is exhausted is
        // skipped without a request.
        val session = sessionFor(query)
        val cursorState = session[source]
        if (query.page > 0 && cursorState?.exhausted == true) {
            return SourceFetch(
                emptyList(), emptyList(), emptyList(),
                SourceOutcome(source, SourceStatus.OK), false,
            )
        }
        val pageOverride = cursorState?.nextPage
        val fetched = withTimeoutOrNull(timeout) {
            catching { doFetch(source, query, settings, pageOverride) }
        }
        val result = fetched?.fold(
            onSuccess = { it },
            onFailure = { t ->
                when (t) {
                    // Review round 2, major 3: the typed rate-limit error gets
                    // its own per-source outcome - the screen can name it.
                    is org.readaloud.app.data.remote.RateLimitException ->
                        failed(SourceStatus.RATE_LIMITED, "rate limited")
                    is org.readaloud.app.domain.model.OfflineException ->
                        failed(SourceStatus.OFFLINE, "offline")
                    else -> failed(SourceStatus.FAILED, t.message ?: "Search failed")
                }
            },
        ) ?: failed(SourceStatus.TIMED_OUT, "timed out")
        // Remember where THIS source continues (or ends) for the session.
        rememberCursor(session, source, query, pageOverride, result)
        return result
    }

    // --- Per-source cursor session (review round 2, major 5; F7.2's repository half) ---

    private class CursorState(val nextPage: Int, val exhausted: Boolean)

    private val sessions =
        java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.ConcurrentHashMap<BookSource, CursorState>>()

    /** One query identity: everything that changes a page's results, page excluded. */
    private fun sessionKey(query: DiscoveryQuery): String = listOf(
        query.text.trim().lowercase(),
        query.genres.sorted().joinToString(","),
        query.languages.sorted().joinToString(","),
        query.languagesAll,
        query.narration,
        query.duration,
        query.listening,
        query.sort,
        query.pageSize,
        query.sources.sorted().joinToString(","),
    ).joinToString("|")

    private fun sessionFor(query: DiscoveryQuery): java.util.concurrent.ConcurrentHashMap<BookSource, CursorState> {
        val key = sessionKey(query)
        if (query.page == 0) {
            // A fresh search opens a new session; stale ones drop out.
            sessions.entries.removeIf { it.key != key && it.value !== sessions[key] }
            sessions[key] = java.util.concurrent.ConcurrentHashMap()
        }
        return sessions.getOrPut(key) { java.util.concurrent.ConcurrentHashMap() }
    }

    private fun rememberCursor(
        session: java.util.concurrent.ConcurrentHashMap<BookSource, CursorState>,
        source: BookSource,
        query: DiscoveryQuery,
        pageOverride: Int?,
        result: SourceFetch,
    ) {
        if (result.outcome.status != SourceStatus.OK) return
        val usedPage = pageOverride ?: query.page
        val nextState = when {
            // Cursor mode: the source names its own next page (Knigavuhe's
            // over-fetch cursor, IA/LibriVox/akniga page cursors).
            result.nextSourcePage != null -> CursorState(result.nextSourcePage, exhausted = false)
            // Page semantics: no cursor but the raw page was full.
            result.fullPage -> CursorState(usedPage + 1, exhausted = false)
            // The source's index ended: skip it on later load-more pages.
            else -> CursorState(usedPage, exhausted = true)
        }
        session[source] = nextState
    }

    private suspend fun doFetch(
        source: BookSource,
        query: DiscoveryQuery,
        settings: AppSettings,
        pageOverride: Int?,
    ): SourceFetch {
        // The page this source reads: the session's cursor when present,
        // else the query's page (review round 2, major 5).
        val usedPage = pageOverride ?: query.page
        // Genre mode: only sources whose own vocabulary contains a selected
        // genre can enforce it; others are reported, never silently unfiltered.
        if (query.genres.isNotEmpty() && query.text.isBlank()) {
            val vocabulary = catching { entitySearchRepository.genreSuggestions(source) }
                .getOrDefault(emptyList())
            val enforced = query.genres.filter { g ->
                vocabulary.any { it.equals(g, ignoreCase = true) }
            }
            if (enforced.isEmpty()) {
                return SourceFetch(
                    emptyList(), emptyList(), emptyList(),
                    SourceOutcome(source, SourceStatus.UNSUPPORTED, "genre-unsupported"), false,
                )
            }
            // Review remediation M13: ONE validation deadline covers every
            // selected genre, carried on the query (Knigavuhe consumes it).
            // F5 review fix 1: a genre that fails AFTER earlier ones succeeded
            // makes the page PARTIAL (its books still show), not FAILED; the
            // pages' cache flags OR together (F5 review fix 16).
            val deadline = System.currentTimeMillis() + GENRE_VALIDATION_BUDGET_MS
            val books = mutableListOf<Book>()
            val seen = mutableSetOf<String>()
            var fullPage = false
            var partial = false
            var fromCache = false
            var anyGenreSucceeded = false
            var lastFailure: String? = null
            for (genre in enforced) {
                val pageResult = try {
                    bookRepository.search(
                        SearchQuery(
                            query = "",
                            source = source,
                            genre = genre,
                            page = usedPage,
                            pageSize = query.pageSize,
                            languageOverride = languageOverride(query),
                            deadlineAt = deadline,
                        ),
                    )
                } catch (t: Throwable) {
                    if (t is kotlin.coroutines.cancellation.CancellationException) throw t
                    if (anyGenreSucceeded) {
                        // Earlier genres produced books: this genre is lost,
                        // the page stays honest about the gap.
                        partial = true
                        lastFailure = t.message ?: genre
                        continue
                    }
                    throw t
                }
                anyGenreSucceeded = true
                fullPage = fullPage || pageResult.fullPage
                partial = partial || pageResult.partial
                fromCache = fromCache || pageResult.fromCache
                for (book in pageResult.books) {
                    if (seen.add("${book.source.name}:${book.id}")) books.add(book)
                }
            }
            return SourceFetch(
                books = postFilterLanguage(books, query),
                entityRefs = emptyList(),
                entityFailures = emptyList(),
                outcome = when {
                    books.isEmpty() && partial ->
                        SourceOutcome(source, SourceStatus.FAILED, lastFailure ?: "genre pages incomplete")
                    partial -> SourceOutcome(source, SourceStatus.OK, "partial")
                    else -> SourceOutcome(source, SourceStatus.OK)
                },
                fullPage = fullPage,
                fromCache = fromCache,
                partial = partial,
            )
        }

        val text = query.text.trim()
        val page = if (text.isEmpty()) {
            // Idle browse: the merged feed, each source on its own cursor;
            // the language override rides along (review round 2, major 4).
            bookRepository.getNewReleases(source, page = usedPage, languageOverride = languageOverride(query))
        } else {
            bookRepository.search(
                SearchQuery(
                    query = text,
                    source = source,
                    page = usedPage,
                    pageSize = query.pageSize,
                    audioType = if (source == BookSource.INTERNET_ARCHIVE) query.iaAudioType
                    else org.readaloud.app.domain.model.IaAudioType.ALL,
                    languageOverride = languageOverride(query),
                ),
            )
        }
        val books = page.books
        val filtered = if (source == BookSource.INTERNET_ARCHIVE) {
            // IA enforces language natively (639-2 clause); no local post-filter.
            books
        } else {
            postFilterLanguage(books, query)
        }

        // Entity fan-out rides the text query for sources that support it.
        var entityRefs: List<EntityRef> = emptyList()
        var entityFailures: List<org.readaloud.app.domain.model.EntitySearchFailure> = emptyList()
        if (text.isNotEmpty() && query.focus != DiscoveryFocus.BOOKS &&
            entitySearchRepository.supports(source)
        ) {
            val entities = catching { entitySearchRepository.search(text, source) }.getOrNull()
            if (entities != null && !entities.isEmpty) {
                entityRefs = entities.authors + entities.series + entities.narrators + entities.genres
            } else if (entities == null) {
                entityFailures = listOf(
                    org.readaloud.app.domain.model.EntitySearchFailure(
                        source,
                        "Entity search failed",
                    ),
                )
            } else {
                entityFailures = entities.failures
            }
        }

        return SourceFetch(
            books = filtered,
            entityRefs = entityRefs,
            entityFailures = entityFailures,
            // F5 review fix 8: a source's PARTIAL page is an OK outcome that
            // says so - the books on screen are real, the gaps are named.
            outcome = if (page.partial) {
                SourceOutcome(source, SourceStatus.OK, "partial")
            } else {
                SourceOutcome(source, SourceStatus.OK)
            },
            // Review remediation F5.0: fullPage is the source page's own
            // verdict; fromCache flows through for honest caching labels.
            fullPage = page.fullPage,
            fromCache = page.fromCache,
            partial = page.partial,
            // Review round 2, major 5: the source's own continuation cursor.
            nextSourcePage = page.nextCursor?.trim()?.toIntOrNull(),
        )
    }

    /**
     * Local language post-filter for sources without a native filter: matching
     * books stay, unknown-language books stay (explicit, never guessed), and
     * known mismatches drop (design 5.3 "unknown explicit"). Tags compare by
     * PRIMARY subtag (review round 2, item 8): "en-US" satisfies "en".
     */
    private fun postFilterLanguage(books: List<Book>, query: DiscoveryQuery): List<Book> {
        if (query.languagesAll) return books
        val override = query.languages
        if (override.isEmpty()) return books
        val wanted = override.mapNotNull { LanguageTags.primarySubtag(it) }.toSet()
        return books.filter { book ->
            val language = book.language
            language.isNullOrBlank() || LanguageTags.primarySubtag(language) in wanted
        }
    }

    private fun languageOverride(query: DiscoveryQuery): List<String>? =
        if (query.languagesAll) emptyList()
        else if (query.languages.isNotEmpty()) query.languages
        else null // null = each source's stored preference default

    /** Honest coverage line when a facet cannot be enforced everywhere. */
    private fun coverageNote(fetches: List<SourceFetch>, query: DiscoveryQuery): String? {
        if (query.genres.isNotEmpty() && query.text.isBlank() &&
            fetches.any { it.outcome.status == SourceStatus.UNSUPPORTED &&
                it.outcome.detail == "genre-unsupported" }
        ) {
            return "genre-coverage"
        }
        return null
    }

    private companion object {
        const val SOURCE_TIMEOUT_MS = 8_000L
        /** Raised Knigavuhe per-source timeout (review remediation M13): its
         * page includes candidate validation within the shared genre budget. */
        const val KNIGAVUHE_TIMEOUT_MS = 15_000L
        /** ONE validation deadline across the query's selected genres (M13). */
        const val GENRE_VALIDATION_BUDGET_MS = 6_000L
        const val ENTITY_GROUP_CAP = 20
        const val SHORT_MS = 2L * 60 * 60 * 1000
        const val LONG_MS = 10L * 60 * 60 * 1000
        val MEDIUM_RANGE = SHORT_MS..LONG_MS
    }
}