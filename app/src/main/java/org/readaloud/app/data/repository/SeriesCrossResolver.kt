package org.readaloud.app.data.repository

import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import org.readaloud.app.data.remote.akniga.AknigaScraper
import org.readaloud.app.data.remote.knigavuhe.KnigavuheScraper
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Follow
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.SeriesCrossMatcher
import org.readaloud.app.domain.model.SeriesPartner
import org.readaloud.app.domain.repository.FollowRepository
import org.readaloud.app.domain.repository.SettingsRepository

/**
 * Cross-provider series resolution (Knigavuhe provider design 4, K3).
 *
 * A SERIES follow gains a persisted partner identity only through the
 * conservative [SeriesCrossMatcher]: normalized name match AND corroborating
 * authors. An anthology never merges with a single-author cycle unless an
 * author token is shared; uncertain matches stay separate (no partner row).
 *
 * Discovery of the candidate side:
 * - from Knigavuhe to akniga: akniga series slugs ARE the Cyrillic name, so
 *   one probe GET at /series/<name>/ decides existence;
 * - from akniga to Knigavuhe: the Knigavuhe search covers series names; cards
 *   carrying a normalized name match yield candidate series pages.
 *
 * Costs stay bounded: a positive partner is persisted (one verification per
 * follow, never a lookup per lane rebuild); a negative result is cached for
 * the session (a cold start re-probes once per follow). Disabled sources are
 * never probed (design 3). Failures return null - the lane shows the
 * followed source's own listing, honestly.
 */
@Singleton
class SeriesCrossResolver @Inject constructor(
    private val knigavuheScraper: KnigavuheScraper,
    private val aknigaScraper: AknigaScraper,
    private val followRepository: FollowRepository,
    private val settingsRepository: SettingsRepository,
) {

    /** Follows verified to have NO partner this session (bounded negative cache). */
    private val noPartnerThisSession = ConcurrentHashMap.newKeySet<String>()

    suspend fun resolvePartner(follow: Follow): SeriesPartner? {
        follow.partner?.let { return it }
        if (follow.type != FollowEntityType.SERIES) return null
        if (follow.id in noPartnerThisSession) return null
        // Only the documented pair of public Russian catalogues participates.
        val partnerSource = when (follow.source) {
            BookSource.KNIGAVUHE -> BookSource.AKNINGA
            BookSource.AKNINGA -> BookSource.KNIGAVUHE
            else -> return null
        }
        val settings = settingsRepository.settings.first()
        if (!org.readaloud.app.domain.model.DiscoveryScope.isEnabled(partnerSource, settings)) {
            // A disabled source is never probed (design 3).
            return null
        }
        val partner = runCatching { resolveOnce(follow, partnerSource) }.getOrNull()
        if (partner != null) {
            followRepository.setPartner(
                follow.type, follow.source, follow.externalId, partner,
            )
            return partner
        }
        noPartnerThisSession.add(follow.id)
        return null
    }

    private suspend fun resolveOnce(
        follow: Follow,
        partnerSource: BookSource,
    ): SeriesPartner? {
        val own = when (follow.source) {
            BookSource.KNIGAVUHE -> ownKnigavuheListing(follow)
            BookSource.AKNINGA -> ownAknigaListing(follow)
            else -> return null
        } ?: return null

        val candidate = when (partnerSource) {
            BookSource.AKNINGA -> probeAkniga(follow.displayName)
            BookSource.KNIGAVUHE -> probeKnigavuhe(follow.displayName)
            else -> return null
        } ?: return null

        if (!SeriesCrossMatcher.matches(own, candidate.listing)) return null
        return SeriesPartner(
            source = partnerSource,
            externalId = candidate.externalId,
            name = candidate.name,
            resolvedAt = System.currentTimeMillis(),
        )
    }

    /**
     * The followed series' own listing. The series-page CARDS carry no
     * authors (verified), so the page header (name + author links) is the
     * authoritative source; without it the matcher stays unverified (no
     * partner), which is the honest outcome.
     */
    private suspend fun ownKnigavuheListing(follow: Follow): SeriesCrossMatcher.Listing? {
        val info = runCatching { knigavuheScraper.seriesInfo(follow.externalId) }.getOrNull()
            ?: return null
        return SeriesCrossMatcher.Listing(
            name = info.name.ifBlank { follow.displayName },
            authors = info.authors,
        )
    }

    private suspend fun ownAknigaListing(follow: Follow): SeriesCrossMatcher.Listing? {
        val page = runCatching { aknigaScraper.seriesList(follow.externalId) }.getOrNull()
            ?: return null
        return SeriesCrossMatcher.Listing(
            name = page.name,
            authors = page.books.mapNotNull { it.author }.distinct(),
        )
    }

    private data class Candidate(
        val externalId: String,
        val name: String,
        val listing: SeriesCrossMatcher.Listing,
    )

    /** akniga: the series slug IS the name; one probe GET, then verify the page name. */
    private suspend fun probeAkniga(name: String): Candidate? {
        val page = runCatching { aknigaScraper.seriesList(name) }.getOrNull() ?: return null
        if (page.books.isEmpty()) return null
        if (SeriesCrossMatcher.normalizeName(page.name) != SeriesCrossMatcher.normalizeName(name)) {
            return null // the probe found a different cycle: stay separate
        }
        return Candidate(
            externalId = page.name,
            name = page.name,
            listing = SeriesCrossMatcher.Listing(
                name = page.name,
                authors = page.books.mapNotNull { it.author }.distinct(),
            ),
        )
    }

    /** Knigavuhe: search the name, keep cards whose series link matches, verify each page. */
    private suspend fun probeKnigavuhe(name: String): Candidate? {
        val target = SeriesCrossMatcher.normalizeName(name)
        val cards = runCatching { knigavuheScraper.search(name, page = 0) }.getOrNull()
            ?: return null
        val slugs = cards.mapNotNull { card ->
            val seriesId = card.seriesId ?: return@mapNotNull null
            val seriesName = card.seriesName ?: return@mapNotNull null
            seriesId.takeIf {
                SeriesCrossMatcher.normalizeName(seriesName) == target
            }
        }.distinct()
        for (slug in slugs.take(MAX_CANDIDATES)) {
            // The page header verifies the name and carries the authors (the
            // cards do not); the page must also actually list books.
            val info = runCatching { knigavuheScraper.seriesInfo(slug) }.getOrNull()
                ?: continue
            if (SeriesCrossMatcher.normalizeName(info.name) != target) continue
            val cards = runCatching { knigavuheScraper.seriesCards(slug) }.getOrNull()
            if (cards.isNullOrEmpty()) continue
            return Candidate(
                externalId = slug,
                name = info.name,
                listing = SeriesCrossMatcher.Listing(
                    name = info.name,
                    authors = info.authors,
                ),
            )
        }
        return null
    }

    private companion object {
        /** Bounded candidate verification per resolution (politeness). */
        const val MAX_CANDIDATES = 3
    }
}