// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.discovery

import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.PopularRanking
import org.readaloud.app.domain.model.RANK_POOL
import org.readaloud.app.domain.model.RatingMatchTarget
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.ResolvedCardRating
import org.readaloud.app.domain.model.SourceRatingEntry
import org.readaloud.app.domain.model.WorkIdentity
import org.readaloud.app.domain.model.combineScopeGroup
import org.readaloud.app.domain.model.combineSourceRatings
import org.readaloud.app.domain.model.defaultProviderBrandLabel
import org.readaloud.app.domain.model.isPublished
import org.readaloud.app.domain.model.matchesWorkForRating
import org.readaloud.app.domain.model.sameRecordingForRating

/**
 * Immutable lookup over published rating observations. Callers filter disabled
 * providers before construction; build also enforces the provider whitelist.
 */
class RatingIndex private constructor(
    private val byExactKey: Map<String, List<SourceRatingEntry>>,
    private val byFullTitle: Map<String, List<SourceRatingEntry>>,
    private val byBaseTitle: Map<String, List<SourceRatingEntry>>,
) {

    fun resolveBook(
        book: Book,
        nativeEntry: SourceRatingEntry? = null,
        targetStorefront: String? = null,
    ): ResolvedCardRating? {
        val native = nativeEntry?.takeIf { it.isPublished() } ?: book.nativeRatingEntry()
        val storefront = targetStorefront ?: native?.storefront ?: book.source.nativeStorefront()
        val target = RatingMatchTarget(
            title = book.title,
            author = book.author,
            narrator = book.narrator,
            language = book.language,
            source = book.source,
            workKey = book.workKey,
            storefront = storefront,
            providerId = book.source.name,
            listingId = book.id,
        )
        val candidates = candidatesFor(
            target = target,
            exactKey = storefront?.let { exactKey(book.source.name, it, book.id) },
        )
        return resolveEntries(target, candidates, native)
    }

    fun resolveShelfItem(
        item: SourceShelfItem,
        nativeEntry: SourceRatingEntry? = null,
    ): ResolvedCardRating? = when (item) {
        is SourceShelfItem.External -> resolveListing(item.listing, nativeEntry)
        is SourceShelfItem.Connected -> resolveBook(item.book, nativeEntry)
    }

    fun resolveListing(
        listing: ExternalListing,
        nativeEntry: SourceRatingEntry? = null,
    ): ResolvedCardRating? {
        val native = nativeEntry?.takeIf { it.isPublished() } ?: listing.nativeRatingEntry()
        val target = RatingMatchTarget(
            title = listing.title,
            author = listing.author,
            narrator = listing.narrator,
            language = listing.language,
            source = null,
            workKey = null,
            storefront = listing.storefront,
            providerId = listing.provider.name,
            listingId = listing.listingId,
        )
        val candidates = candidatesFor(
            target = target,
            exactKey = exactKey(listing.provider.name, listing.storefront, listing.listingId),
        )
        return resolveEntries(target, candidates, native)
    }

    fun resolveEntries(
        target: RatingMatchTarget,
        candidates: List<SourceRatingEntry>,
        nativeEntry: SourceRatingEntry?,
    ): ResolvedCardRating? {
        val matched = candidates.filter { entry ->
            entry.isPublished() &&
                (sameRecordingForRating(target, entry) || matchesWorkForRating(target, entry) || matchesCardWorkLabelEntry(target, entry))
        }
        val native = nativeEntry?.takeIf { it.isPublished() }
        val group = combineSourceRatings(
            listOfNotNull(native) + matched,
            preferredStorefront = target.storefront,
        )
        if (group != null) return ResolvedCardRating(group)

        // Multiple score-only observations have no honest combined score. A native
        // observation can still be shown on its own without inventing an average.
        val nativeGroup = native?.let {
            combineScopeGroup(listOf(it), it.rating.scope, preferredStorefront = target.storefront)
        }
        return nativeGroup?.let(::ResolvedCardRating)
    }

    private fun candidatesFor(target: RatingMatchTarget, exactKey: String?): List<SourceRatingEntry> {
        val fullTitle = WorkIdentity.normalizeTitle(target.title)
        val baseTitle = normalizedBaseTitle(target.title)
        return buildList {
            if (exactKey != null) addAll(byExactKey[exactKey].orEmpty())
            if (fullTitle.isNotBlank()) addAll(byFullTitle[fullTitle].orEmpty())
            if (baseTitle.isNotBlank()) addAll(byBaseTitle[baseTitle].orEmpty())
        }.distinct()
    }

    companion object {
        fun empty(): RatingIndex = RatingIndex(emptyMap(), emptyMap(), emptyMap())

        fun build(entries: List<SourceRatingEntry>): RatingIndex {
            val published = entries.filter { it.isPublished() }
            return RatingIndex(
                byExactKey = published.mapNotNull { entry ->
                    entry.listingId?.takeIf { it.isNotBlank() }?.let { id ->
                        exactKey(entry.providerId, entry.storefront, id) to entry
                    }
                }.groupBy({ it.first }, { it.second }),
                byFullTitle = published.mapNotNull { entry ->
                    WorkIdentity.normalizeTitle(entry.title).takeIf { it.isNotBlank() }
                        ?.let { key -> key to entry }
                }.groupBy({ it.first }, { it.second }),
                byBaseTitle = published.mapNotNull { entry ->
                    normalizedBaseTitle(entry.title).takeIf { it.isNotBlank() }
                        ?.let { key -> key to entry }
                }.groupBy({ it.first }, { it.second }),
            )
        }
    }
}

