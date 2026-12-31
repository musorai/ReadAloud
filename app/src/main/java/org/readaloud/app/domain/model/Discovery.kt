// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

/**
 * Unified catalogue discovery models (UNIFIED_DISCOVER_DESIGN.md sections
 * 5-7). One logical catalogue boundary composes the enabled sources; the
 * models below carry the common query intent and the honest merged result
 * state (per-source outcomes, partial coverage, scope notes).
 */

/** Result grouping the user focused on; type tabs narrow results, not providers. */
enum class DiscoveryFocus {
    ALL,
    BOOKS,
    AUTHORS,
    SERIES,
    NARRATORS,
    GENRES,
    ;

    companion object {
        fun fromStored(value: String?): DiscoveryFocus =
            entries.firstOrNull { it.name == value } ?: ALL
    }
}

/**
 * Availability-first mode (design 5.4). AVAILABLE shows recordings known from
 * enabled sources; EXPANDED adds metadata-only works from the external
 * bibliographic service (wired in U5; the query carries it from now on).
 */
enum class DiscoveryMode {
    AVAILABLE,
    EXPANDED,
    ;

    companion object {
        fun fromStored(value: String?): DiscoveryMode =
            entries.firstOrNull { it.name == value } ?: AVAILABLE
    }
}

/**
 * Duration ranges for the filter sheet (design 5.3). Applied locally on the
 * merged results (sources cannot all enforce it), with unknown durations kept
 * separate - never folded into a range.
 */
enum class DurationFacet {
    ANY,
    SHORT,   // under 2 hours
    MEDIUM,  // 2 to 10 hours
    LONG,    // over 10 hours
    UNKNOWN, // duration not stated by the source
    ;

    fun matches(durationMs: Long?): Boolean = when (this) {
        ANY -> true
        SHORT -> durationMs != null && durationMs < TWO_HOURS_MS
        MEDIUM -> durationMs != null && durationMs in TWO_HOURS_MS..TEN_HOURS_MS
        LONG -> durationMs != null && durationMs > TEN_HOURS_MS
        UNKNOWN -> durationMs == null
    }

    companion object {
        private const val TWO_HOURS_MS = 2L * 60 * 60 * 1000
        private const val TEN_HOURS_MS = 10L * 60 * 60 * 1000

        fun fromStored(value: String?): DurationFacet =
            entries.firstOrNull { it.name == value } ?: ANY
    }
}

/**
 * Listening status at the recording level (design 5.3): derived from local
 * playback state only. Work-level semantics would need verified work identity,
 * which does not exist without enrichment - not invented here.
 */
enum class ListeningFacet {
    ANY,
    NOT_STARTED,
    IN_PROGRESS,
    COMPLETED,
    ;

    fun matches(started: Boolean, finished: Boolean): Boolean = when (this) {
        ANY -> true
        NOT_STARTED -> !started
        IN_PROGRESS -> started && !finished
        COMPLETED -> finished
    }

    companion object {
        fun fromStored(value: String?): ListeningFacet =
            entries.firstOrNull { it.name == value } ?: ANY
    }
}

/** Ordering intents; relevance stays the provider-native order, never compared across sources. */
enum class DiscoverySort {
    RELEVANCE,
    TITLE,
    AUTHOR,
    DURATION,
    RECENT,
    RELEASE,
    ;

    companion object {
        fun fromStored(value: String?): DiscoverySort =
            entries.firstOrNull { it.name == value } ?: RELEVANCE
    }
}

/** Per-source outcome of one federated query; failures never blank other sources. */
enum class SourceStatus {
    OK,
    FAILED,
    OFFLINE,
    TIMED_OUT,
    UNSUPPORTED,
    /** The source answered HTTP 429 (RetryInterceptor's typed error, review round 2, major 3). */
    RATE_LIMITED,
    ;
}

data class SourceOutcome(
    val source: BookSource,
    val status: SourceStatus,
    /** Honest detail for the coverage line ("unavailable", "timed out", ...). */
    val detail: String? = null,
)

