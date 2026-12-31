// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.repository

import kotlinx.coroutines.flow.Flow
import org.readaloud.app.domain.model.SavedSearch
import org.readaloud.app.domain.model.SavedSearchQuery

/**
 * Saved, rerunnable searches (product doc section 4.1). A saved search stores the
 * query plus its entity type, filters, sort, and source scope, not a frozen result
 * list; rerunning re-executes against the current catalogues. [pinnedToHome]
 * optionally surfaces it as a Home shelf. Saving never implies notifications.
 */
interface SavedSearchRepository {
    fun observeSavedSearches(): Flow<List<SavedSearch>>
    fun observePinned(): Flow<List<SavedSearch>>
    suspend fun get(id: String): SavedSearch?
    suspend fun save(name: String, query: SavedSearchQuery): SavedSearch
    suspend fun update(saved: SavedSearch)
    suspend fun delete(id: String)
    suspend fun setPinned(id: String, pinned: Boolean)
}