private fun exactKey(providerId: String, storefront: String, listingId: String): String =
    "$providerId|$storefront|$listingId"

private fun normalizedBaseTitle(title: String): String =
    WorkIdentity.normalizeTitle(title.substringBefore(':'))

private fun BookSource.nativeStorefront(): String? = when (this) {
    BookSource.LITRES, BookSource.KNIGAVUHE, BookSource.AKNINGA -> "RU"
    else -> null
}

private fun Book.nativeRatingEntry(): SourceRatingEntry? {
    val storefront = source.nativeStorefront() ?: return null
    val label = defaultProviderBrandLabel(source.name, storefront)
    val rating = rating?.let { score ->
        AttributedRating(
            provider = label,
            score = score,
            scale = 5.0,
            voteCount = ratingCount,
            scope = RatingScope.RECORDING,
        )
    }?.takeIf { it.isPublished() } ?: return null
    return SourceRatingEntry(
        providerId = source.name,
        storefront = storefront,
        label = label,
        rating = rating,
        title = title,
        author = author,
        language = language,
        source = source,
        workKey = workKey,
        detailUrl = url,
        narrator = narrator,
        listingId = id,
        rankFreshness = RANK_POOL,
    )
}

private fun ExternalListing.nativeRatingEntry(): SourceRatingEntry? {
    val nativeRating = rating?.takeIf { it.isPublished() } ?: return null
    val label = defaultProviderBrandLabel(provider.name, storefront)
    return SourceRatingEntry(
        providerId = provider.name,
        storefront = storefront,
        label = label,
        rating = nativeRating.copy(provider = label),
        title = title,
        author = author,
        language = language,
        workKey = null,
        detailUrl = detailUrl,
        narrator = narrator,
        listingId = listingId,
        rankFreshness = RANK_POOL,
    )
}

private fun ExternalListing.toRatingCandidate(market: String, nowMs: Long): SourceRatingEntry? {
    val nativeRating = rating?.takeIf { it.isPublished() } ?: return null
    val resolvedStorefront = storefront.ifBlank { market }
    val label = defaultProviderBrandLabel(provider.name, resolvedStorefront)
    return SourceRatingEntry(
        providerId = provider.name,
        storefront = resolvedStorefront,
        label = label,
        rating = nativeRating,
        title = title,
        author = author,
        language = language,
        workKey = null,
        detailUrl = detailUrl,
        narrator = narrator,
        listingId = listingId,
        observedAtEpochMs = nowMs,
        rankFreshness = RANK_POOL,
    )
}