/**
 * Merges one page's outcomes into the outcomes accumulated so far (the
 * paginated/append load path).
 *
 * A source that succeeded on ANY loaded page counts as searched: its books
 * are on screen, so the coverage banner must never claim it unavailable
 * (the contradiction reported from the field: "Internet Archive unavailable"
 * beside Internet Archive results). A failure is reported only for sources
 * that never succeeded across the loaded pages; the newest failure detail
 * wins among failures.
 */
fun mergePageOutcomes(
    previous: List<SourceOutcome>,
    page: List<SourceOutcome>,
): List<SourceOutcome> {
    val result = previous.toMutableList()
    for (outcome in page) {
        val idx = result.indexOfFirst { it.source == outcome.source }
        if (idx == -1) {
            result.add(outcome)
        } else {
            val existing = result[idx]
            result[idx] = when {
                existing.status == SourceStatus.OK -> existing
                outcome.status == SourceStatus.OK ->
                    SourceOutcome(outcome.source, SourceStatus.OK, null)
                else -> outcome
            }
        }
    }
    return result
}

/**
 * The common query intent (design 7.1): text, focus, facets, sort, pagination
 * and source scope in one shape. [sources] empty means "all enabled"; a
 * non-empty scope intersects with enablement, and a query scoped to a
 * disabled source is explained, never silently broadened.
 */
data class DiscoveryQuery(
    val text: String = "",
    val focus: DiscoveryFocus = DiscoveryFocus.ALL,
    /** Facet scope; empty = all enabled sources. */
    val sources: List<BookSource> = emptyList(),
    /** Normalised language tags; empty = the UI default (preferred languages). */
    val languages: List<String> = emptyList(),
    /** True overrides language filtering entirely ("All languages"). */
    val languagesAll: Boolean = false,
    val genres: List<String> = emptyList(),
    /**
     * Narration facet: HUMAN excludes synthetic recordings and KEEPS unknown
     * (explicit, never silently treated as human - the existing product-doc
     * rule); null/ANY keeps everything with labels.
     */
    val narration: NarrationType? = null,
    val duration: DurationFacet = DurationFacet.ANY,
    val listening: ListeningFacet = ListeningFacet.ANY,
    val mode: DiscoveryMode = DiscoveryMode.AVAILABLE,
    val sort: DiscoverySort = DiscoverySort.RELEVANCE,
    val page: Int = 0,
    val pageSize: Int = 20,
    /** IA-only audio-type preference (owner decision 2026-12-06). */
    val iaAudioType: IaAudioType = IaAudioType.ALL,
    /**
     * F7.2 per-source cursors (review round 3, major 5): the continuation
     * each source named on its PREVIOUS page, carried by the CALLER (the
     * ViewModel) - the repository keeps no session state. Values: a numeric
     * string is the source's next page; "" means the source is exhausted
     * (skipped without a request); an ABSENT source starts at its page 0 -
     * on a load-more that means it FAILED earlier and the ViewModel had no
     * cursor to keep (a source the ViewModel still HAS a cursor for is never
     * absent).
     */
    val cursors: Map<BookSource, String> = emptyMap(),
    /**
     * Entity groups ride the query only for callers that show them (F7.10
     * review): the Discover screen always requests them; the Home pinned
     * lanes and the work-page availability check never do, so they skip the
     * fan-out entirely. The stored [focus] is view-only and no longer gates
     * the fetch.
     */
    val includeEntities: Boolean = true,
    val useCatalogueIndex: Boolean = true,
    /**
     * Canonical genre IDs from [DiscoveryGenres.ALL], resolved per source via
     * [DiscoveryGenres.action] at execution time. Distinct from [genres], which
     * carries legacy provider-specific raw tokens (slugs, labels); when both
     * are non-empty the canonical IDs drive the per-source action tokens.
     */
    val canonicalGenreIds: List<String> = emptyList(),
)

