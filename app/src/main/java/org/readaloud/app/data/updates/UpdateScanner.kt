package org.readaloud.app.data.updates

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import org.readaloud.app.data.local.prefs.KEY_UPDATE_BASELINE
import org.readaloud.app.di.UpdatesDataStore
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Follow
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.UpdateEvent
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.FollowRepository
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.domain.repository.UpdateRepository

/**
 * Scans the enabled sources for new items matching the listener's follows and
 * records consolidated update events (plan Task 15.3). Rules, stated plainly:
 *
 * - Every reason is a real follow, matched provider-scoped (source + name);
 *   nothing is inferred from title/author across sources.
 * - The FIRST scan ever never floods the feed: it only records the baseline
 *   timestamp. Later scans emit events only for books added after it.
 * - Events are idempotent: the deterministic id makes a rescan a no-op, and
 *   seen/dismissed state is never reset.
 * - A source that fails is skipped; the scan continues with the rest. A
 *   disconnected private source is fetched through its own client only.
 */
@Singleton
class UpdateScanner @Inject constructor(
    private val bookRepository: BookRepository,
    private val followRepository: FollowRepository,
    private val updateRepository: UpdateRepository,
    private val settingsRepository: SettingsRepository,
    @UpdatesDataStore private val updatePrefs: DataStore<Preferences>,
) {

    /** Returns the number of newly created events. */
    suspend fun scan(): Int {
        val follows = followRepository.observeFollows().first()
        if (follows.isEmpty()) return 0

        val now = System.currentTimeMillis()
        val baseline = updatePrefs.data.first()[KEY_UPDATE_BASELINE]

        val books = mutableListOf<Book>()
        for (source in enabledSources()) {
            runCatching { books += bookRepository.getNewReleases(source, page = 0) }
        }

        if (baseline == null) {
            // First catalogue scan: flood suppression. Record the baseline and
            // emit nothing; the feed starts from what arrives next.
            updatePrefs.edit { it[KEY_UPDATE_BASELINE] = now }
            return 0
        }

        var created = 0
        for (book in books) {
            val match = matchReason(book, follows) ?: continue
            val addedAt = book.addedAt
            if (addedAt != null && addedAt < baseline) continue
            val event = UpdateEvent(
                id = "${book.source.name}:${book.id}:${match.type.name}",
                bookSource = book.source,
                bookId = book.id,
                title = book.title,
                author = book.author,
                reasonType = match.type,
                reasonLabel = match.label,
                createdAt = now,
                seen = false,
                dismissed = false,
            )
            if (updateRepository.recordIfAbsent(event)) created++
        }
        updatePrefs.edit { it[KEY_UPDATE_BASELINE] = now }
        return created
    }

    /**
     * Scan scope follows the user's source enablement (unified catalogue
     * design 3): an empty list means all eligible sources, a disabled source
     * is never scanned. The server is only ever reached through its own
     * client and only when it is configured and enabled.
     */
    private suspend fun enabledSources(): List<BookSource> =
        org.readaloud.app.domain.model.DiscoveryScope.enabledSources(
            settingsRepository.settings.first(),
        )

    private data class Match(val type: FollowEntityType, val label: String)

    private fun matchReason(book: Book, follows: List<Follow>): Match? {
        follows.firstOrNull {
            it.type == FollowEntityType.AUTHOR && it.source == book.source &&
                it.displayName == book.author && book.author.isNotBlank()
        }?.let { return Match(FollowEntityType.AUTHOR, it.displayName) }

        book.narrator?.let { narrator ->
            follows.firstOrNull {
                it.type == FollowEntityType.NARRATOR && it.source == book.source &&
                    it.displayName == narrator && narrator.isNotBlank()
            }?.let { return Match(FollowEntityType.NARRATOR, it.displayName) }
        }

        book.genres.firstOrNull { genre ->
            follows.any {
                it.type == FollowEntityType.GENRE && it.source == book.source &&
                    it.displayName == genre
            }
        }?.let { return Match(FollowEntityType.GENRE, it) }

        book.seriesName?.let { seriesName ->
            follows.firstOrNull {
                it.type == FollowEntityType.SERIES && it.source == book.source &&
                    it.displayName == seriesName && seriesName.isNotBlank()
            }?.let { return Match(FollowEntityType.SERIES, it.displayName) }
        }
        return null
    }
}