package org.readaloud.app.data.updates

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import org.readaloud.app.data.local.prefs.KEY_UPDATE_BASELINE
import org.readaloud.app.data.local.prefs.dataWithIoFallback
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
import org.readaloud.app.util.catching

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
    private val discoveryRepository: org.readaloud.app.domain.repository.DiscoveryRepository,
    private val trackedWorkRepository: org.readaloud.app.domain.repository.TrackedWorkRepository,
    @UpdatesDataStore private val updatePrefs: DataStore<Preferences>,
) {

    /** Returns the number of newly created events. */
    suspend fun scan(): Int {
        val follows = followRepository.observeFollows().first()
        val tracked = trackedWorkRepository.observeAll().first()
        if (follows.isEmpty() && tracked.isEmpty()) return 0

        val now = System.currentTimeMillis()
        // M31: a failed store read degrades to defaults instead of crashing the scan.
        val baseline = updatePrefs.dataWithIoFallback().first()[KEY_UPDATE_BASELINE]

        if (baseline == null) {
            // First catalogue scan: flood suppression. Record the baseline and
            // emit nothing; the feed starts from what arrives next.
            updatePrefs.edit { it[KEY_UPDATE_BASELINE] = now }
            return 0
        }

        var created = 0
        if (follows.isNotEmpty()) {
            val books = mutableListOf<Book>()
            for (source in enabledSources()) {
                // Review remediation F5.0: a failed source page throws; the
                // scan skips the source and continues with the rest. The page
                // itself carries the books (SourcePage).
                catching { books += bookRepository.getNewReleases(source, page = 0).books }
            }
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
        }
        created += recheckTrackedWorks(now)
        updatePrefs.edit { it[KEY_UPDATE_BASELINE] = now }
        return created
    }

    /**
     * Bounded availability recheck for tracked works (unified catalogue design
     * 5.4): at most [MAX_TRACKED_RECHECK_PER_SCAN] works per run, opportunistic
     * rather than a promise. A found recording emits ONE deduplicated event per
     * (work, recording) - the deterministic id makes a rescan a no-op and never
     * floods the feed with history. A failed check is incompleteness, never
     * unavailability. Recording progress never transfers to a tracked work:
     * the event points at the new recording, nothing is copied onto it.
     */
    private suspend fun recheckTrackedWorks(now: Long): Int {
        val works = trackedWorkRepository.observeAll().first()
            .take(MAX_TRACKED_RECHECK_PER_SCAN)
        var created = 0
        for (work in works) {
            val results = catching {
                discoveryRepository.search(
                    org.readaloud.app.domain.model.DiscoveryQuery(text = work.title),
                )
            }.getOrNull() ?: continue // failed check: skip, never "unavailable"
            for (book in results.books) {
                if (normalizeTitle(book.title) != normalizeTitle(work.title)) continue
                val event = UpdateEvent(
                    id = "AVAIL:${work.workKey}:${book.source.name}:${book.id}",
                    bookSource = book.source,
                    bookId = book.id,
                    title = book.title,
                    author = book.author,
                    reasonType = FollowEntityType.AVAILABILITY_FOUND,
                    reasonLabel = work.title,
                    createdAt = now,
                    seen = false,
                    dismissed = false,
                )
                if (updateRepository.recordIfAbsent(event)) created++
            }
            trackedWorkRepository.recordCheck(work.workKey, now)
        }
        return created
    }

    private fun normalizeTitle(title: String): String =
        title.lowercase().trim().replace(Regex("\\s+"), " ")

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

    private companion object {
        /** Bounded per scan: rechecks are opportunistic, not exhaustive. */
        const val MAX_TRACKED_RECHECK_PER_SCAN = 10
    }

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