package org.readaloud.app.data.remote.audible

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import org.readaloud.app.data.remote.audible.dto.AudibleProductDto
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.ExternalCatalogUnavailableException
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.ExternalSearchPage
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.repository.ExternalCatalogRepository

/**
 * The Audible external catalogue adapter (capability matrix AUDIBLE rows).
 * Listings and attributed ratings are verified; charts and genre browse are
 * NOT (stays disabled). The adapter never simulates playback access: every
 * listing is `Preview`-at-best — audio is DRM-protected end to end, so the
 * only in-app action is the verified link-out (and a sample via the app's
 * preview path in the book view).
 */
@Singleton
class AudibleCatalogRepository @Inject constructor(
    private val api: AudibleApi,
) : ExternalCatalogRepository {

    override val provider: ExternalProviderId = ExternalProviderId.AUDIBLE

    override fun supports(storefront: String): Boolean =
        storefront in SUPPORTED_STOREFRONTS

    override suspend fun search(
        query: String,
        storefront: String,
        page: Int,
    ): ExternalSearchPage {
        if (!supports(storefront)) {
            throw ExternalCatalogUnavailableException(
                provider,
                "Audible has no verified $storefront storefront (capability matrix)",
            )
        }
        val response = try {
            api.search(query, storefront, page, PAGE_SIZE)
        } catch (e: AudibleApi.AudibleCatalogHttpException) {
            throw ExternalCatalogUnavailableException(provider, "Audible catalog HTTP ${e.code}", e)
        } catch (e: Exception) {
            // Decode failures and IO errors degrade to the unavailability
            // ladder — never a crash, never a fabricated page.
            if (e is kotlinx.coroutines.CancellationException) throw e
            throw ExternalCatalogUnavailableException(provider, "Audible catalog failed: ${e.message}", e)
        }

        val listings = response.products.mapNotNull { it.toListing(storefront) }
        val hasMore = response.totalResults?.let { total ->
            (page + 1) * PAGE_SIZE < total
        } ?: false
        return ExternalSearchPage(listings = listings, hasMore = hasMore)
    }

    private fun AudibleProductDto.toListing(storefront: String): ExternalListing? {
        val asin = asin.trim()
        if (asin.isEmpty()) return null
        val title = title?.trim().orEmpty()
        if (title.isEmpty()) return null
        val overall = rating?.overallDistribution
        val audRating = overall?.averageRating?.let { score ->
            AttributedRating(
                provider = "Audible",
                score = score,
                scale = 5.0,
                voteCount = overall.numRatings,
                scope = RatingScope.RECORDING,
                dimension = "overall",
            )
        }
        return ExternalListing(
            provider = provider,
            storefront = storefront,
            listingId = asin,
            title = title,
            author = authors.takeIf { it.isNotEmpty() }?.joinToString(", ") { it.name },
            narrator = narrators.takeIf { it.isNotEmpty() }?.joinToString(", ") { it.name },
            coverUrl = productImages?.largestCover(),
            detailUrl = detailUrl(asin, storefront),
            price = null, // price response group unverified anonymously — never invented
            currency = null,
            rating = audRating,
            language = language?.normalizedLanguageTag(),
        )
    }

    private fun Map<String, String>.largestCover(): String? =
        entries.filter { it.key.toIntOrNull() != null }
            .maxByOrNull { it.key.toInt() }
            ?.value
            ?.takeIf { it.startsWith("https://") }

    private fun detailUrl(asin: String, storefront: String): String =
        if (storefront == "GB") "https://www.audible.co.uk/pd/$asin"
        else "https://www.audible.com/pd/$asin"

    private fun String.normalizedLanguageTag(): String = when (trim().lowercase()) {
        "english" -> "en"
        "german" -> "de"
        "french" -> "fr"
        "spanish" -> "es"
        "italian" -> "it"
        "russian" -> "ru"
        else -> trim().lowercase()
    }

    private companion object {
        val SUPPORTED_STOREFRONTS = setOf("US", "GB")
        const val PAGE_SIZE = 10
    }
}
