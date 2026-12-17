package org.readaloud.app.domain.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** Edition filters from a displayed Discover result. Contains no search text or account data. */
@Serializable
data class RecordingConstraints(
    val sources: List<BookSource> = emptyList(),
    val languages: List<String> = emptyList(),
    val narration: NarrationType? = null,
    val duration: DurationFacet = DurationFacet.ANY,
    val listening: ListeningFacet = ListeningFacet.ANY,
) {
    fun matches(book: Book): Boolean =
        (sources.isEmpty() || book.source in sources) &&
            DiscoveryFilters.matchesLanguage(book.language, languages) &&
            (narration != NarrationType.HUMAN || book.narrationType != NarrationType.SYNTHETIC) &&
            duration.matches(book.durationMs)

    fun encode(): String = Json.encodeToString(serializer(), this)

    companion object {
        fun from(query: DiscoveryQuery): RecordingConstraints = RecordingConstraints(
            sources = query.sources,
            languages = if (query.languagesAll) emptyList() else query.languages,
            narration = query.narration,
            duration = query.duration,
            listening = query.listening,
        )

        fun decode(value: String?): RecordingConstraints = try {
            if (value.isNullOrBlank()) RecordingConstraints() else Json.decodeFromString(serializer(), value)
        } catch (_: SerializationException) {
            RecordingConstraints()
        }
    }
}
