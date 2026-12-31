// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.applebooks.dto

import kotlinx.serialization.Serializable

/**
 * Apple Books (iTunes Search API) audiobook DTOs, decoded from the live shape
 * pinned 2026-12-13 (`media=audiobook`, US and GB storefronts; capability
 * matrix APPLE BOOKS rows). The API publishes no ratings and no narrator on
 * search cards — those stay null here, never invented.
 */
@Serializable
data class AppleSearchResponseDto(
    val resultCount: Int = 0,
    val results: List<AppleAudiobookDto> = emptyList(),
)

@Serializable
data class AppleAudiobookDto(
    val collectionId: Long,
    val collectionName: String? = null,
    val artistName: String? = null,
    val collectionViewUrl: String? = null,
    val artworkUrl100: String? = null,
    @kotlinx.serialization.SerialName("collectionPrice")
    val collectionPrice: Double? = null,
    val currency: String? = null,
    val releaseDate: String? = null,
    val primaryGenreName: String? = null,
    val previewUrl: String? = null,
    val description: String? = null,
    val country: String? = null,
)
