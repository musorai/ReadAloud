// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.discovery

data class LandingModuleSpec(val key: String, val portraitRail: Boolean)

val LANDING_MODULE_SPECS: List<LandingModuleSpec> = listOf(
    LandingModuleSpec("browse_by", false),
    LandingModuleSpec("genre_spotlight", true),
    LandingModuleSpec("intent_tiles", false),
    LandingModuleSpec("source_shelf", true),
    LandingModuleSpec("collections_mosaics", false),
    LandingModuleSpec("series_starters", true),
    LandingModuleSpec("charts_glance", false),
    LandingModuleSpec("people_spotlights", false),
    LandingModuleSpec("new_releases", true),
    LandingModuleSpec("follow_updates", false),
)

data class ModuleVisibility(
    val fullModulesEnabled: Boolean,
    val zeroSourcesEnabled: Boolean,
    val showGenre: Boolean,
    val showSeries: Boolean,
    val showPeople: Boolean,
    val showNewReleases: Boolean,
    val showFollows: Boolean,
)

val PORTRAIT_RAIL_MODULE_KEYS: Set<String> =
    LANDING_MODULE_SPECS.filter { it.portraitRail }.map { it.key }.toSet()

private val PHASE_B_ONLY_KEYS = setOf(
    "genre_spotlight",
    "series_starters",
    "people_spotlights",
    "follow_updates",
)

fun visibleLandingModuleKeys(v: ModuleVisibility): List<String> =
    LANDING_MODULE_SPECS.filter { s ->
        if (!v.fullModulesEnabled && s.key in PHASE_B_ONLY_KEYS) return@filter false
        when (s.key) {
            "browse_by" -> true
            "intent_tiles", "source_shelf", "collections_mosaics", "charts_glance" ->
                !v.zeroSourcesEnabled
            "new_releases" -> !v.zeroSourcesEnabled && v.showNewReleases
            "genre_spotlight" -> !v.zeroSourcesEnabled && v.showGenre
            "series_starters" -> !v.zeroSourcesEnabled && v.showSeries
            "people_spotlights" -> !v.zeroSourcesEnabled && v.showPeople
            "follow_updates" -> v.showFollows
            else -> false
        }
    }.map { it.key }
