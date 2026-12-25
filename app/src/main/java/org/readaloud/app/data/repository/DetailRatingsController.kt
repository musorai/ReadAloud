package org.readaloud.app.data.repository

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import org.readaloud.app.data.local.prefs.DiscoveryProfileStore
import org.readaloud.app.domain.model.AppSettings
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
import org.readaloud.app.domain.model.buildRatingsPresentation
import org.readaloud.app.domain.model.dedupeSourceEntries
import org.readaloud.app.domain.model.defaultProviderBrandLabel
import org.readaloud.app.domain.model.isPublished
import org.readaloud.app.domain.model.isValidProviderRatingUrl
import org.readaloud.app.domain.model.matchesWorkForRating
import org.readaloud.app.domain.model.sameRecordingForRating
import org.readaloud.app.domain.repository.ExternalChartsLoader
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

    suspend fun loadLocalForBook(
        book: Book,
        targetStorefront: String,
        extraCandidates: List<SourceRatingEntry> = emptyList(),
    ): RatingsPresentation = loadLocalForBook(
        book = book,
        targetStorefront = targetStorefront,
        extraCandidates = extraCandidates,
        nativeObservedAtEpochMs = clock.nowEpochMs(),
    )

    private suspend fun loadLocalForBook(
        book: Book,
        targetStorefront: String,
        extraCandidates: List<SourceRatingEntry>,
        nativeObservedAtEpochMs: Long,
    ): RatingsPresentation {
        val target = RatingMatchTarget(
            title = book.title,
            author = book.author,
            narrator = book.narrator,
            language = book.language,
            source = book.source,
            workKey = book.workKey,
            storefront = targetStorefront,
            providerId = book.source.name,
            listingId = book.id,
        )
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
    ): RatingsPresentation {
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
                    observedAtEpochMs = clock.nowEpochMs(),
                )
            }
        }
    }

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
        val RUSSIAN_NATIVE_SOURCES = setOf(BookSource.LITRES, BookSource.KNIGAVUHE, BookSource.AKNINGA)
        val NATIVE_PERSISTENCE_PROVIDERS = RUSSIAN_NATIVE_SOURCES.map { it.name }.toSet()
    }
}
