// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.yandex.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames

/**
 * DTOs for the Yandex Books (ex-Bookmate) API - Yandex provider design 5-6.
 *
 * Shapes are pinned by the Y0 fixtures (`app/src/test/fixtures/yandex/`);
 * unknown fields are ignored by kotlinx.serialization so catalogue drift
 * degrades gracefully (design 13). Observed payload quirks encoded here:
 * - Metadata is wrapped: `{"audiobook": {...}}`; playlists: `{"book": {...},
 *   "tracks": [...]}`.
 * - `duration.preview` is NOT the playable-length oracle for `available`
 *   tracks (Y0 served-duration verdict): `available` serves full,
 *   `partial-available` serves ~preview + one HLS segment, `unavailable`
 *   serves nothing. The tier computation lives in the repository, keyed on
 *   [YandexTrack.availability].
 */
@Serializable
data class YandexAudiobookResponse(
    val audiobook: YandexAudiobook? = null,
)

@Serializable
data class YandexAudiobook(
    val uuid: String,
    @SerialName("init_uuid") val initUuid: String? = null,
    val title: String? = null,
    val annotation: String? = null,
    @SerialName("editor_annotation") val editorAnnotation: String? = null,
    @SerialName("publication_date") val publicationDate: Long? = null,
    val language: String? = null,
    val duration: Long? = null,
    @SerialName("can_be_listened") val canBeListened: Boolean? = null,
    @SerialName("listeners_count") val listenersCount: Long? = null,
    @SerialName("impressions_count") val impressionsCount: Long? = null,
    @SerialName("share_link") val shareLink: String? = null,
    @SerialName("subscription_level") val subscriptionLevel: String? = null,
    val cover: YandexCover? = null,
    val authors: List<YandexPerson> = emptyList(),
    val narrators: List<YandexPerson> = emptyList(),
    val topics: List<YandexTopic> = emptyList(),
    @SerialName("series_list") val seriesList: List<YandexSeries> = emptyList(),
)

@Serializable
data class YandexCover(
    val large: String? = null,
    val small: String? = null,
)

@Serializable
data class YandexPerson(
    val uuid: String? = null,
    val name: String? = null,
)

@Serializable
data class YandexTopic(
    val uuid: String? = null,
    val slug: String? = null,
    val title: String? = null,
)

@Serializable
data class YandexSeries(
    val uuid: String? = null,
    val title: String? = null,
    val position: Int? = null,
    @SerialName("position_label") val positionLabel: String? = null,
)

@Serializable
data class YandexPlaylistResponse(
    val book: YandexPlaylistBook? = null,
    val tracks: List<YandexTrack> = emptyList(),
)

@Serializable
data class YandexPlaylistBook(
    val duration: YandexDurationSeconds? = null,
    val preview: YandexPreview? = null,
)

@Serializable
data class YandexPreview(
    val enabled: Boolean? = null,
    val duration: Long? = null,
)

@Serializable
data class YandexDurationSeconds(
    val seconds: Long? = null,
)

@Serializable
data class YandexTrack(
    val uuid: String? = null,
    val number: Int? = null,
    val availability: String? = null,
    val duration: YandexTrackDuration? = null,
    val url: YandexTrackUrls? = null,
    val offline: YandexOfflineUrls? = null,
)

@Serializable
data class YandexTrackDuration(
    val seconds: Long? = null,
    val offset: Long? = null,
    val preview: Long? = null,
)

@Serializable
data class YandexTrackUrls(
    val m3u8: String? = null,
)

/**
 * The `offline` block carries bitrate-specific URLs. The `.m3u8` suffix
 * transforms to `.m4a` for the progressive file (Y0 verified: Range/206,
 * real AAC); `min_bit_rate` is the documented fallback when `max_bit_rate`
 * is absent. Only the `available`/`partial-available` tracks carry usable
 * URLs at all.
 */
@Serializable
data class YandexOfflineUrls(
    @SerialName("min_bit_rate") val minBitRate: YandexOfflineVariant? = null,
    @SerialName("max_bit_rate") val maxBitRate: YandexOfflineVariant? = null,
)

@Serializable
data class YandexOfflineVariant(
    @SerialName("bytes_size") val bytesSize: Long? = null,
    val url: String? = null,
    @SerialName("master_url") val masterUrl: String? = null,
)

// --- GraphQL search (persisted whitelisted query, design 5) ---

@Serializable
data class YandexGraphQlRequest(
    val operationName: String,
    val variables: YandexSearchVariables,
    val query: String,
)

@Serializable
data class YandexSearchVariables(
    val query: YandexSearchInput,
)

@Serializable
data class YandexSearchInput(
    val cursor: String,
    val noMisspell: Boolean = false,
    val query: String,
    val types: List<String> = listOf("AUDIOBOOK"),
)

@Serializable
data class YandexGraphQlResponse(
    val data: YandexGraphQlData? = null,
    val errors: List<YandexGraphQlError> = emptyList(),
)

@Serializable
data class YandexGraphQlError(
    val message: String? = null,
)

@Serializable
data class YandexGraphQlData(
    val search: YandexSearchResult? = null,
)

@Serializable
data class YandexSearchResult(
    val cursor: String? = null,
    val page: List<YandexSearchItem> = emptyList(),
)

@Serializable
data class YandexSearchItem(
    @SerialName("__typename") val typeName: String? = null,
    val book: YandexSnippetBook? = null,
    val narrators: List<YandexPerson> = emptyList(),
    @JsonNames("listenersCount") val listenersCount: Long? = null,
)

/**
 * The AudioBook snippet's `book` object (YandexSearchItem.book). Only the
 * fields the persisted query selects are decoded; the snippet carries NO
 * playability signal (Y0.10: Branch B) and no duration - duration arrives
 * with details.
 */
@Serializable
data class YandexSnippetBook(
    val uuid: String? = null,
    val name: String? = null,
    val annotation: String? = null,
    val cover: YandexCover? = null,
    val authors: List<YandexPerson> = emptyList(),
    val topics: List<YandexTopic> = emptyList(),
)
