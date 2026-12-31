// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class ProfileAccess { INHERIT, ACCESSIBLE_ONLY, INCLUDE_EXTERNAL }

@Serializable
enum class ProfileKind { BALANCED, BESTSELLERS, HIDDEN_GEMS, MY_LIBRARY, FREE, FAVOURITES, NEW_RELEASES, SURPRISE, TOP_RATED }

@Serializable
data class ProfileWeights(
    val taste: Int = 25,
    val similarity: Int = 20,
    val authors: Int = 10,
    val popularity: Int = 10,
    val quality: Int = 15,
    val availability: Int = 15,
    val recency: Int = 5,
) {
    fun values() = listOf(taste, similarity, authors, popularity, quality, availability, recency)

    fun replace(index: Int, value: Int): ProfileWeights {
        val replaced = values().toMutableList().apply { this[index] = value.coerceIn(0, 100) }
        return fromValues(replaced)
    }

    companion object {
        val BALANCED = ProfileWeights()
        val QUALITY_FIRST = ProfileWeights(15, 15, 10, 5, 35, 15, 5)
        val AVAILABILITY_FIRST = ProfileWeights(15, 10, 10, 5, 10, 45, 5)

        private fun fromValues(weights: List<Int>) = ProfileWeights(
            weights[0], weights[1], weights[2], weights[3], weights[4], weights[5], weights[6],
        )
    }
}

@Serializable
data class DiscoveryProfile(
    val id: String,
    /** Built-in labels are localized at render time until the listener renames the profile. */
    val name: String = "",
    val kind: ProfileKind = ProfileKind.BALANCED,
    val languages: List<String> = emptyList(),
    val access: ProfileAccess = ProfileAccess.INHERIT,
    val maxMinutes: Int? = null,
    val weights: ProfileWeights = ProfileWeights.BALANCED,
    val exploration: Int = 0,
    val catalogueFilters: RecordingConstraints = RecordingConstraints(),
    val titleFilter: String = "",
    val additionalTitleFilters: List<String> = emptyList(),
    val sortByTitle: Boolean = false,
    val ratingProviders: Set<ExternalProviderId> = ExternalProviderId.entries.toSet(),
    val includeCatalogueRatings: Boolean = true,
) {
    fun allowsExternal(global: Boolean) = access == ProfileAccess.INCLUDE_EXTERNAL ||
        (access == ProfileAccess.INHERIT && global)

    fun matchesTitle(title: String, author: String?, narrator: String?): Boolean {
        val labels = listOfNotNull(title, author, narrator)
        return (listOf(titleFilter) + additionalTitleFilters).all { term ->
            term.isBlank() || labels.any { it.contains(term, ignoreCase = true) }
        }
    }
}

@Serializable
data class DiscoveryProfiles(
    val profiles: List<DiscoveryProfile> = defaults(),
    val pinnedIds: List<String> = emptyList(),
    val activeId: String = ProfileKind.BALANCED.defaultId,
    val topRatedRemoved: Boolean = false,
) {
    fun edited(profile: DiscoveryProfile, pin: Boolean): DiscoveryProfiles {
        val index = profiles.indexOfFirst { it.id == profile.id }
        val updated = profiles.toMutableList()
        if (index < 0) updated.add(profile) else updated[index] = profile
        val pins = when {
            !pin -> pinnedIds - profile.id
            profile.id in pinnedIds -> pinnedIds
            else -> pinnedIds + profile.id
        }
        return copy(profiles = updated, pinnedIds = pins)
    }

    fun removed(id: String): DiscoveryProfiles {
        val remaining = profiles.filterNot { it.id == id }
        if (remaining.isEmpty()) return this
        return copy(profiles = remaining, pinnedIds = pinnedIds - id,
            topRatedRemoved = topRatedRemoved || id == ProfileKind.TOP_RATED.defaultId,
            activeId = if (id == activeId) remaining.first().id else activeId)
    }

    fun reordered(id: String, offset: Int): DiscoveryProfiles {
        val from = pinnedIds.indexOf(id)
        val to = from + offset
        if (from < 0 || to !in pinnedIds.indices) return this
        return copy(pinnedIds = pinnedIds.toMutableList().apply { add(to, removeAt(from)) })
    }

    companion object {
        // Only used when there is no stored profile configuration. An explicit
        // empty pin list is a user choice and must survive restart and backup.
        fun initial() = DiscoveryProfiles(pinnedIds = listOf(ProfileKind.BALANCED.defaultId, ProfileKind.TOP_RATED.defaultId))

        fun defaults() = ProfileKind.entries.map { kind ->
            DiscoveryProfile(
                id = kind.defaultId, kind = kind,
                access = if (kind == ProfileKind.TOP_RATED) ProfileAccess.INCLUDE_EXTERNAL else ProfileAccess.INHERIT,
                weights = when (kind) {
                    ProfileKind.HIDDEN_GEMS -> ProfileWeights(20, 20, 10, 0, 35, 10, 5)
                    ProfileKind.MY_LIBRARY, ProfileKind.FREE -> ProfileWeights.AVAILABILITY_FIRST
                    ProfileKind.FAVOURITES -> ProfileWeights(25, 35, 25, 0, 5, 10, 0)
                    ProfileKind.NEW_RELEASES -> ProfileWeights(15, 10, 10, 5, 10, 15, 35)
                    else -> ProfileWeights.BALANCED
                },
                exploration = if (kind == ProfileKind.SURPRISE) 60 else 0,
            )
        }
    }
}

private val ProfileKind.defaultId get() = "default-${name.lowercase(java.util.Locale.ROOT)}"
