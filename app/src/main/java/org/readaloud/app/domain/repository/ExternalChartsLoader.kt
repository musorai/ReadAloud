package org.readaloud.app.domain.repository

import org.readaloud.app.domain.model.PopularRanking

/**
 * The provider-published popularity charts behind the Popular lane's
 * external rows (discovery design section 6; capability matrix chart rows).
 * Query-less, storefront-partitioned provider feeds; implementations degrade
 * per provider and never cache a failed fetch. See
 * org.readaloud.app.data.repository.DefaultExternalChartsLoader.
 */
interface ExternalChartsLoader {
    suspend fun load(storefront: String): List<PopularRanking.Ranked.ChartRanked>

    /** A listing may appear in several native charts, at a different position in each. */
    suspend fun loadNative(storefront: String): List<PopularRanking.Ranked.ChartRanked> = load(storefront)
}
