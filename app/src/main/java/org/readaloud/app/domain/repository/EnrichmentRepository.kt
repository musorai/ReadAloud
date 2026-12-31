// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.repository

import kotlinx.coroutines.flow.Flow
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.EnrichmentRecord

/**
 * Optional metadata enrichment (product doc section 4; plan Task 16.1).
 * Privacy is the contract: with the setting off (the default) no query ever
 * leaves the device; when on, only the bibliographic query (title, author)
 * is sent, results are cached with provenance, and ambiguous matches stay
 * unlinked.
 */
interface EnrichmentRepository {
    /**
     * Looks up (or reads from cache) the enrichment record for [book].
     * Returns null when enrichment is disabled, nothing matched, or the
     * lookup failed; failures are never cached.
     */
    suspend fun lookup(book: Book): EnrichmentRecord?

    fun observeFor(bookKey: String): Flow<EnrichmentRecord?>
}