// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import org.readaloud.app.data.local.prefs.DiscoveryProfileStore
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryScope
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.RANK_DETAIL
import org.readaloud.app.domain.model.RatingMatchTarget
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.RatingsPresentation
import org.readaloud.app.domain.model.SourceRatingEntry
import org.readaloud.app.domain.model.allowsExternalLookup
import org.readaloud.app.domain.model.buildRatingsPresentation
import org.readaloud.app.domain.model.dedupeSourceEntries
import org.readaloud.app.domain.model.defaultProviderBrandLabel
import org.readaloud.app.domain.model.isPublished
import org.readaloud.app.domain.model.isValidProviderRatingUrl
import org.readaloud.app.domain.model.matchesWorkForRating
import org.readaloud.app.domain.model.sameRecordingForRating
import org.readaloud.app.domain.repository.ExternalChartsLoader
import org.readaloud.app.domain.repository.ObservationKind
import org.readaloud.app.domain.repository.ProviderObservation
import org.readaloud.app.domain.repository.ProviderObservationRepository
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.ui.components.bookAttributedRating
import org.readaloud.app.util.DiscoveryClock

/** Local detail-rating reads. The final constructor also carries Task 16's live dependencies. */
@Singleton
class DetailRatingsController @Inject constructor(
    private val snapshots: RatingSnapshotStore,
    private val observations: ProviderObservationRepository,
    private val settingsRepository: SettingsRepository,
    private val profileStore: DiscoveryProfileStore,
    private val charts: ExternalChartsLoader,
    private val live: LiveRatingLookup,
    private val clock: DiscoveryClock,
) {
    private val chartJson = Json { ignoreUnknownKeys = true }
    private val liveFetchTimestamps = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private data class LocalLiveCandidates(
        val audibleCharts: List<SourceRatingEntry>,
        val appleCharts: List<SourceRatingEntry>,
        val snapshots: List<SourceRatingEntry>,
        val extras: List<SourceRatingEntry>,
    )

    suspend fun loadLocalForBook(
        book: Book,
        targetStorefront: String,
        extraCandidates: List<SourceRatingEntry> = emptyList(),
    ): RatingsPresentation = loadLocalForBookInternal(
        book = book,
        targetStorefront = targetStorefront,
        extraCandidates = extraCandidates,
        nativeObservedAtEpochMs = clock.nowEpochMs(),
    )

    private suspend fun loadLocalForBookInternal(
        book: Book,
        targetStorefront: String,
        extraCandidates: List<SourceRatingEntry>,
        nativeObservedAtEpochMs: Long,
    ): RatingsPresentation {
        val target = bookTarget(book, targetStorefront)
        return loadLocal(target, targetStorefront, extraCandidates) { settings ->
            val nativeStore = if (book.source in RUSSIAN_NATIVE_SOURCES) "RU" else targetStorefront
            val nativeCandidate = bookAttributedRating(book, providerLabel = book.source.name)?.let { rating ->
                SourceRatingEntry(
                    providerId = book.source.name,
                    storefront = nativeStore,
                    label = defaultProviderBrandLabel(book.source.name, nativeStore),
                    rating = rating,
                    title = book.title,
                    author = book.author,
                    language = book.language,
                    source = book.source,
                    workKey = book.workKey,
                    detailUrl = book.url?.takeIf { isValidProviderRatingUrl(book.source.name, it) },
                    narrator = book.narrator,
                    listingId = book.id,
                    rankFreshness = RANK_DETAIL,
                    observedAtEpochMs = nativeObservedAtEpochMs,
                )
            }
            nativeCandidate?.takeIf { DiscoveryScope.isEnabled(book.source, settings) }
        }
    }

    suspend fun loadLocalForExternalListing(
        listing: ExternalListing,
        extraCandidates: List<SourceRatingEntry> = emptyList(),
    ): RatingsPresentation = loadLocalForExternalListingInternal(
        listing = listing,
        extraCandidates = extraCandidates,
        nativeObservedAtEpochMs = clock.nowEpochMs(),
    )

    private suspend fun loadLocalForExternalListingInternal(
        listing: ExternalListing,
        extraCandidates: List<SourceRatingEntry>,
        nativeObservedAtEpochMs: Long,
    ): RatingsPresentation {
        val target = listingTarget(listing)
        return loadLocal(target, listing.storefront, extraCandidates) { _ ->
            listing.rating?.takeIf { it.isPublished() }?.let { rating ->
                SourceRatingEntry(
                    providerId = listing.provider.name,
                    storefront = listing.storefront,
                    label = defaultProviderBrandLabel(listing.provider.name, listing.storefront),
                    rating = rating,
                    title = listing.title,
                    author = listing.author,
                    language = listing.language,
                    detailUrl = listing.detailUrl,
                    narrator = listing.narrator,
                    listingId = listing.listingId,
                    rankFreshness = RANK_DETAIL,
                    observedAtEpochMs = nativeObservedAtEpochMs,
                )
            }
        }
    }

    /** Refreshes public cross-source ratings from locally known identities only. */
    suspend fun refreshLiveForBook(
        book: Book,
        targetStorefront: String,
        extraCandidates: List<SourceRatingEntry> = emptyList(),
        explicitExternalLookupConsent: Boolean = false,
    ): RatingsPresentation {
        // Private metadata may seed public providers only for this explicitly
        // consented book; the default path remains entirely local.
        if (!book.source.allowsExternalLookup(explicitExternalLookupConsent)) {
            return loadLocalForBook(book, targetStorefront, extraCandidates)
        }
        val nativeObserved = clock.nowEpochMs()
        val settings = settingsRepository.settings.first()
        val chartsEnabled = profileStore.chartsEnabled.first()
        val market = if (targetStorefront == "GB") "GB" else "US"
        val key = "book:${book.source.name}:${book.id}|$market|${enabledSignature(settings, chartsEnabled)}"
        if (!tryAcquireLiveSlot(key, nativeObserved)) {
            return loadLocalForBookInternal(book, targetStorefront, extraCandidates, nativeObserved)
        }

        val target = bookTarget(book, targetStorefront)
        val local = collectLocalLiveCandidates(settings, chartsEnabled, extraCandidates)
        val liveResults = mutableListOf<SourceRatingEntry>()
        liveResults += refreshAudible(
            target = target,
            market = market,
            directAsin = null,
            local = local,
            settings = settings,
            chartsEnabled = chartsEnabled,
            nativeObserved = nativeObserved,
        )
        // Book targets use retained Apple chart evidence only. No Apple network
        // request is needed to attach a rating to an already matched recording.
        liveResults += refreshLocalApple(target, local, settings, chartsEnabled, nativeObserved)
        liveResults += refreshLitres(
            target = target,
            directId = if (book.source == BookSource.LITRES) book.id.toLongOrNull() else null,
            local = local,
            settings = settings,
            chartsEnabled = chartsEnabled,
            nativeObserved = nativeObserved,
        )
        return loadLocalForBookInternal(
            book = book,
            targetStorefront = targetStorefront,
            extraCandidates = liveResults + extraCandidates,
            nativeObservedAtEpochMs = nativeObserved,
        )
    }

    /** Refreshes an external detail page while leaving its native listing untouched. */
    suspend fun refreshLiveForListing(listing: ExternalListing): RatingsPresentation {
        // Goodreads has no supported cross-source live lookup on this path.
        if (listing.provider == ExternalProviderId.GOODREADS) {
            return loadLocalForExternalListing(listing)
        }
        val nativeObserved = clock.nowEpochMs()
        val settings = settingsRepository.settings.first()
        val chartsEnabled = profileStore.chartsEnabled.first()
        val market = if (listing.storefront == "GB") "GB" else "US"
        val key = "listing:${listing.provider.name}:${listing.listingId}|$market|" +
            enabledSignature(settings, chartsEnabled)
        if (!tryAcquireLiveSlot(key, nativeObserved)) {
            return loadLocalForExternalListingInternal(listing, emptyList(), nativeObserved)
        }

        val target = listingTarget(listing)
        val local = collectLocalLiveCandidates(settings, chartsEnabled, emptyList())
        val liveResults = mutableListOf<SourceRatingEntry>()
        liveResults += refreshAudible(
            target = target,
            market = market,
            directAsin = listing.listingId.takeIf {
                listing.provider == ExternalProviderId.AUDIBLE && ASIN_REGEX.matches(it)
            },
            local = local,
            settings = settings,
            chartsEnabled = chartsEnabled,
            nativeObserved = nativeObserved,
        )
        liveResults += refreshLocalApple(target, local, settings, chartsEnabled, nativeObserved)
        if (listing.provider == ExternalProviderId.APPLE_BOOKS) {
            liveResults += refreshAppleListing(
                listing = listing,
                target = target,
                market = market,
                settings = settings,
                chartsEnabled = chartsEnabled,
                nativeObserved = nativeObserved,
            )
        }
        liveResults += refreshLitres(
            target = target,
            directId = null,
            local = local,
            settings = settings,
            chartsEnabled = chartsEnabled,
            nativeObserved = nativeObserved,
        )
        return loadLocalForExternalListingInternal(
            listing = listing,
            extraCandidates = liveResults,
            nativeObservedAtEpochMs = nativeObserved,
        )
    }

    /** Only the network portion of live refresh is throttled. */
    internal fun tryAcquireLiveSlot(key: String, nowMs: Long): Boolean =
        synchronized(liveFetchTimestamps) {
            val previous = liveFetchTimestamps[key]
            if (previous != null && nowMs - previous < LIVE_THROTTLE_MS) {
                false
            } else {
                liveFetchTimestamps[key] = nowMs
                true
            }
        }

    private suspend fun collectLocalLiveCandidates(
        settings: AppSettings,
        chartsEnabled: Boolean,
        extraCandidates: List<SourceRatingEntry>,
    ): LocalLiveCandidates {
        val audibleCharts = if (chartsEnabled) readChartEntries(ExternalProviderId.AUDIBLE.name) else emptyList()
        val appleCharts = readChartEntries(ExternalProviderId.APPLE_BOOKS.name)
        val stored = snapshots.freshForProviders(enabledMarkets(settings, chartsEnabled))
        val extras = extraCandidates.filter {
            it.isPublished() && isProviderEnabled(it.providerId, settings, chartsEnabled)
        }
        return LocalLiveCandidates(audibleCharts, appleCharts, stored, extras)
    }

    private suspend fun readChartEntries(providerId: String): List<SourceRatingEntry> =
        US_GB_MARKETS.flatMap { market ->
            try {
                observations.freshPartition(providerId, market, ObservationKind.CHART)
                    .mapNotNull { row -> decodeChartEntry(providerId, row) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                emptyList()
            }
        }

    private fun decodeChartEntry(providerId: String, row: ProviderObservation): SourceRatingEntry? = try {
        val payload = chartJson.decodeFromString(
            DefaultExternalChartsLoader.ChartListingPayload.serializer(),
            row.payloadJson,
        )
        val score = payload.ratingScore ?: return null
        val listingId = when (providerId) {
            ExternalProviderId.AUDIBLE.name -> asinFromEntityId(row.entityId)
            ExternalProviderId.APPLE_BOOKS.name -> row.entityId.removePrefix("RATING:").takeIf { it.isNotBlank() }
            else -> null
        } ?: return null
        val label = defaultProviderBrandLabel(providerId, row.market)
        val rating = AttributedRating(
            provider = label,
            score = score,
            scale = payload.ratingScale ?: 5.0,
            voteCount = payload.ratingVotes,
            scope = RatingScope.RECORDING,
        )
        SourceRatingEntry(
            providerId = providerId,
            storefront = row.market,
            label = label,
            rating = rating,
            title = payload.title,
            author = payload.author,
            detailUrl = payload.detailUrl.takeIf { isValidProviderRatingUrl(providerId, it) },
            narrator = payload.narrator,
            listingId = listingId,
            observedAtEpochMs = row.observedAtEpochMs,
            rankFreshness = RANK_DETAIL,
        ).takeIf { it.isPublished() }
    } catch (e: Exception) {
        null
    }

    private suspend fun refreshAudible(
        target: RatingMatchTarget,
        market: String,
        directAsin: String?,
        local: LocalLiveCandidates,
        settings: AppSettings,
        chartsEnabled: Boolean,
        nativeObserved: Long,
    ): List<SourceRatingEntry> {
        if (!chartsEnabled) return emptyList()
        val matchedAsins = buildList {
            directAsin?.let(::add)
            (local.audibleCharts + local.snapshots + local.extras)
                .asSequence()
                .filter { it.providerId == ExternalProviderId.AUDIBLE.name }
                .filter { sameRecordingForRating(target, it) }
                .mapNotNull { it.listingId?.takeIf(ASIN_REGEX::matches) }
                .forEach(::add)
        }.distinct().take(MAX_AUDIBLE_ASINS)
        if (matchedAsins.isEmpty()) return emptyList()
        return try {
            val fetched = live.audibleRatingsByAsins(market, matchedAsins)
            val valid = prepareLiveEntries(fetched, target, settings, chartsEnabled, nativeObserved)
            snapshots.save(valid)
            valid
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            emptyList()
        }
    }

    private suspend fun refreshLocalApple(
        target: RatingMatchTarget,
        local: LocalLiveCandidates,
        settings: AppSettings,
        chartsEnabled: Boolean,
        nativeObserved: Long,
    ): List<SourceRatingEntry> = try {
        val valid = prepareLiveEntries(local.appleCharts, target, settings, chartsEnabled, nativeObserved)
        snapshots.save(valid)
        valid
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: Exception) {
        emptyList()
    }

    private suspend fun refreshAppleListing(
        listing: ExternalListing,
        target: RatingMatchTarget,
        market: String,
        settings: AppSettings,
        chartsEnabled: Boolean,
        nativeObserved: Long,
    ): List<SourceRatingEntry> = try {
        val fetched = charts.loadRatings(ExternalProviderId.APPLE_BOOKS, market)
            .filter {
                it.provider == ExternalProviderId.APPLE_BOOKS &&
                    it.storefront == market &&
                    it.listingId == listing.listingId &&
                    it.rating?.isPublished() == true
            }
            .map { apple ->
                SourceRatingEntry(
                    providerId = ExternalProviderId.APPLE_BOOKS.name,
                    storefront = apple.storefront,
                    label = defaultProviderBrandLabel(ExternalProviderId.APPLE_BOOKS.name, apple.storefront),
                    rating = checkNotNull(apple.rating),
                    title = apple.title,
                    author = apple.author,
                    language = apple.language,
                    detailUrl = apple.detailUrl,
                    narrator = apple.narrator,
                    listingId = apple.listingId,
                    rankFreshness = RANK_DETAIL,
                    observedAtEpochMs = clock.nowEpochMs(),
                )
            }
        val valid = prepareLiveEntries(fetched, target, settings, chartsEnabled, nativeObserved)
        snapshots.save(valid)
        valid
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: Exception) {
        emptyList()
    }

    private suspend fun refreshLitres(
        target: RatingMatchTarget,
        directId: Long?,
        local: LocalLiveCandidates,
        settings: AppSettings,
        chartsEnabled: Boolean,
        nativeObserved: Long,
    ): List<SourceRatingEntry> {
        if (!DiscoveryScope.isEnabled(BookSource.LITRES, settings)) return emptyList()
        val litresId = directId ?: (local.snapshots + local.extras)
            .asSequence()
            .filter { it.providerId == BookSource.LITRES.name }
            .filter { sameRecordingForRating(target, it) }
            .mapNotNull { it.listingId?.toLongOrNull() }
            .firstOrNull()
        if (litresId == null) return emptyList()
        return try {
            val fetched = live.litresRatingById(litresId)
            val valid = prepareLiveEntries(
                listOfNotNull(fetched),
                target,
                settings,
                chartsEnabled,
                nativeObserved,
            )
            snapshots.save(valid)
            valid
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun prepareLiveEntries(
        entries: List<SourceRatingEntry>,
        target: RatingMatchTarget,
        settings: AppSettings,
        chartsEnabled: Boolean,
        nativeObserved: Long,
    ): List<SourceRatingEntry> = entries.asSequence()
        .filter { it.isPublished() && isProviderEnabled(it.providerId, settings, chartsEnabled) }
        .filter { sameRecordingForRating(target, it) }
        .map { entry ->
            entry.copy(
                detailUrl = entry.detailUrl?.takeIf {
                    isValidProviderRatingUrl(entry.providerId, it)
                },
                rankFreshness = RANK_DETAIL,
                // Live completion strictly follows the native timestamp captured
                // before any gateway call, including under a fixed test clock.
                observedAtEpochMs = maxOf(entry.observedAtEpochMs, nativeObserved + 1L),
            )
        }
        .toList()

    private fun asinFromEntityId(entityId: String): String? =
        entityId.substringAfterLast(':').takeIf { ASIN_REGEX.matches(it) }

    private fun enabledSignature(settings: AppSettings, chartsEnabled: Boolean): String =
        DiscoveryScope.enabledSources(settings)
            .sortedBy { it.ordinal }
            .joinToString(",") + "#$chartsEnabled"

    private fun bookTarget(book: Book, targetStorefront: String) = RatingMatchTarget(
        title = book.title,
        author = book.author,
        narrator = book.narrator,
        language = book.language,
        source = book.source,
        workKey = book.workKey,
        storefront = if (book.source in RUSSIAN_NATIVE_SOURCES) "RU" else targetStorefront,
        providerId = book.source.name,
        listingId = book.id,
    )

    private fun listingTarget(listing: ExternalListing) = RatingMatchTarget(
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

    private suspend fun loadLocal(
        target: RatingMatchTarget,
        preferredStorefront: String,
        extraCandidates: List<SourceRatingEntry>,
        nativePrimary: (AppSettings) -> SourceRatingEntry?,
    ): RatingsPresentation {
        val settings = settingsRepository.settings.first()
        val chartsEnabled = profileStore.chartsEnabled.first()
        val markets = enabledMarkets(settings, chartsEnabled)
        val stored = snapshots.freshForProviders(markets)
        val candidates = (stored + extraCandidates).filter { entry ->
            entry.isPublished() && isProviderEnabled(entry.providerId, settings, chartsEnabled)
        }
        val matchedRecording = candidates.filter { entry ->
            entry.rating.scope == RatingScope.RECORDING && sameRecordingForRating(target, entry)
        }
        val matchedWork = candidates.filter { entry ->
            entry.rating.scope == RatingScope.WORK && matchesWorkForRating(target, entry)
        }
        return buildRatingsPresentation(
            nativePrimary = nativePrimary(settings),
            recordingCandidates = dedupeSourceEntries(
                matchedRecording,
                preferredStorefront = preferredStorefront,
            ),
            workCandidates = dedupeSourceEntries(
                matchedWork,
                preferredStorefront = preferredStorefront,
            ),
        )
    }

    suspend fun persistNativeDetailRating(book: Book) {
        val settings = settingsRepository.settings.first()
        if (book.source.name !in NATIVE_PERSISTENCE_PROVIDERS ||
            !DiscoveryScope.isEnabled(book.source, settings)
        ) {
            return
        }
        val rating = bookAttributedRating(book, providerLabel = book.source.name) ?: return
        val storefront = if (book.source in RUSSIAN_NATIVE_SOURCES) "RU" else "US"
        snapshots.save(
            listOf(
                SourceRatingEntry(
                    providerId = book.source.name,
                    storefront = storefront,
                    label = defaultProviderBrandLabel(book.source.name, storefront),
                    rating = rating,
                    title = book.title,
                    author = book.author,
                    language = book.language,
                    source = book.source,
                    workKey = book.workKey,
                    detailUrl = book.url?.takeIf { isValidProviderRatingUrl(book.source.name, it) },
                    narrator = book.narrator,
                    listingId = book.id,
                    rankFreshness = RANK_DETAIL,
                    observedAtEpochMs = clock.nowEpochMs(),
                ),
            ),
        )
    }

    private fun enabledMarkets(settings: AppSettings, chartsEnabled: Boolean): Map<String, Set<String>> =
        buildMap {
            if (chartsEnabled) put(ExternalProviderId.AUDIBLE.name, setOf("US", "GB"))
            put(ExternalProviderId.APPLE_BOOKS.name, setOf("US", "GB"))
            RUSSIAN_NATIVE_SOURCES.forEach { source ->
                if (DiscoveryScope.isEnabled(source, settings)) put(source.name, setOf("RU"))
            }
        }

    private fun isProviderEnabled(
        providerId: String,
        settings: AppSettings,
        chartsEnabled: Boolean,
    ): Boolean = when (providerId) {
        ExternalProviderId.AUDIBLE.name -> chartsEnabled
        ExternalProviderId.APPLE_BOOKS.name -> true
        BookSource.LITRES.name -> DiscoveryScope.isEnabled(BookSource.LITRES, settings)
        BookSource.KNIGAVUHE.name -> DiscoveryScope.isEnabled(BookSource.KNIGAVUHE, settings)
        BookSource.AKNINGA.name -> DiscoveryScope.isEnabled(BookSource.AKNINGA, settings)
        else -> false
    }

    private companion object {
        const val LIVE_THROTTLE_MS = 15L * 60L * 1000L
        const val MAX_AUDIBLE_ASINS = 10
        val ASIN_REGEX = Regex("[A-Z0-9]{10}")
        val US_GB_MARKETS = setOf("US", "GB")
        val RUSSIAN_NATIVE_SOURCES = setOf(BookSource.LITRES, BookSource.KNIGAVUHE, BookSource.AKNINGA)
        val NATIVE_PERSISTENCE_PROVIDERS = RUSSIAN_NATIVE_SOURCES.map { it.name }.toSet()
    }
}
