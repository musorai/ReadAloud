// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import org.readaloud.app.domain.model.DiscoveryProfile
import org.readaloud.app.domain.model.DiscoveryProfiles
import org.readaloud.app.util.catching

/** Explicit allowlist. Device permissions, provider configuration and secrets cannot enter a snapshot. */
class PortablePreferences @Inject constructor(private val data: DataStore<Preferences>) {
    suspend fun values(): Map<String, JsonElement> {
        val preferences = data.dataWithIoFallback().first()
        val profileData = profiles(preferences)
        return buildMap {
            profileData.profiles.forEach { put("profile|${it.id}", Json.encodeToJsonElement(it)) }
            put("layout|pins", Json.encodeToJsonElement(profileData.pinnedIds))
            put("layout|profiles", Json.encodeToJsonElement(profileData.profiles.map { it.id }))
            put("layout|active", JsonPrimitive(profileData.activeId))
            ratings(preferences).forEach { (key, value) -> put("rating|$key", JsonPrimitive(value)) }
            for (name in FIELDS) preferences[stringPreferencesKey(name)]?.let { put("pref|$name", JsonPrimitive(it)) }
            preferences[INTEREST_SETUP]?.let { put("pref|${INTEREST_SETUP.name}", JsonPrimitive(it)) }
        }
    }

    fun handles(key: String): Boolean {
        val kind = key.substringBefore('|')
        val id = key.substringAfter('|', "")
        return when (kind) {
            "profile", "rating" -> id.isNotBlank()
            "layout" -> id in setOf("pins", "active", "profiles")
            "pref" -> id in FIELDS || id == INTEREST_SETUP.name
            else -> false
        }
    }

    fun validate(patch: Map<String, JsonElement?>) {
        patch.forEach { (key, value) ->
            require(handles(key))
            if (value == null) return@forEach
            when (key.substringBefore('|')) {
                "profile" -> {
                    val profile = Json.decodeFromJsonElement<DiscoveryProfile>(value)
                    require(profile.id == key.substringAfter('|') && profile.name.length <= 48)
                    require(profile.languages.size <= 20 && profile.exploration in 0..100 && profile.titleFilter.length <= 300)
                    require(profile.additionalTitleFilters.all { it.length <= 300 })
                    require(profile.weights.values().all { it in 0..100 })
                    require(profile.maxMinutes == null || profile.maxMinutes in 1..100_000)
                }
                "rating" -> require(Json.decodeFromJsonElement<Int>(value) in 1..5)
                "layout" -> if (key == "layout|active") Json.decodeFromJsonElement<String>(value)
                else require(Json.decodeFromJsonElement<List<String>>(value).size <= 100)
                "pref" -> if (key.substringAfter('|') == INTEREST_SETUP.name) Json.decodeFromJsonElement<Boolean>(value)
                else require(Json.decodeFromJsonElement<String>(value).length <= 160_000)
            }
        }
    }

    suspend fun apply(patch: Map<String, JsonElement?>) {
        validate(patch)
        data.edit { prefs ->
            val current = profiles(prefs)
            val changed = current.profiles.associateBy { it.id }.toMutableMap()
            val stars = ratings(prefs).toMutableMap()
            var pins = current.pinnedIds
            var order = current.profiles.map { it.id }
            var active = current.activeId
            patch.forEach { (key, value) ->
                val id = key.substringAfter('|')
                when (key.substringBefore('|')) {
                    "profile" -> if (value == null) changed.remove(id) else changed[id] = Json.decodeFromJsonElement(value)
                    "rating" -> if (value == null) stars.remove(id) else stars[id] = Json.decodeFromJsonElement(value)
                    "layout" -> when (id) {
                        "pins" -> pins = value?.let { Json.decodeFromJsonElement(it) } ?: emptyList()
                        "profiles" -> order = value?.let { Json.decodeFromJsonElement(it) } ?: emptyList()
                        "active" -> active = value?.let { Json.decodeFromJsonElement(it) } ?: current.activeId
                    }
                    "pref" -> if (id == INTEREST_SETUP.name) {
                        if (value == null) prefs.remove(INTEREST_SETUP)
                        else prefs[INTEREST_SETUP] = Json.decodeFromJsonElement(value)
                    } else {
                        val field = stringPreferencesKey(id)
                        if (value == null) prefs.remove(field)
                        else prefs[field] = Json.decodeFromJsonElement(value)
                    }
                }
            }
            val items = (order + changed.keys).distinct().mapNotNull(changed::get)
                .ifEmpty { DiscoveryProfiles.defaults() }
            val validIds = items.mapTo(hashSetOf(), DiscoveryProfile::id)
            prefs[PROFILES] = Json.encodeToString(DiscoveryProfiles(
                profiles = items, pinnedIds = pins.distinct().filter { it in validIds },
                activeId = active.takeIf { it in validIds } ?: items.first().id,
            ))
            prefs[RATINGS] = Json.encodeToString(stars)
        }
    }

    private fun profiles(prefs: Preferences) = prefs[PROFILES]?.let {
        catching { Json.decodeFromString<DiscoveryProfiles>(it) }.getOrNull()
    } ?: DiscoveryProfiles.initial()

    private fun ratings(prefs: Preferences) = prefs[RATINGS]?.let {
        catching { Json.decodeFromString<Map<String, Int>>(it) }.getOrNull()
    }.orEmpty()

    private companion object {
        val PROFILES = stringPreferencesKey("discovery_profiles")
        val RATINGS = stringPreferencesKey("private_discovery_ratings")
        val INTEREST_SETUP = booleanPreferencesKey("discovery_interest_setup_done")
        val FIELDS = setOf(
            "preferred_languages", "shelf_order", "hidden_shelves", "skipped_series",
            "discovery_interest_genre_ids", "discovery_favourites", "dismissed_recommendations", "discovery_more_like_this",
        )
    }
}