/**
 * Merged, deduplicated results with per-source provenance. [books] keep their
 * own source identity; entity hits stay provider-scoped (no cross-source
 * identity merging without verification, design 6).
 */
data class DiscoveryResults(
    val books: List<Book> = emptyList(),
    /**
     * The preserved per-recording rows (discovery design section 4): every
     * raw matched option through federation and page append, facet-filtered
     * per recording so a valid alternate survives even when the work-deduped
     * representative did not match. The legacy [books] projection stays for
     * existing callers. Grouping into works happens AFTER filtering, on
     * verified evidence only.
     */
    val rawRecordings: List<Book> = emptyList(),
    val authors: List<EntityRef> = emptyList(),
    val series: List<EntityRef> = emptyList(),
    val narrators: List<EntityRef> = emptyList(),
    val genres: List<EntityRef> = emptyList(),
    val outcomes: List<SourceOutcome> = emptyList(),
    /** Entity fan-out failures; book results survive them (existing isolation). */
    val entityFailures: List<EntitySearchFailure> = emptyList(),
    val hasMore: Boolean = false,
    /** Results served from cache (offline); never labelled confirmed live. */
    val cached: Boolean = false,
    /** F5 review fix 2: cache HITS while online, noted separately from offline. */
    val fromCache: Boolean = false,
    /** F5 review fix 8: at least one source's PAGE reported itself partial
     *  (distinct from the computed [partial], which judges whole sources). */
    val partialPages: Boolean = false,
    /**
     * B3 streaming (owner decision): sources still running while this
     * snapshot was emitted.
     */
    val pendingSources: List<BookSource> = emptyList(),
    /**
     * B1 (review): TRUE on the ONE emission after every source and the
     * entity fan-out finished - the snapshot that equals
     * [org.readaloud.app.domain.repository.DiscoveryRepository.search].
     * Intermediate snapshots are complete = false even when pendingSources
     * happens to be empty (the last source's own snapshot can precede the
     * entity fan-out).
     */
    val complete: Boolean = false,
    /**
     * F7.2 per-source continuations (review round 3, major 5): the cursor
     * each fetched source continues at - a numeric string (its next page),
     * or "" when its index ended. A source that FAILED, TIMED OUT or was
     * RATE LIMITED is ABSENT: the ViewModel keeps its PREVIOUS cursor, so
     * the next load-more retries the source at its own next page.
     */
    val continuations: Map<BookSource, String> = emptyMap(),
    /** Set when the requested scope intersected to nothing (disabled sources). */
    val scopeNote: String? = null,
    /** Coverage note when a facet cannot be enforced everywhere (design 5.3). */
    val coverageNote: String? = null,
    /** Local facets (narration/duration/listening) filtered the merged page. */
    val localFacetCoverage: Boolean = false,
) {
    val searched: List<SourceOutcome> get() = outcomes.filter { it.status == SourceStatus.OK }
    val partial: Boolean get() = outcomes.any { it.status != SourceStatus.OK }
    val allFailed: Boolean get() = outcomes.isNotEmpty() && searched.isEmpty() && scopeNote == null

    /**
     * Whether this search ran to completion (review remediation F8.7 review
     * round): no FAILED, TIMED_OUT or OFFLINE outcome, at least one outcome
     * (the fan-out actually ran), and no page that reported itself partial.
     * The one shared verdict for the bounded tracked-work recheck's
     * `last_checked_at` and the work page's availability claim - a check
     * that is not complete is incompleteness, never unavailability.
     */
    fun isCompleteCheck(): Boolean =
        outcomes.isNotEmpty() &&
            outcomes.none {
                it.status == SourceStatus.FAILED ||
                    it.status == SourceStatus.TIMED_OUT ||
                    it.status == SourceStatus.OFFLINE
            } &&
            !partialPages

    fun entityResults(): EntitySearchResults = EntitySearchResults(
        authors = authors,
        series = series,
        narrators = narrators,
        genres = genres,
        failures = entityFailures,
    )
}
