// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

internal fun langSubtag(raw: String?): String? =
    LanguageTags.normalize(raw)?.let { LanguageTags.primarySubtag(it.tag) }

internal fun isSafeSubtitleSuffix(suffix: String): Boolean {
    val t = suffix.trim()
    return t.isEmpty() || (
        t.none { it.isDigit() } &&
            !t.contains("book", ignoreCase = true) &&
            !t.contains("книг", ignoreCase = true)
        )
}

internal fun strictTitleAuthorMatch(
    titleA: String,
    authorA: String?,
    sourceA: BookSource?,
    titleB: String,
    authorB: String?,
    sourceB: BookSource?,
): Boolean {
    if (sourceA == BookSource.YOUTUBE || sourceB == BookSource.YOUTUBE) return false
    val tokensA = SeriesCrossMatcher.authorTokens(authorA)
    val tokensB = SeriesCrossMatcher.authorTokens(authorB)
    if (tokensA.isEmpty() || tokensB.isEmpty() || tokensA != tokensB) return false

    val fullTitleA = WorkIdentity.normalizeTitle(titleA)
    val fullTitleB = WorkIdentity.normalizeTitle(titleB)
    if (fullTitleA.isNotEmpty() && fullTitleA == fullTitleB) return true

    val baseTitleA = WorkIdentity.normalizeTitle(titleA.substringBefore(':'))
    val baseTitleB = WorkIdentity.normalizeTitle(titleB.substringBefore(':'))
    return baseTitleA.isNotEmpty() && baseTitleA == baseTitleB &&
        isSafeSubtitleSuffix(titleA.substringAfter(':', "")) &&
        isSafeSubtitleSuffix(titleB.substringAfter(':', ""))
}

internal fun sameRecordingForRating(target: RatingMatchTarget, entry: SourceRatingEntry): Boolean {
    if (!entry.isPublished() || entry.rating.scope != RatingScope.RECORDING) return false
    if (target.source == BookSource.YOUTUBE || entry.source == BookSource.YOUTUBE) return false

    if (
        target.providerId != null && target.providerId == entry.providerId &&
        !target.listingId.isNullOrBlank() && target.listingId == entry.listingId &&
        target.storefront == entry.storefront
    ) {
        return true
    }

    if (!strictTitleAuthorMatch(
            target.title,
            target.author,
            target.source,
            entry.title,
            entry.author,
            entry.source,
        )
    ) {
        return false
    }

    val targetLanguage = langSubtag(target.language)
    val entryLanguage = langSubtag(entry.language)
    if (targetLanguage != null && entryLanguage != null && targetLanguage != entryLanguage) return false
    if ((targetLanguage == null) != (entryLanguage == null) && target.storefront != entry.storefront) {
        return false
    }

    val targetNarrator = SeriesCrossMatcher.normalizeName(target.narrator)
    val entryNarrator = SeriesCrossMatcher.normalizeName(entry.narrator)
    if (targetNarrator.isEmpty() || entryNarrator.isEmpty()) return false
    if (targetNarrator == entryNarrator) return true

    val targetNarratorTokens = SeriesCrossMatcher.authorTokens(target.narrator)
    val entryNarratorTokens = SeriesCrossMatcher.authorTokens(entry.narrator)
    return targetNarratorTokens.isNotEmpty() && entryNarratorTokens.isNotEmpty() &&
        targetNarratorTokens == entryNarratorTokens
}

internal fun matchesWorkForRating(target: RatingMatchTarget, entry: SourceRatingEntry): Boolean {
    if (!entry.isPublished() || entry.rating.scope != RatingScope.WORK) return false
    if (!strictTitleAuthorMatch(
            target.title,
            target.author,
            target.source,
            entry.title,
            entry.author,
            entry.source,
        )
    ) {
        return false
    }

    val verifiedWorkMatch = !target.workKey.isNullOrBlank() && target.workKey == entry.workKey
    if (verifiedWorkMatch) return true
    val targetLanguage = langSubtag(target.language)
    val entryLanguage = langSubtag(entry.language)
    return targetLanguage != null && entryLanguage != null && targetLanguage == entryLanguage
}
