// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

data class SourceRatingGroupUi(
    val rows: List<SourceRatingEntry>,
    val combined: CombinedRatingGroup?,
)

data class RatingLinkOut(val id: String, val label: String, val url: String)

val GOODREADS_LINK_OUT = RatingLinkOut(
    id = "goodreads",
    label = "Goodreads",
    url = "https://www.goodreads.com/",
)

data class RatingsPresentation(
    val recording: SourceRatingGroupUi? = null,
    val work: SourceRatingGroupUi? = null,
    val linkOuts: List<RatingLinkOut> = listOf(GOODREADS_LINK_OUT),
) {
    val primaryGroup: CombinedRatingGroup? get() = recording?.combined ?: work?.combined
    val primaryIsCombined: Boolean get() = (primaryGroup?.weightedSourceCount ?: 0) >= 2
    val hasAnyPublishedRating: Boolean get() = recording != null || work != null
}

/** Builds detail rows by scope. A native non-whitelisted rating never enters combined math. */
fun buildRatingsPresentation(
    nativePrimary: SourceRatingEntry?,
    recordingCandidates: List<SourceRatingEntry>,
    workCandidates: List<SourceRatingEntry>,
): RatingsPresentation = RatingsPresentation(
    recording = buildSourceRatingGroup(nativePrimary, recordingCandidates, RatingScope.RECORDING),
    work = buildSourceRatingGroup(nativePrimary, workCandidates, RatingScope.WORK),
)

/** Synchronously removes disabled providers and recomputes each remaining scope group. */
fun filterPresentationToEnabled(
    presentation: RatingsPresentation,
    enabledProviderIds: Set<String>,
): RatingsPresentation = presentation.copy(
    recording = presentation.recording.filtered(enabledProviderIds, RatingScope.RECORDING),
    work = presentation.work.filtered(enabledProviderIds, RatingScope.WORK),
)

private fun SourceRatingGroupUi?.filtered(
    enabledProviderIds: Set<String>,
    scope: RatingScope,
): SourceRatingGroupUi? {
    val rows = this?.rows.orEmpty().filter { it.providerId in enabledProviderIds }
    if (rows.isEmpty()) return null
    return SourceRatingGroupUi(rows = rows, combined = combineScopeGroup(rows, scope))
}

private fun buildSourceRatingGroup(
    nativePrimary: SourceRatingEntry?,
    scopeCandidates: List<SourceRatingEntry>,
    scope: RatingScope,
): SourceRatingGroupUi? {
    val whitelistRows = dedupeSourceEntries(scopeCandidates, whitelistOnly = true)
    val native = nativePrimary?.takeIf {
        it.rating.isPublished() && it.rating.scope == scope
    }
    val nativeIsWhitelisted = native?.isPublished() == true
    val mergedWhitelistRows = if (nativeIsWhitelisted) {
        dedupeSourceEntries(whitelistRows + checkNotNull(native), whitelistOnly = true)
    } else {
        whitelistRows
    }
    val nativeKey = native?.let { it.providerId to it.storefront }
    val nativeRow = when {
        native == null -> null
        nativeIsWhitelisted -> mergedWhitelistRows.firstOrNull {
            (it.providerId to it.storefront) == nativeKey
        }
        else -> native
    }
    val remaining = mergedWhitelistRows
        .filterNot { nativeRow != null && (it.providerId to it.storefront) == nativeKey }
        .sortedWith(
            compareByDescending<SourceRatingEntry> { it.rating.voteCount ?: -1 }
                .thenBy { it.providerId }
                .thenBy { it.storefront },
        )
    val rows = listOfNotNull(nativeRow) + remaining
    if (rows.isEmpty()) return null
    val combinedInput = if (nativeIsWhitelisted) {
        rows.filter { it.isPublished() }
    } else {
        whitelistRows
    }
    return SourceRatingGroupUi(
        rows = rows,
        combined = combineScopeGroup(combinedInput, scope),
    )
}