private fun Book.toRatingCandidate(market: String, label: String, nowMs: Long): SourceRatingEntry? {
    val nativeRating = rating?.let { score ->
        AttributedRating(label, score, 5.0, ratingCount, RatingScope.RECORDING)
    }?.takeIf { it.isPublished() } ?: return null
    return SourceRatingEntry(
        providerId = source.name,
        storefront = source.nativeStorefront() ?: market,
        label = label,
        rating = nativeRating,
        title = title,
        author = author,
        language = language,
        source = source,
        workKey = workKey,
        detailUrl = url,
        narrator = narrator,
        listingId = id,
        observedAtEpochMs = nowMs,
        rankFreshness = RANK_POOL,
    )
}

/** Converts only already-loaded pool and snapshot data into rating candidates. */
internal fun buildRatingCandidates(
    audibleRows: List<PopularRanking.Ranked.ChartRanked>,
    appleListings: List<ExternalListing>,
    litresBooks: List<Book>,
    extraBooks: List<Book>,
    snapshotEntries: List<SourceRatingEntry>,
    market: String,
    isSourceEnabled: (String) -> Boolean,
    litresLabel: String,
    audiosNowEpochMs: Long,
): List<SourceRatingEntry> {
    val poolEntries = buildList {
        audibleRows.forEach { row ->
            row.listing.toRatingCandidate(market, audiosNowEpochMs)?.let(::add)
        }
        appleListings.forEach { listing ->
            listing.toRatingCandidate(market, audiosNowEpochMs)?.let(::add)
        }
        litresBooks.forEach { book ->
            book.toRatingCandidate("RU", litresLabel, audiosNowEpochMs)?.let(::add)
        }
        extraBooks.forEach { book ->
            val storefront = book.source.nativeStorefront() ?: market
            val label = defaultProviderBrandLabel(book.source.name, storefront)
            book.toRatingCandidate(market, label, audiosNowEpochMs)?.let(::add)
        }
    }
    return (poolEntries + snapshotEntries)
        .filter { it.isPublished() && isSourceEnabled(it.providerId) }
}

internal fun projectResolvedPoolRatings(
    items: List<SourceShelfItem>,
    pools: Map<Pair<ShelfSource, String>, SourceChartsRawPool>,
    market: String,
): Map<String, AttributedRating> {
    val candidates = buildRatingCandidates(
        audibleRows = pools.values.filterIsInstance<SourceChartsRawPool.Audible>().flatMap { it.rows },
        appleListings = pools.values.filterIsInstance<SourceChartsRawPool.Apple>().flatMap { it.listings },
        litresBooks = pools.values.filterIsInstance<SourceChartsRawPool.Litres>().flatMap { it.books },
        extraBooks = emptyList(),
        snapshotEntries = emptyList(),
        market = market,
        isSourceEnabled = { true },
        litresLabel = defaultProviderBrandLabel(BookSource.LITRES.name, "RU"),
        audiosNowEpochMs = 0L,
    )
    val index = RatingIndex.build(candidates)
    return buildMap {
        items.forEach { item ->
            val rating = index.resolveShelfItem(item)?.display
                ?: item.rating?.takeIf { it.isPublished() }
            if (rating != null) put(item.key, rating)
        }
    }
}

internal fun shelfBadgeFor(item: SourceShelfItem, index: Int, measure: ShelfMeasure): String? =
    when (item) {
        is SourceShelfItem.External -> item.detailRank?.toString()
        is SourceShelfItem.Connected -> if (measure == ShelfMeasure.POPULAR) (index + 1).toString() else null
    }

internal fun glanceRankNumber(item: SourceShelfItem, index: Int): Int = when (item) {
    is SourceShelfItem.External -> item.detailRank ?: (index + 1)
    is SourceShelfItem.Connected -> index + 1
}


private fun matchesCardWorkLabelEntry(target: RatingMatchTarget, entry: SourceRatingEntry): Boolean {
    if (entry.rating.scope != RatingScope.WORK) return false
    if (!org.readaloud.app.domain.model.strictTitleAuthorMatch(
            target.title, target.author, target.source, entry.title, entry.author, entry.source,
        )
    ) return false
    val tl = org.readaloud.app.domain.model.langSubtag(target.language)
    val el = org.readaloud.app.domain.model.langSubtag(entry.language)
    return tl == null || el == null || tl == el
}
