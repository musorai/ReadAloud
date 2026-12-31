// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import org.readaloud.app.domain.model.DiscoveryProfiles
import org.readaloud.app.util.catching

@Singleton
class DiscoveryProfileStore @Inject constructor(private val data: DataStore<Preferences>) {
    val likes = data.dataWithIoFallback().map { decodeLikes(it[LIKES]) }.distinctUntilChanged()

    suspend fun setLike(key: String, favourite: org.readaloud.app.domain.model.DiscoveryFavourite?) {
        data.edit { prefs ->
            val current = decodeLikes(prefs[LIKES])
            prefs[LIKES] = Json.encodeToString(if (favourite == null) current - key else current + (key to favourite))
        }
    }

    private fun decodeLikes(value: String?) = value?.let {
        catching { Json.decodeFromString<Map<String, org.readaloud.app.domain.model.DiscoveryFavourite>>(it) }.getOrNull()
    }.orEmpty()

    val profiles = data.dataWithIoFallback().map { decodeProfiles(it[PROFILES]) }.distinctUntilChanged()
    val ratings = data.dataWithIoFallback().map { decodeRatings(it[RATINGS]) }.distinctUntilChanged()
    val chartsEnabled = data.dataWithIoFallback().map { it[CHARTS] ?: true }.distinctUntilChanged()

    suspend fun editProfiles(update: (DiscoveryProfiles) -> DiscoveryProfiles) {
        data.edit { prefs ->
            val next = update(decodeProfiles(prefs[PROFILES]))
            if (next.profiles.isNotEmpty()) prefs[PROFILES] = Json.encodeToString(next)
        }
    }

    suspend fun setRating(key: String, stars: Int?) {
        require(key.isNotBlank() && (stars == null || stars in 1..5))
        data.edit { prefs ->
            val previous = decodeRatings(prefs[RATINGS])
            prefs[RATINGS] = Json.encodeToString(if (stars == null) previous - key else previous + (key to stars))
        }
    }

    suspend fun setChartsEnabled(enabled: Boolean) {
        data.edit { it[CHARTS] = enabled }
    }

    private fun decodeProfiles(value: String?) = value?.let {
        catching { Json.decodeFromString<DiscoveryProfiles>(it) }.getOrNull()
    }?.takeIf { it.profiles.isNotEmpty() }?.let { saved ->
        // Upgrade customized lists without changing the listener's pins, active profile or deletions.
        val top = DiscoveryProfiles.defaults().first { it.kind == org.readaloud.app.domain.model.ProfileKind.TOP_RATED }
        if (saved.topRatedRemoved || saved.profiles.size >= 50 || saved.profiles.any { it.id == top.id }) saved
        else saved.copy(profiles = saved.profiles + top)
    } ?: DiscoveryProfiles.initial()

    private fun decodeRatings(value: String?) = value?.let {
        catching { Json.decodeFromString<Map<String, Int>>(it) }.getOrNull()
    }.orEmpty()

    private companion object {
        val LIKES = stringPreferencesKey("discovery_more_like_this")
        val PROFILES = stringPreferencesKey("discovery_profiles")
        val RATINGS = stringPreferencesKey("private_discovery_ratings")
        val CHARTS = booleanPreferencesKey("discovery_audible_charts_enabled")
    }
}
