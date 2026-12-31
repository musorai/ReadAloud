// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import org.readaloud.app.domain.repository.FeedbackEvent
import kotlin.math.pow

/**
 * Recommendation feedback weighting and rating-based tie-breaks (discovery
 * design section 2) — PURE functions, unit-tested; the engine consumes them.
 *
 * Feedback: a verified-group dismissal multiplies that reason group's
 * positive affinity by 0.75 per DISTINCT dismissed target, floored at 0.5.
 * A no-reason dismissal (null group) hides its target but never changes a
 * weight. Undo removes exactly one event and the weights re-derive from the
 * remaining events — the function is recomputed from the stored events, so
 * there is no incremental state to corrupt.
 *
 * Ratings: for the initial ranking, a rating needs at least 20 eligible
 * votes to break ties; a documented source/scope prior is worth 25 votes
 * when a baseline exists; with no baseline, 50 votes are required. A
 * missing vote count can never influence ranking. The display score stays
 * as published.
 */
object FeedbackWeights {

    /** Per distinct dismissed target in a group. */
    const val STEP = 0.75

    /** The weight floor. */
    const val FLOOR = 0.5

    /** The documented multiplier, applied once per distinct dismissed target. */
    fun weightFor(distinctTargets: Int): Double = maxOf(FLOOR, STEP.pow(distinctTargets))

    /**
     * The group weight from the CURRENT events: the affinity multiplies by
     * 0.75 per distinct dismissed target carrying that reason group, floored
     * at 0.5 (0.75^n). Groups with no dismissals are absent from the map
     * (weight 1.0 by convention).
     */
    fun compute(events: List<FeedbackEvent>, reasonGroupOf: (FeedbackEvent) -> String?): Map<String, Double> {
        val counts = mutableMapOf<String, MutableSet<String>>()
        for (event in events) {
            val group = reasonGroupOf(event) ?: continue // no-reason: no weight change
            counts.getOrPut(group) { mutableSetOf() }.add(event.targetKey)
        }
        return counts.mapValues { (_, distinctTargets) ->
            maxOf(FLOOR, STEP.pow(distinctTargets.size))
        }
    }
}

/** Rating-based tie-break eligibility (design section 2). */
object RatingEligibility {

    /** Ratings with fewer eligible votes never break ties. */
    const val MIN_VOTES = 20

    /** The documented prior is worth this many votes when a baseline exists. */
    const val PRIOR_VOTES = 25

    /** With no baseline, this many votes are required. */
    const val NO_BASELINE_VOTES = 50

    /**
     * Providers whose rating scale and vote semantics the P0 capability
     * matrix verified (a documented prior exists). UNKNOWN providers get the
     * stricter no-baseline bar — never the lenient one.
     */
    val BASELINE_PROVIDERS = setOf(
        BookSource.LITRES.name,
        BookSource.AKNINGA.name,
        BookSource.KNIGAVUHE.name,
        BookSource.ABS_SERVER.name,
        BookSource.LIBRO_FM.name,
        ExternalProviderId.AUDIBLE.name,
    )

    fun hasBaseline(providerId: String): Boolean = providerId in BASELINE_PROVIDERS

    /**
     * Whether [rating] can influence ranking: a known score scale (implicit —
     * the model carries the scale) and enough eligible votes for the scope's
     * baseline situation. A missing vote count can never influence.
     */
    fun canInfluence(rating: AttributedRating, hasBaseline: Boolean): Boolean {
        val votes = rating.voteCount ?: return false
        return votes >= if (hasBaseline) MIN_VOTES else NO_BASELINE_VOTES
    }

    /**
     * The effective vote weight for comparisons: raw votes, or the documented
     * prior for a rating eligible under its baseline.
     */
    fun comparisonWeight(rating: AttributedRating, hasBaseline: Boolean): Int {
        val votes = rating.voteCount ?: return 0
        return when {
            votes >= if (hasBaseline) MIN_VOTES else NO_BASELINE_VOTES -> votes
            hasBaseline && votes >= MIN_VOTES -> PRIOR_VOTES
            else -> 0
        }
    }
}
