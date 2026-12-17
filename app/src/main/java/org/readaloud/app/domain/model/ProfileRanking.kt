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
    val finished: Boolean = false,
)

enum class ProfileReason { TASTE, SIMILARITY, CREATOR, POPULARITY, QUALITY, ACCESS, RECENCY }

data class ProfileRank(val book: Book, val score: Double, val reason: ProfileReason?, val access: AccessKind)

fun Book.personalRatingKey(): String =
    workKey?.takeIf(String::isNotBlank)?.let { "work:$it" } ?: "recording:${source.name}:$id"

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
        val accessibleOnly = !includeExternal || profile.access == ProfileAccess.ACCESSIBLE_ONLY
        val languages = profile.languages.mapNotNull(LanguageTags::primarySubtag).toSet()
        val maxRuntime = profile.maxMinutes?.let { Duration.ofMinutes(it.toLong()).toMillis() }
        val eligible = candidates.filter { candidate ->
            val book = candidate.book
            val key = RecommendationEngine.key(book)
            book.source in enabled && key != currentRecording && key !in completedRecordings &&
                key !in dismissed && book.workKey?.let { it in completedWorks } != true &&
                candidate.access != AccessKind.UNAVAILABLE &&
                (!accessibleOnly || candidate.access == AccessKind.FULL) &&
                (languages.isEmpty() || LanguageTags.primarySubtag(book.language.orEmpty()) in languages) &&
                (maxRuntime == null || book.durationMs?.let { it <= maxRuntime } == true) &&
                profile.catalogueFilters.matches(book) &&
                profile.catalogueFilters.listening.matches(candidate.started, candidate.finished) &&
                (profile.titleFilter.isBlank() || listOf(book.title, book.author, book.narrator.orEmpty())
                    .any { it.contains(profile.titleFilter, ignoreCase = true) }) &&
                when (profile.kind) {
                    ProfileKind.MY_LIBRARY -> book.source == BookSource.ABS_SERVER && candidate.access == AccessKind.FULL
                    ProfileKind.FREE -> book.source in DiscoveryAccess.STRUCTURAL_FULL && candidate.access == AccessKind.FULL
                    else -> true
                }
        }
        val listenerMax = eligible.groupBy { it.book.source }.mapValues { (_, group) ->
            group.mapNotNull { it.book.listenersCount }.maxOrNull()?.takeIf { it > 0L }
        }
        val signals = eligible.map { candidate ->
            val book = candidate.book
            val popularity = book.listenersCount?.coerceAtLeast(0)?.let { count ->
                listenerMax[book.source]?.let { max -> ln(count.toDouble() + 1) / ln(max.toDouble() + 1) }
            }
            val quality = candidate.rating?.takeIf {
                it.scale > 0.0 && it.score.isFinite() && it.score in 0.0..it.scale &&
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
                dominant?.let(ProfileReason.entries::get), candidate.access)
        }.sortedWith(
            compareByDescending<ProfileRank> { it.score }
                .thenBy { (RecommendationEngine.key(it.book) + day).hashCode() }
                .thenBy { RecommendationEngine.key(it.book) },
        )
        val authors = mutableMapOf<Set<String>, Int>()
        val series = mutableMapOf<Pair<BookSource, String>, Int>()
        val works = mutableSetOf<String>()
        val results = mutableListOf<ProfileRank>()
        val exploration = (limit * profile.exploration.coerceIn(0, 100) / 100.0).roundToInt()
        val knownCreators = eligible.filter { it.knownCreator == true }.mapTo(hashSetOf()) { RecommendationEngine.key(it.book) }
        fun append(rank: ProfileRank) {
            val book = rank.book
            val author = SeriesCrossMatcher.authorTokens(book.author)
            val group = book.seriesId?.let { book.source to it }
            val key = book.workKey?.takeIf(String::isNotBlank)?.let { "work:$it" } ?: RecommendationEngine.key(book)
            if (key in works || author.isNotEmpty() && (authors[author] ?: 0) >= 2 ||
                group != null && (series[group] ?: 0) >= 2
            ) return
            works += key
            if (author.isNotEmpty()) authors[author] = (authors[author] ?: 0) + 1
            if (group != null) series[group] = (series[group] ?: 0) + 1
            results += rank
        }
        ordered.asSequence().takeWhile { results.size < limit - exploration }.forEach(::append)
        if (exploration > 0) {
            ordered.asSequence().filterNot { RecommendationEngine.key(it.book) in knownCreators }
                .takeWhile { results.size < limit }.forEach(::append)
        }
        ordered.asSequence().takeWhile { results.size < limit }.forEach(::append)
        val selected = results.toSet()
        return ordered.filter { it in selected }
    }
}
