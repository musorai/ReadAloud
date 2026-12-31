// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.readaloud.app.data.remote.NetworkMonitor
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryGenres
import org.readaloud.app.domain.model.DiscoveryQuery
import org.readaloud.app.domain.model.DiscoveryResults
import org.readaloud.app.domain.model.DiscoveryScope
import org.readaloud.app.domain.model.DiscoverySort
import org.readaloud.app.domain.model.DurationFacet
import org.readaloud.app.domain.model.EntitySearchFailure
import org.readaloud.app.domain.model.LanguageTags
import org.readaloud.app.domain.model.ListeningFacet
import org.readaloud.app.domain.model.NarrationType
import org.readaloud.app.domain.model.EntityPageKind
import org.readaloud.app.domain.model.EntityRef
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.model.SourceOutcome
import org.readaloud.app.domain.model.SourcePage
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
    private val offlineCatalogue: OfflineCatalogue? = null,
) : DiscoveryRepository {

    private val availabilitySlots = Semaphore(2)

    override suspend fun findAvailability(query: DiscoveryQuery): DiscoveryResults =
        searchOnce(query.copy(includeEntities = false), streaming = false, availability = true).last()

    override suspend fun enabledSources(): List<BookSource> =
        DiscoveryScope.enabledSources(settingsRepository.settings.first())

    override suspend fun search(query: DiscoveryQuery): DiscoveryResults =
        // B2: the non-streaming API (Home feed, saved-search lanes, ShelfList,
        // BookDetail recordings, work page, the scanner) keeps the SHORT
        // per-source budgets - LibriVox 8s, Knigavuhe 15s, default 8s - so a
        // slow LibriVox cannot park a lane for 30s.
        searchOnce(query, streaming = false).last()

    /**
     * B2: per-source budgets depend on the CALLER. The Discover screen
     * streams ([streaming] = true) and can afford LibriVox's 30s answers;
     * the non-streaming [search] keeps 8s. The budget is passed into the
     * source through SearchQuery.deadlineAt (B2: the two constants are no
     * longer coupled across files - LibriVox derives its author budget from
     * this deadline).
     */
    private fun sourceTimeoutMs(source: BookSource, streaming: Boolean): Long = when (source) {
        BookSource.KNIGAVUHE -> KNIGAVUHE_TIMEOUT_MS
        BookSource.LIBRIVOX -> if (streaming) LIBRIVOX_STREAM_TIMEOUT_MS else LIBRIVOX_TIMEOUT_MS
        else -> SOURCE_TIMEOUT_MS
    }

    /** Scoped sources for [query], with the design-7.1 explanations. */
    private fun scopedSources(
        query: DiscoveryQuery,
        settings: AppSettings,
    ): Pair<List<BookSource>, org.readaloud.app.domain.model.DiscoveryResults?> {
        val enabled = DiscoveryScope.enabledSources(settings)
        val scoped = if (query.sources.isEmpty()) enabled else enabled.filter { it in query.sources }
        if (query.sources.isNotEmpty() && scoped.isEmpty()) {
            // Design 7.1: explain, with a way to manage sources; never fall back.
            val explained = org.readaloud.app.domain.model.DiscoveryResults(
                outcomes = query.sources.map {
                    SourceOutcome(it, SourceStatus.UNSUPPORTED, "disabled-or-unconfigured")
                },
                scopeNote = "disabled-or-unconfigured",
                complete = true,
            )
            return Pair(emptyList(), explained)
        }
        if (scoped.isEmpty()) {
            // Zero enabled sources: the screen shows the manage-sources CTA.
            return Pair(emptyList(), org.readaloud.app.domain.model.DiscoveryResults(complete = true))
        }
        return Pair(scoped, null)
    }

    /**
     * B3 (owner decision): streams per-source snapshots. Every source runs in
     * parallel with its own budget; after EACH source completes (ok, partial,
     * failed, timed out) one snapshot is emitted: the merge of all sources
     * finished so far, their outcomes, and [DiscoveryResults.pendingSources]
     * for the rest. Snapshots are built and sent under a [sendMutex] so two
     * concurrent completions cannot send out of order; a slower source's copy
     * of a work may replace a visible row (accepted: the COMPLETE emission
     * must equal what search() returns).
     */
    override fun searchStream(query: DiscoveryQuery): Flow<DiscoveryResults> =
        searchOnce(query, streaming = true)

    /**
     * The single streaming implementation. Exactly ONE complete emission per
     * stream: sent after every source AND the entity fan-out finished. All
     * intermediate snapshots carry complete = false.
     */
    private fun searchOnce(
        query: DiscoveryQuery,
        streaming: Boolean,
        availability: Boolean = false,
    ): Flow<DiscoveryResults> =
        kotlinx.coroutines.flow.channelFlow {
            val settings = settingsRepository.settings.first()
            val (scoped, early) = scopedSources(query, settings)
            if (early != null) {
                send(early) // explained / zero-source results are complete by definition
                return@channelFlow
            }
            val catalogue = offlineCatalogue
            if (catalogue != null && query.useCatalogueIndex && !availability && !networkMonitor.isCurrentlyOnline()) {
                val saved = scoped.map { source ->
                    val cursor = query.cursors[source]
                    val partition = catalogue.partition(source, settings)
                    val page = if (cursor == "" || partition == null) SourcePage(emptyList())
                    else catalogue.read(source, partition, query, settings, cursor?.toIntOrNull() ?: query.page)
                    val current = settingsRepository.settings.first()
                    val stillEligible = partition != null && partition == catalogue.partition(source, current)
                    val next = (cursor?.toIntOrNull() ?: query.page) + 1
                    SourceFetch(
                        books = if (stillEligible) page.books else emptyList(),
                        outcome = SourceOutcome(source, SourceStatus.OFFLINE),
                        fullPage = stillEligible && page.fullPage,
                        fromCache = stillEligible && page.books.isNotEmpty(),
                        continuation = if (stillEligible && page.fullPage) next.toString() else "",
                    )
                }
                val localFilters = query.narration == NarrationType.HUMAN ||
                    query.duration != DurationFacet.ANY || query.listening != ListeningFacet.ANY
                val result = buildResults(saved, null, query, emptyList(), localFilters, complete = true)
                send(result.copy(hasMore = saved.any { it.fullPage }, cached = true))
                return@channelFlow
            }
            val done = java.util.concurrent.ConcurrentHashMap<BookSource, SourceFetch>()
            val entityDone = java.util.concurrent.atomic.AtomicReference<EntityFetch?>(null)
            val sendMutex = kotlinx.coroutines.sync.Mutex()
            val snapshot: suspend (EntityFetch?) -> Unit = { entity ->
                sendMutex.withLock {
                    val fetches = scoped.mapNotNull { s -> done[s] }
                    val localActive = query.narration == NarrationType.HUMAN ||
                        query.duration != DurationFacet.ANY ||
                        query.listening != ListeningFacet.ANY
                    send(
                        buildResults(
                            fetches, entity, query,
                            pendingSources = scoped.filter { s2 -> !done.containsKey(s2) },
                            localActive = localActive,
                            complete = false,
                        ),
                    )
                }
            }
            coroutineScope {
                // The entity fan-out completes like a source: its snapshot
                // carries the entity refs once they are in.
                val entityJob = if (query.includeEntities && query.text.isNotBlank() && query.page == 0) {
                    launch {
                        entityDone.set(fetchEntityGroups(query.text.trim(), scoped))
                        snapshot(entityDone.get())
                    }
                } else {
                    null
                }
                scoped.map { source ->
                    launch {
                        suspend fun fetch(currentSettings: AppSettings): SourceFetch {
                            // The source budget starts when its work starts.
                            val deadline = System.currentTimeMillis() +
                                sourceTimeoutMs(source, streaming) - SOURCE_DEADLINE_MARGIN_MS
                            val result = fetchSource(source, query, currentSettings, deadline)
                            if (catalogue != null && query.useCatalogueIndex && !availability && !result.fromCache &&
                                result.outcome.status == SourceStatus.OK && result.books.isNotEmpty()
                            ) {
                                val partition = catalogue.partition(source, currentSettings)
                                if (partition != null && partition == catalogue.partition(source, settingsRepository.settings.first())) {
                                    catching { catalogue.record(source, partition, result.books) }
                                }
                            }
                            return result
                        }

                        done[source] = if (availability) {
                            availabilitySlots.withPermit {
                                val currentSettings = settingsRepository.settings.first()
                                if (DiscoveryScope.isEnabled(source, currentSettings)) {
                                    fetch(currentSettings)
                                } else {
                                    SourceFetch(emptyList(), SourceOutcome(source, SourceStatus.UNSUPPORTED), false)
                                }
                            }
                        } else {
                            fetch(settings)
                        }
                        snapshot(entityDone.get())
                    }
                }
                entityJob?.join()
            }
            // B1: the ONE complete emission - every source and the entity
            // fan-out have finished.
            send(
                buildResults(
                    scoped.mapNotNull { s -> done[s] },
                    entityDone.get(),
                    query,
                    pendingSources = emptyList(),
                    localActive = query.narration == NarrationType.HUMAN ||
                        query.duration != DurationFacet.ANY ||
                        query.listening != ListeningFacet.ANY,
                    complete = true,
                ),
            )
        }

    private suspend fun buildResults(
        bookFetches: List<SourceFetch>,
        entity: EntityFetch?,
        query: DiscoveryQuery,
        pendingSources: List<BookSource>,
        localActive: Boolean,
        complete: Boolean,
    ): DiscoveryResults {
        // Interleave providers before grouping. A recording outside the
        // query filters must never hide another eligible edition of its work.
        val interleaved = buildList {
            val maxLength = bookFetches.maxOfOrNull { it.books.size } ?: 0
            for (index in 0 until maxLength) {
                for (fetch in bookFetches) {
                    fetch.books.getOrNull(index)?.let(::add)
                }
            }
        }
        val rawRecordings = applyLocalFacets(interleaved, query)
        val filteredAll = rawRecordings.distinctBy { book ->
            book.workKey?.takeIf { it.isNotBlank() } ?: "${book.source.name}:${book.id}"
        }
        val filtered = when (query.sort) {
            DiscoverySort.TITLE -> filteredAll.sortedBy { it.title.lowercase() }
            DiscoverySort.AUTHOR -> filteredAll.sortedBy { it.author.lowercase() }
            DiscoverySort.DURATION ->
                filteredAll.sortedWith(compareBy({ it.durationMs == null }, { it.durationMs ?: 0L }))
            DiscoverySort.RECENT ->
                filteredAll.sortedWith(compareBy({ it.addedAt == null }, { -(it.addedAt ?: 0L) }))
            DiscoverySort.RELEASE ->
                filteredAll.sortedWith(compareBy({ it.releaseDate == null }, { -(it.releaseDate ?: 0L) }))
            else -> filteredAll // RELEVANCE keeps the merge order
        }
        val entityRefs = entity?.refs.orEmpty()
        val textMode = query.text.isNotBlank() || query.genres.isNotEmpty() || query.canonicalGenreIds.isNotEmpty()
        return DiscoveryResults(
            books = filtered,
            rawRecordings = rawRecordings,
            authors = entityRefs.filter { it.kind == EntityPageKind.AUTHOR }
                .distinctBy { "${it.source.name}:${it.id}" }.take(ENTITY_GROUP_CAP),
            series = entityRefs.filter { it.kind == EntityPageKind.SERIES }
                .distinctBy { "${it.source.name}:${it.id}" }.take(ENTITY_GROUP_CAP),
            narrators = entityRefs.filter { it.kind == EntityPageKind.NARRATOR }
                .distinctBy { "${it.source.name}:${it.id}" }.take(ENTITY_GROUP_CAP),
            genres = entityRefs.filter { it.kind == EntityPageKind.GENRE }
                .distinctBy { "${it.source.name}:${it.id}" }.take(ENTITY_GROUP_CAP),
            outcomes = bookFetches.map { it.outcome },
            entityFailures = entity?.failures.orEmpty(),
            hasMore = if (textMode) {
                // Review remediation F5.0: fullPage comes from the page's own
                // raw fullness, never from books.size >= pageSize.
                bookFetches.any { it.fullPage }
            } else {
                bookFetches.any { it.books.isNotEmpty() }
            },
            cached = !networkMonitor.isCurrentlyOnline(),
            // F5 review fix 2: cache HITS while online are their own note -
            // the old `cached` flag claimed the device was offline.
            fromCache = bookFetches.any { it.fromCache },
            // F5 review fix 8: partial pages surface as a coverage note.
            partialPages = bookFetches.any { it.partial },
            // F7.2 (review round 3, major 5): the stateless per-source
            // continuations the CALLER carries into the next load-more.
            continuations = bookFetches
                .filter { it.continuation != null }
                .associate { it.outcome.source to it.continuation!! },
            coverageNote = coverageNote(bookFetches, query),
            localFacetCoverage = localActive,
            pendingSources = pendingSources,
            complete = complete,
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
        if (query.duration != DurationFacet.ANY) {
            result = result.filter { query.duration.matches(it.durationMs) }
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
                query.listening.matches(started = key in started, finished = key in finished)
            }
        }
        return result
    }

    /** One source's slice of the fan-out: books, outcome and continuation. */
    private data class SourceFetch(
        val books: List<Book>,
        val outcome: SourceOutcome,
        val fullPage: Boolean,
        val fromCache: Boolean = false,
        /** F5 review fix 8: the page knew it was incomplete; the outcome reports it. */
        val partial: Boolean = false,
        /** F7.2: the NEXT SOURCE PAGE the page names (its cursor as an int);
         *  null when the page names none. */
        val nextSourcePage: Int? = null,
        /** F7.2: the stateless continuation string for the caller's cursor
         *  map (the next page, "" = exhausted, null = failed - start over). */
        val continuation: String? = null,
    )

    /** The entity fan-out's own slice (F7.4): refs and failures, separate timeout. */
    private class EntityFetch(
        val refs: List<EntityRef>,
        val failures: List<EntitySearchFailure>,
    )

    /**
     * The entity fan-out (F7.4, F7.10 review): one bounded, parallel entity
     * search per source that supports it. Per-source failures and timeouts
     * are isolated (a source that already answered keeps its refs); a source
     * without entity search contributes nothing rather than inventing
     * groups. [catching] wraps the per-source timeout OUTSIDE
     * `withTimeoutOrNull`, per its KDoc.
     */
    private suspend fun fetchEntityGroups(
        text: String,
        scoped: List<BookSource>,
    ): EntityFetch = coroutineScope {
        val results = scoped.map { source ->
            async {
                if (!entitySearchRepository.supports(source)) {
                    return@async source to (null to emptyList<EntitySearchFailure>())
                }
                val entities = catching {
                    withTimeoutOrNull(ENTITY_TIMEOUT_MS) {
                        entitySearchRepository.search(text, source)
                    }
                }.getOrNull()
                when {
                    entities == null ->
                        source to (null to listOf(EntitySearchFailure(source, "Entity search failed")))
                    !entities.isEmpty ->
                        source to (
                            (
                                entities.authors + entities.series + entities.narrators +
                                    entities.genres
                                ) to entities.failures
                            )
                    else -> source to (emptyList<EntityRef>() to entities.failures)
                }
            }
        }.awaitAll()
        EntityFetch(
            refs = results.flatMap { it.second.first.orEmpty() },
            failures = results.flatMap { it.second.second },
        )
    }

    private suspend fun fetchSource(
        source: BookSource,
        query: DiscoveryQuery,
        settings: AppSettings,
        deadline: Long,
    ): SourceFetch {
        val failed: (SourceStatus, String) -> SourceFetch = { status, detail ->
            SourceFetch(emptyList(), SourceOutcome(source, status, detail), false)
        }
        // B2/N1: the deadline comes from the CALLER already margin-adjusted
        // (1s before the outer budget); the source reads it through
        // SearchQuery.deadlineAt. The OUTER timeout stays the full budget.
        val timeout = deadline - System.currentTimeMillis() + SOURCE_DEADLINE_MARGIN_MS
        // F7.2 (review round 3, major 5): the source's own cursor from the
        // caller-carried map. "" = exhausted (skipped without a request);
        // an ABSENT source starts at its page 0 - on a load-more that means
        // it failed earlier and the ViewModel had no cursor to keep (a kept
        // cursor is never absent: the ViewModel merges continuations over its
        // map, so a failed source RETRIES its own next page).
        val cursor = query.cursors[source]
        if (cursor == "") {
            // Exhausted on a previous page: skipped, and it STAYS exhausted
            // in the continuation the caller carries forward.
            return SourceFetch(
                emptyList(), SourceOutcome(source, SourceStatus.OK), false,
                continuation = "",
            )
        }
        val usedPage = cursor?.toIntOrNull() ?: 0
        val fetched = withTimeoutOrNull(timeout) {
            catching { doFetch(source, query, settings, usedPage, deadline) }
        }
        val result = fetched?.fold(
            onSuccess = { it },
            onFailure = { t ->
                when (t) {
                    // Review round 2, major 3: the typed rate-limit error gets
                    // its own per-source outcome - the screen can name it.
                    is org.readaloud.app.data.remote.RateLimitException ->
                        failed(SourceStatus.RATE_LIMITED, "rate limited")
                    // F5 review fix 11: offline is its own outcome.
                    is org.readaloud.app.domain.model.OfflineException ->
                        failed(SourceStatus.OFFLINE, "offline")
                    // Review B6: the throwable is logged before the detail is
                    // replaced - the cause never disappears into the outcome.
                    else -> {
                        // Review N2: Log.w WITHOUT any query text (the log
                        // carries only the source and the throwable). catching
                        // keeps android.util.Log JVM-test-safe (not mocked).
                        catching {
                            android.util.Log.w("DiscoverySource", "source $source failed", t)
                        }
                        failed(SourceStatus.FAILED, "unavailable")
                    }
                }
            },
        ) ?: failed(SourceStatus.TIMED_OUT, "did not respond in time")
        // F7.2: compute the STATELESS continuation the caller carries forward.
        // A FAILED/TIMED_OUT/RATE_LIMITED source gets NO continuation: its
        // next load-more starts at its page 0 again (m4).
        val continuation = when {
            result.outcome.status != SourceStatus.OK -> null
            result.nextSourcePage != null -> result.nextSourcePage.toString()
            result.fullPage -> (usedPage + 1).toString()
            else -> "" // the source's index ended for this query
        }
        return result.copy(continuation = continuation)
    }

    private suspend fun doFetch(
        source: BookSource,
        query: DiscoveryQuery,
        settings: AppSettings,
        usedPage: Int,
        deadline: Long,
    ): SourceFetch {
        // Genre mode: only sources whose own vocabulary contains a selected
        // genre can enforce it; others are reported, never silently unfiltered.
        // Canonical IDs resolve through DiscoveryGenres.action per source;
        // legacy query.genres stays verbatim raw provider tokens.
        if (query.text.isBlank() && (query.canonicalGenreIds.isNotEmpty() || query.genres.isNotEmpty())) {
            val requested = if (query.canonicalGenreIds.isNotEmpty()) {
                query.canonicalGenreIds.mapNotNull { DiscoveryGenres.action(it, source) }.distinct()
            } else {
                query.genres
            }
            val vocabulary = if (requested.isEmpty()) {
                emptyList()
            } else {
                catching { entitySearchRepository.genreSuggestions(source) }
                    .getOrDefault(emptyList())
            }
            val enforced = requested.filter { g ->
                vocabulary.any { it.equals(g, ignoreCase = true) }
            }
            if (enforced.isEmpty()) {
                return SourceFetch(
                    emptyList(),
                    SourceOutcome(source, SourceStatus.UNSUPPORTED, "genre-unsupported"),
                    false,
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
                val page = try {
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
                fullPage = fullPage || page.fullPage
                partial = partial || page.partial
                fromCache = fromCache || page.fromCache
                for (book in page.books) {
                    if (seen.add("${book.source.name}:${book.id}")) books.add(book)
                }
            }
            return SourceFetch(
                books = postFilterLanguage(books, query),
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
                    deadlineAt = deadline,
                    useQueryCache = query.useCatalogueIndex,
                ),
            )
        }
        val filtered = if (source == BookSource.INTERNET_ARCHIVE) {
            // IA enforces language natively (639-2 clause); no local post-filter.
            page.books
        } else {
            postFilterLanguage(page.books, query)
        }

        return SourceFetch(
            books = filtered,
            // F5 review fix 8: a source's PARTIAL page is an OK outcome that
            // says so - the books on screen are real, the gaps are named.
            outcome = if (page.partial) {
                SourceOutcome(source, SourceStatus.OK, "partial")
            } else {
                SourceOutcome(source, SourceStatus.OK)
            },
            // Review remediation F5.0: fullPage is the source page's own
            // verdict, never books.size >= pageSize.
            fullPage = page.fullPage,
            fromCache = page.fromCache,
            partial = page.partial,
            // F7.2: the source's own continuation cursor.
            nextSourcePage = page.nextCursor?.trim()?.toIntOrNull(),
        )
    }

    /**
     * Local language post-filter for sources without a native filter: matching
     * books stay, unknown-language books stay (explicit, never guessed), and
     * known mismatches drop (design 5.3 "unknown explicit").
     */
    private fun postFilterLanguage(books: List<Book>, query: DiscoveryQuery): List<Book> {
        if (query.languagesAll) return books
        val override = query.languages
        if (override.isEmpty()) return books
        // Review round 2, item 8: tags compare by PRIMARY subtag - "en-US"
        // satisfies an "en" preference.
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
        if ((query.genres.isNotEmpty() || query.canonicalGenreIds.isNotEmpty()) && query.text.isBlank() &&
            fetches.any { it.outcome.status == SourceStatus.UNSUPPORTED &&
                it.outcome.detail == "genre-unsupported" }
        ) {
            return "genre-coverage"
        }
        return null
    }

    private companion object {
        const val SOURCE_TIMEOUT_MS = 8_000L

        /** B2: search()'s LibriVox budget (non-streaming callers). */
        const val LIBRIVOX_TIMEOUT_MS = 8_000L

        /** Review N1: the source's own deadline ends this margin before the
         *  outer timeout, so the source's partial path always wins. */
        const val SOURCE_DEADLINE_MARGIN_MS = 1_000L

        /** Review remediation M13: Knigavuhe's page includes candidate
         *  validation with ONE budget shared across the query's genres. */
        const val KNIGAVUHE_TIMEOUT_MS = 15_000L

        /** Review round B2 (streaming): a slow source no longer holds the
         *  others - the Discover screen streams per source, so LibriVox's
         *  13-45s answers only delay its own snapshot. The non-streaming
         *  [LIBRIVOX_TIMEOUT_MS] (8s) serves search()'s short-budget callers. */
        const val LIBRIVOX_STREAM_TIMEOUT_MS = 30_000L

        /** F5 review fix 1/16: the genre pages' shared validation deadline. */
        const val GENRE_VALIDATION_BUDGET_MS = 6_000L

        /** The entity fan-out's own deadline (F7.4); books never wait on it. */
        const val ENTITY_TIMEOUT_MS = 5_000L
        const val ENTITY_GROUP_CAP = 20
    }
}