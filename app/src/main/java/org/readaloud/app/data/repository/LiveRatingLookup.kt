package org.readaloud.app.data.repository

import javax.inject.Inject
import javax.inject.Singleton
import org.readaloud.app.data.remote.audible.AudibleApi
import org.readaloud.app.data.remote.audible.AudibleListingMapper
import org.readaloud.app.data.remote.litres.LitresApi
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.RANK_DETAIL
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.SourceRatingEntry
import org.readaloud.app.domain.model.defaultProviderBrandLabel
import org.readaloud.app.domain.model.isPublished
import org.readaloud.app.domain.model.isValidProviderRatingUrl
import org.readaloud.app.domain.model.normalizeUsGb
import org.readaloud.app.util.DiscoveryClock

interface LiveRatingLookup {
    suspend fun audibleRatingsByAsins(storefront: String, asins: List<String>): List<SourceRatingEntry>
    suspend fun litresRatingById(id: Long): SourceRatingEntry?
}

@Singleton
class DefaultLiveRatingLookup @Inject constructor(
    private val audibleApi: AudibleApi,
    private val litresApi: LitresApi,
    private val clock: DiscoveryClock,
) : LiveRatingLookup {

    override suspend fun audibleRatingsByAsins(
        storefront: String,
        asins: List<String>,
    ): List<SourceRatingEntry> = audibleApi.lookupByAsins(storefront, asins).mapNotNull { dto ->
        val listing = AudibleListingMapper.toListing(
            dto,
            ExternalProviderId.AUDIBLE,
            normalizeUsGb(storefront),
        ) ?: return@mapNotNull null
        val rating = listing.rating?.takeIf { it.isPublished() } ?: return@mapNotNull null
        SourceRatingEntry(
            providerId = ExternalProviderId.AUDIBLE.name,
            storefront = listing.storefront,
            label = defaultProviderBrandLabel(ExternalProviderId.AUDIBLE.name, listing.storefront),
            rating = rating,
            title = listing.title,
            author = listing.author,
            language = listing.language,
            detailUrl = listing.detailUrl.takeIf {
                isValidProviderRatingUrl(ExternalProviderId.AUDIBLE.name, it)
            },
            narrator = listing.narrator,
            listingId = listing.listingId,
            rankFreshness = RANK_DETAIL,
            observedAtEpochMs = clock.nowEpochMs(),
        )
    }

    override suspend fun litresRatingById(id: Long): SourceRatingEntry? {
        val art = litresApi.art(id)
        val rawScore = art.rating?.ratedAvg ?: return null
        val rating = AttributedRating(
            provider = "Litres",
            score = rawScore,
            scale = 5.0,
            voteCount = art.rating?.ratedTotalCount?.takeIf { it > 0 },
            scope = RatingScope.RECORDING,
        ).takeIf { it.isPublished() } ?: return null
        val author = art.persons.filter { it.role == "author" }
            .mapNotNull { it.fullName }
            .joinToString(", ")
            .takeIf { it.isNotBlank() }
        val narrator = art.persons.filter { it.role == "reader" }
            .mapNotNull { it.fullName }
            .joinToString(", ")
            .takeIf { it.isNotBlank() }
        return SourceRatingEntry(
            providerId = BookSource.LITRES.name,
            storefront = "RU",
            label = defaultProviderBrandLabel(BookSource.LITRES.name, "RU"),
            rating = rating,
            title = art.title.orEmpty(),
            author = author,
            language = art.languageCode,
            source = BookSource.LITRES,
            detailUrl = art.url?.takeIf { isValidProviderRatingUrl(BookSource.LITRES.name, it) },
            narrator = narrator,
            listingId = id.toString(),
            rankFreshness = RANK_DETAIL,
            observedAtEpochMs = clock.nowEpochMs(),
        )
    }
}
