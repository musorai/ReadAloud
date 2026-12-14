package org.readaloud.app.domain.repository

import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.ExternalSearchPage

/**
 * One external catalogue adapter (discovery design section 8): provider-scoped,
 * structurally cookie-free, with its own storefront partition and pagination.
 * External providers are separate from [BookSource] — nothing here is playable.
 */
interface ExternalCatalogRepository {

    val provider: ExternalProviderId

    /** Storefronts this provider verified per the P0 capability matrix. */
    fun supports(storefront: String): Boolean

    /**
     * One page for the submitted query in [storefront]. Page numbering is the
     * provider's own continuation (Audible `page`, Apple `offset`).
     */
    suspend fun search(query: String, storefront: String, page: Int): ExternalSearchPage
}
