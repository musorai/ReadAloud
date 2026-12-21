package org.readaloud.app.domain.model

import java.time.Duration
import kotlin.math.ln
import kotlin.math.roundToInt

/** Ranking inputs are facts about one edition. Unknown signals carry no implied score. */
data class ProfileCandidate(
    val book: Book,
    val access: AccessKind,
    val rating: AttributedRating? = null,
    val taste: Double? = null,
    val similarity: Double? = null,
    val knownCreator: Boolean? = null,
    val recordedFeedback: Double = 1.0,
    val started: Boolean = false,
    val localCopy: Boolean = false,
    val chartPosition: Int? = null,
    val finished: Boolean = false,
)

enum class ProfileReason { TASTE, SIMILARITY, CREATOR, POPULARITY, QUALITY, ACCESS, RECENCY }

data class ProfileRank(val book: Book, val score: Double, val reason: ProfileReason?, val access: AccessKind, val chartSignal: Boolean = false)

fun Book.personalRatingKey(): String =
    workKey?.takeIf(String::isNotBlank)?.let { "work:$it" } ?: "recording:${source.name}:$id"

// Cards and the weighted order use the same published hundredths.
internal fun AttributedRating.displayScore(): Double =
    java.math.BigDecimal.valueOf(score).setScale(2, java.math.RoundingMode.HALF_UP).toDouble()

// Compare each provider's own evidence. Keep personal stars and chart positions separate.
internal fun AttributedRating.qualifiesForTopRated() = isPublished() &&
    (voteCount ?: 0) >= PopularRanking.MIN_VOTES

// Put all provider averages on a five-star scale before weighting by audience size.
private fun AttributedRating.weightedScore(): Double =
    displayScore() * (voteCount ?: 0) * (5.0 / scale)

internal fun <T> byPublishedRating(rating: (T) -> AttributedRating): Comparator<T> =
    compareByDescending<T> { rating(it).weightedScore() }
        .thenByDescending { rating(it).voteCount ?: 0 }

