// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import java.io.IOException

/**
 * One page of results from a catalogue source (review remediation F5.0,
 * findings B3/B4): `search` and `getNewReleases` return this instead of a bare
 * list, and a FAILED fetch throws - no repository turns a failure into an
 * empty list.
 *
 * - [books]: the page's books, after the source's own honesty filters.
 * - [fullPage]: the RAW source page was full before filtering (akniga's
 *   12-card page, Knigavuhe's ~10-card page, the requested window). Load-more
 *   decisions read this, never `books.size >= pageSize`: exclusions can
 *   legitimately shrink a full page.
 * - [partial]: the page is known incomplete (e.g. Knigavuhe validation ran
 *   out of budget with only some candidates verified). An unverified book is
 *   omitted, never shown, and the page says so.
 * - [nextCursor]: opaque continuation token for load-more (the next source
 *   page to read); null when the source is exhausted or has no pages.
 * - [fromCache]: the page was served from the local cache (TTL hit or an
 *   offline short-circuit), so it is NOT confirmed live.
 */
data class SourcePage(
    val books: List<Book>,
    val fullPage: Boolean = false,
    val partial: Boolean = false,
    val nextCursor: String? = null,
    val fromCache: Boolean = false,
    /**
     * The ids the RAW page carried before the source's own client-side
     * filters (LibriVox's language filter) shrank it (review remediation
     * F8.4 review round): the scan window is the UNFILTERED first page, so a
     * book hidden by today's language preference is recorded as seen and
     * never surfaces as new when the preference changes. Null when the page
     * has no separate raw window - the window then falls back to [books].
     */
    val windowIds: List<String>? = null,
)

/**
 * Raised instead of returning an empty page when a fetch cannot run because
 * the device is offline and no cached page exists (review remediation F5.0).
 * An offline short-circuit WITH a cache returns the cached page
 * (`fromCache = true`); without one it throws this - an empty list would read
 * as "the catalogue has no such books".
 */
class OfflineException : IOException("offline and nothing cached")
