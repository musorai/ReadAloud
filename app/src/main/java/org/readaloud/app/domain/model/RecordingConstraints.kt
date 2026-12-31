// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Matches the network Json policy for version-tolerant persisted payloads. */
internal val persistedJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    isLenient = true
}

/** Edition filters from a displayed Discover result. Contains no search text or account data. */
@Serializable
data class RecordingConstraints(
    val sources: List<BookSource> = emptyList(),
    val languages: List<String> = emptyList(),
    val narration: NarrationType? = null,
    val duration: DurationFacet = DurationFacet.ANY,
    val listening: ListeningFacet = ListeningFacet.ANY,
    private val decodingFailed: Boolean = false,
) {
    fun matches(book: Book): Boolean =
        !decodingFailed && (sources.isEmpty() || book.source in sources) &&
            DiscoveryFilters.matchesLanguage(book.language, languages) &&
            (narration != NarrationType.HUMAN || book.narrationType != NarrationType.SYNTHETIC) &&
            duration.matches(book.durationMs)

    fun encode(): String = persistedJson.encodeToString(serializer(), this)

    companion object {
        fun from(query: DiscoveryQuery): RecordingConstraints = RecordingConstraints(
            sources = query.sources,
            languages = if (query.languagesAll) emptyList() else query.languages,
            narration = query.narration,
            duration = query.duration,
            listening = query.listening,
        )

        fun decode(value: String?, prior: RecordingConstraints? = null): RecordingConstraints =
            if (value.isNullOrBlank()) {
                prior ?: RecordingConstraints()
            } else {
                runCatching { persistedJson.decodeFromString(serializer(), value) }
                    .getOrElse { prior ?: RecordingConstraints(decodingFailed = true) }
            }
    }
}
