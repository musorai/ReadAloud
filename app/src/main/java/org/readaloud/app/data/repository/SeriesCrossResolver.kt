// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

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
import org.readaloud.app.util.catching

/**
 * Cross-provider series resolution (Knigavuhe provider design 4, K3; review
 * remediation F8.5/F8.8).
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
 * follow, never a lookup per lane rebuild); a VERIFIED non-match is cached
 * for the session (a cold start re-probes once per follow). A FAILED probe is
 * neither: it is not cached, so the next lane rebuild retries instead of
 * freezing the "no partner" verdict on one bad request (F8.8 review round).
 * Disabled sources are never probed and a persisted partner is used only
 * while its source is enabled (design 3, F8.5). Failures return null - the
 * lane shows the followed source's own listing, honestly.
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

    /** One resolution: a verified outcome (partner or not) or a failure. */
    private sealed interface Resolution {
        /** A completed probe: a verified candidate, or a verified non-match. */
        data class Verified(val candidate: Candidate?) : Resolution
        /** The probes did not complete: no verdict, nothing cached. */
        data object Failed : Resolution
    }

    suspend fun resolvePartner(follow: Follow, persistMatch: Boolean = true): SeriesPartner? {
        if (follow.type != FollowEntityType.SERIES) return null
        // Only the documented pair of public Russian catalogues participates.
        val partnerSource = when (follow.source) {
            BookSource.KNIGAVUHE -> BookSource.AKNINGA
            BookSource.AKNINGA -> BookSource.KNIGAVUHE
            else -> return null
        }
        // F8.5: the enablement gate covers the PERSISTED partner too - a
        // partner on a source the user has since disabled is not used (the
        // follow keeps it; re-enabling brings it back without a re-probe).
        val settings = settingsRepository.settings.first()
        if (!org.readaloud.app.domain.model.DiscoveryScope.isEnabled(partnerSource, settings)) {
            return null
        }
        follow.partner?.let { return it }
        if (follow.id in noPartnerThisSession) return null
        val resolution = catching { resolveOnce(follow, partnerSource) }.getOrElse {
            Resolution.Failed
        }
        return when (resolution) {
            is Resolution.Verified -> {
                val partner = resolution.candidate?.let {
                    SeriesPartner(
                        source = partnerSource,
                        externalId = it.externalId,
                        name = it.name,
                        resolvedAt = System.currentTimeMillis(),
                    )
                }
                if (partner != null) {
                    if (persistMatch) {
                        followRepository.setPartner(follow.type, follow.source, follow.externalId, partner)
                    }
                    partner
                } else {
                    // A VERIFIED non-match is the only thing this cache holds.
                    noPartnerThisSession.add(follow.id)
                    null
                }
            }
            // A failed probe is not a verdict: leave it uncached so the next
            // rebuild retries (F8.8: only verified non-matches are cached).
            Resolution.Failed -> null
        }
    }

    private suspend fun resolveOnce(
        follow: Follow,
        partnerSource: BookSource,
    ): Resolution {
        val own = when (follow.source) {
            BookSource.KNIGAVUHE -> ownKnigavuheListing(follow)
            BookSource.AKNINGA -> ownAknigaListing(follow)
            else -> return Resolution.Verified(null)
        } ?: return Resolution.Failed

        val candidate = when (partnerSource) {
            BookSource.AKNINGA -> probeAkniga(follow.displayName)
            BookSource.KNIGAVUHE -> probeKnigavuhe(follow.displayName, own)
            else -> return Resolution.Verified(null)
        }
        if (candidate is Resolution.Failed) return candidate
        val found = (candidate as Resolution.Verified).candidate ?: return Resolution.Verified(null)
        if (!SeriesCrossMatcher.matches(own, found.listing)) {
            return Resolution.Verified(null)
        }
        return Resolution.Verified(found)
    }

    /**
     * The followed series' own listing. The series-page CARDS carry no
     * authors (verified), so the page header (name + author links) is the
     * authoritative source; without it the matcher stays unverified - a
     * FAILED read is no verdict at all, the caller retries - which is the
     * honest outcome.
     */
    private suspend fun ownKnigavuheListing(follow: Follow): SeriesCrossMatcher.Listing? {
        val info = catching { knigavuheScraper.seriesInfo(follow.externalId) }.getOrNull()
            ?: return null
        return SeriesCrossMatcher.Listing(
            name = info.name.ifBlank { follow.displayName },
            authors = info.authors,
        )
    }

    private suspend fun ownAknigaListing(follow: Follow): SeriesCrossMatcher.Listing? {
        val page = catching { aknigaScraper.seriesList(follow.externalId) }.getOrNull()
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
    private suspend fun probeAkniga(name: String): Resolution {
        val page = catching { aknigaScraper.seriesList(name) }.getOrElse { t ->
            // F8.5 review round (minor 7): a 404 IS the probe's answer - the
            // slug IS the name, and the site says there is no such series
            // page. A verified non-match (cached); anything else is a
            // failure the next rebuild retries.
            if (t is org.readaloud.app.data.remote.akniga.AknigaHttpClient.AknigaHttpException &&
                t.code == 404
            ) {
                null
            } else {
                return Resolution.Failed
            }
        }
        if (page == null || page.books.isEmpty()) return Resolution.Verified(null)
        if (SeriesCrossMatcher.normalizeName(page.name) != SeriesCrossMatcher.normalizeName(name)) {
            return Resolution.Verified(null) // the probe found a different cycle: stay separate
        }
        return Resolution.Verified(
            Candidate(
                externalId = page.name,
                name = page.name,
                listing = SeriesCrossMatcher.Listing(
                    name = page.name,
                    authors = page.books.mapNotNull { it.author }.distinct(),
                ),
            ),
        )
    }

    /** Knigavuhe: search the name, keep cards whose series link matches, verify each page. */
    private suspend fun probeKnigavuhe(name: String, own: SeriesCrossMatcher.Listing): Resolution {
        val target = SeriesCrossMatcher.normalizeName(name)
        val cards = catching { knigavuheScraper.search(name, page = 0) }.getOrNull()
            ?: return Resolution.Failed
        val slugs = cards.mapNotNull { card ->
            val seriesId = card.seriesId ?: return@mapNotNull null
            val seriesName = card.seriesName ?: return@mapNotNull null
            seriesId.takeIf {
                SeriesCrossMatcher.normalizeName(seriesName) == target
            }
        }.distinct()
        if (slugs.size > MAX_CANDIDATES) return Resolution.Verified(null)
        val matches = mutableListOf<Candidate>()
        for (slug in slugs) {
            // The page header verifies the name and carries the authors (the
            // cards do not); the page must also actually list books.
            val info = catching { knigavuheScraper.seriesInfo(slug) }.getOrNull()
                ?: return Resolution.Failed
            if (SeriesCrossMatcher.normalizeName(info.name) != target) continue
            val cards = catching { knigavuheScraper.seriesCards(slug) }.getOrNull()
                ?: return Resolution.Failed
            if (cards.isNullOrEmpty()) continue
            val listing = SeriesCrossMatcher.Listing(info.name, info.authors)
            if (SeriesCrossMatcher.matches(own, listing)) {
                matches += Candidate(externalId = slug, name = info.name, listing = listing)
            }
        }
        return Resolution.Verified(matches.singleOrNull())
    }

    private companion object {
        /** Bounded candidate verification per resolution (politeness). */
        const val MAX_CANDIDATES = 3
    }
}