object ProfileRanking {
    fun rank(
        profile: DiscoveryProfile,
        candidates: List<ProfileCandidate>,
        enabled: Set<BookSource>,
        includeExternal: Boolean,
        completedRecordings: Set<String>,
        completedWorks: Set<String>,
        currentRecording: String?,
        dismissed: Set<String>,
        now: Long,
        limit: Int = 30,
    ): List<ProfileRank> {
        if (limit <= 0 || profile.kind == ProfileKind.BESTSELLERS) return emptyList()
        val accessibleOnly = profile.access == ProfileAccess.ACCESSIBLE_ONLY ||
            profile.access == ProfileAccess.INHERIT && !includeExternal
        val languages = profile.languages.mapNotNull(LanguageTags::primarySubtag).toSet()
        val maxRuntime = profile.maxMinutes?.let { Duration.ofMinutes(it.toLong()).toMillis() }
        val eligible = candidates.filter { candidate ->
            val book = candidate.book
            val key = RecommendationEngine.key(book)
            book.source in enabled && key != currentRecording && key !in completedRecordings &&
                key !in dismissed && "rec:$key" !in dismissed && book.workKey !in dismissed && book.workKey?.let { it in completedWorks } != true &&
                candidate.access != AccessKind.UNAVAILABLE &&
                (!accessibleOnly || candidate.access == AccessKind.FULL) &&
                (languages.isEmpty() || LanguageTags.primarySubtag(book.language.orEmpty()) in languages) &&
                (maxRuntime == null || book.durationMs?.let { it <= maxRuntime } == true) &&
                profile.catalogueFilters.matches(book) &&
                profile.catalogueFilters.listening.matches(candidate.started, candidate.finished) &&
                profile.matchesTitle(book.title, book.author, book.narrator) &&
                when (profile.kind) {
                    ProfileKind.MY_LIBRARY -> (candidate.localCopy || book.source == BookSource.ABS_SERVER) && candidate.access == AccessKind.FULL
                    ProfileKind.FREE -> book.source in DiscoveryAccess.STRUCTURAL_FULL && candidate.access == AccessKind.FULL
                    else -> true
                }
        }
        if (profile.kind == ProfileKind.TOP_RATED) {
            if (!profile.includeCatalogueRatings) return emptyList()
            return eligible.filter { it.rating?.qualifiesForTopRated() == true }
                .sortedWith(byPublishedRating { checkNotNull(it.rating) })
                .map { ProfileRank(it.book, checkNotNull(it.rating).weightedScore(), ProfileReason.QUALITY, it.access) }
                .take(limit)
        }
        val listenerMax = eligible.groupBy { it.book.source }.mapValues { (_, group) ->
            group.mapNotNull { it.book.listenersCount }.maxOrNull()?.takeIf { it > 0L }
        }
        val signals = eligible.map { candidate ->
            val book = candidate.book
            val listeners = book.listenersCount?.coerceAtLeast(0)?.let { count ->
                listenerMax[book.source]?.let { max -> ln(count.toDouble() + 1) / ln(max.toDouble() + 1) }
            }
            // Unknown popularity contributes 0.5. Even a lower chart position
            // supplies positive evidence relative to that neutral value.
            val chart = candidate.chartPosition?.let { 0.5 + 0.5 / (1.0 + it.coerceAtLeast(0)) }
            val popularity = listOfNotNull(listeners, chart).maxOrNull()
            val quality = candidate.rating?.takeIf {
                it.isPublished() &&
                    RatingEligibility.canInfluence(it, RatingEligibility.hasBaseline(it.provider))
            }?.let { it.score / it.scale }
            val access = when (candidate.access) {
                AccessKind.FULL -> 1.0
                AccessKind.PREVIEW -> 0.35
                else -> null
            }
            val recency = book.releaseDate?.takeIf { it in 1..now }?.let {
                (1.0 - (now - it).toDouble() / Duration.ofDays(365).toMillis()).coerceIn(0.0, 1.0)
            }
            listOf(candidate.taste, candidate.similarity, candidate.knownCreator?.let { if (it) 1.0 else 0.0 },
                popularity, quality, access, recency)
        }
        val userWeights = profile.weights.values().map { it.coerceIn(0, 100) }
        val chosen = userWeights.takeUnless { it.all { weight -> weight == 0 } } ?: ProfileWeights.BALANCED.values()
        val covered = chosen.indices.map { index -> if (signals.any { it[index] != null }) chosen[index] else 0 }
        val total = covered.sum()
        val day = now / Duration.ofDays(1).toMillis()
        val ordered = eligible.zip(signals).map { (candidate, measures) ->
            val points = covered.indices.map { index -> (measures[index]?.coerceIn(0.0, 1.0) ?: 0.5) * covered[index] }
            val score = if (total == 0) 0.5 else points.sum() / total
            val dominant = covered.indices.filter { measures[it] != null && points[it] > 0.0 }.maxByOrNull { points[it] }
            ProfileRank(candidate.book, score * candidate.recordedFeedback.coerceIn(0.0, 1.0),
                dominant?.let(ProfileReason.entries::get), candidate.access, candidate.chartPosition != null)
        }.sortedWith(
            compareByDescending<ProfileRank> { it.score }
                .thenBy { (RecommendationEngine.key(it.book) + day).hashCode() }
                .thenBy { RecommendationEngine.key(it.book) },
        )
        val authors = mutableMapOf<Set<String>, Int>()
        val series = mutableSetOf<Pair<BookSource, String>>()
        val works = mutableSetOf<String>()
        val results = mutableListOf<ProfileRank>()
        val fraction = profile.exploration.coerceIn(0, 100) / 100.0
        val exploration = (minOf(limit, ordered.size) * fraction).roundToInt()
        val knownCreators = eligible.filter { it.knownCreator == true }.mapTo(hashSetOf()) { RecommendationEngine.key(it.book) }
        fun append(rank: ProfileRank) {
            val book = rank.book
            val author = SeriesCrossMatcher.authorTokens(book.author)
            val group = book.seriesId?.takeIf(String::isNotBlank)?.let { book.source to it }
            val key = book.workKey?.takeIf(String::isNotBlank)?.let { "work:$it" } ?: RecommendationEngine.key(book)
            if (key in works || author.isNotEmpty() && (authors[author] ?: 0) >= 2 ||
                group != null && group in series
            ) return
            works += key
            if (author.isNotEmpty()) authors[author] = (authors[author] ?: 0) + 1
            if (group != null) series += group
            results += rank
        }
        // Reserve positions in the visible prefix too. Reserving only the
        // tail of a 30-book list leaves the ten Home cards unchanged.
        val unfamiliar = ordered.filterNot { RecommendationEngine.key(it.book) in knownCreators }.iterator()
        val ranked = ordered.iterator()
        var fresh = 0
        while (results.size < limit && ranked.hasNext()) {
            val target = minOf(exploration, ((results.size + 1) * fraction).roundToInt())
            val next = if (fresh < target && unfamiliar.hasNext()) unfamiliar.next() else ranked.next()
            val before = results.size
            append(next)
            if (results.size > before && RecommendationEngine.key(next.book) !in knownCreators) fresh++
        }
        return results
    }
}
