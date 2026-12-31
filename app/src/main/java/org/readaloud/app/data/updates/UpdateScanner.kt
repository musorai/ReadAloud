// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.updates

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import org.readaloud.app.data.local.db.dao.ScanSeenDao
import org.readaloud.app.data.local.db.entity.ScanSeenEntity
import org.readaloud.app.data.local.prefs.KEY_BASELINES_SEEDED
import org.readaloud.app.data.local.prefs.KEY_UPDATE_BASELINE
import org.readaloud.app.data.local.prefs.baselineKey
import org.readaloud.app.data.local.prefs.dataWithIoFallback
import org.readaloud.app.di.UpdatesDataStore
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Follow
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.UpdateEvent
import org.readaloud.app.domain.model.WorkIdentity
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.DiscoveryRepository
import org.readaloud.app.domain.repository.FollowRepository
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.domain.repository.TrackedWorkRepository
import org.readaloud.app.domain.repository.UpdateRepository
import org.readaloud.app.util.catching

/** Display text is never an alias for a different provider-scoped identity. */
internal fun matchesFollowIdentity(
    follow: Follow,
    source: BookSource,
    type: FollowEntityType,
    externalId: String,
): Boolean = follow.source == source && follow.type == type && follow.externalId == externalId

/**
 * Scans the enabled sources for new items matching the listener's follows and
 * records consolidated update events (plan Task 15.3, review remediation F8.2
 * - F8.7 and the F8 review round). Rules, stated plainly:
 *
 * - Every reason is a real follow, matched provider-scoped (source +
 *   externalId); nothing is inferred from title/author across sources.
 * - Each source carries its OWN baseline (F8.2/H23): the epoch millis of its
 *   last completed scan. The one-time upgrade seed copies the frozen global
 *   baseline into the sources enabled at the first post-upgrade scan (marked
 *   by [KEY_BASELINES_SEEDED]); every other null baseline means "never
 *   scanned" - the source's first complete scan records `now` and emits
 *   nothing, so a source enabled later never floods page-0 matches.
 * - The FIRST scan of a source (fresh install included) fetches, records the
 *   window and the baseline, and emits nothing (F8.2 review round, minor 8).
 * - A partial or cached page still emits its validated books against the
 *   UNCHANGED baseline and window (F8.2 review round): event ids dedupe, so
 *   a Knigavuhe page whose validation budget ran out, or a page served from
 *   Home's cache, is not silently starved. Only a COMPLETE page advances the
 *   baseline and records the window.
 * - Sources whose cards have no `addedAt` (F8.4/M45: LibriVox, akniga)
 *   cannot use a baseline; their unfiltered first page is recorded in
 *   `scan_seen` on a complete success, and only books absent from it are
 *   candidates - a book already seen never re-emits, not even for a follow
 *   created after that scan (dismissing an event stays the user's de-dup
 *   record; `update_events` are never pruned, D8).
 * - Day-precision sources (F8.3/H24: Knigavuhe in Europe/Moscow, Internet
 *   Archive in UTC) compare against the start of the baseline's day in their
 *   own zone, so a book added the same day the baseline was taken is still a
 *   candidate.
 * - Events are idempotent: the deterministic id makes a rescan a no-op, and
 *   seen/dismissed state is never reset.
 * - The scan returns the events it CREATED (F8.6/M42); the worker notifies
 *   only for those. The tracked-work recheck runs behind `catching`, so a
 *   late failure cannot discard the events the sources already created.
 * - A source that fails is skipped; the scan continues with the rest. A
 *   disconnected private source is fetched through its own client only.
 */
@Singleton
class UpdateScanner @Inject constructor(
    private val bookRepository: BookRepository,
    private val followRepository: FollowRepository,
    private val updateRepository: UpdateRepository,
    private val settingsRepository: SettingsRepository,
    private val discoveryRepository: DiscoveryRepository,
    private val trackedWorkRepository: TrackedWorkRepository,
    private val scanSeenDao: ScanSeenDao,
    @UpdatesDataStore private val updatePrefs: DataStore<Preferences>,
) {

    /** The events created by this scan, in source order. */
    suspend fun scan(): List<UpdateEvent> {
        val follows = followRepository.observeFollows().first()
        val tracked = trackedWorkRepository.observeAll().first()
        if (follows.isEmpty() && tracked.isEmpty()) return emptyList()

        val now = System.currentTimeMillis()
        val settings = settingsRepository.settings.first()
        val enabled = org.readaloud.app.domain.model.DiscoveryScope.enabledSources(settings)
        // F8.2 review round: the one-time upgrade seed. Copies the frozen
        // global baseline into the sources enabled NOW, once, and marks the
        // store seeded. On a fresh install there is no global value - the
        // per-source keys stay null, and each source's first complete scan
        // below writes `now` (record, emit nothing) - which is what "the
        // first scan writes now for every enabled source" amounts to after
        // the scan ran, without ever emitting page-0 history. The second
        // value says whether THIS scan was the seeding one (minor 8: then it
        // captures state and emits nothing, recheck events included).
        val (prefsSnapshot, firstEverScan) = ensurePerSourceSeeded(enabled, settings, now)
        val created = mutableListOf<UpdateEvent>()
        for (source in enabled) {
            // A private source without a complete account never falls back to
            // another account's baseline (or the legacy unscoped private key).
            val sourceBaselineKey = baselineKey(source, settings) ?: continue
            // Review remediation F5.0: a failed source page throws. A thrown
            // page is skipped; a partial or cached page still emits its
            // validated books against the UNCHANGED baseline and window
            // (F8.2 review round) - only a complete page advances anything.
            val page = catching { bookRepository.getNewReleases(source, page = 0) }
                .getOrNull()
            if (page == null) continue
            val complete = !page.partial && !page.fromCache
            // The per-source write stages (window, baseline) must not
            // discard the events EARLIER sources already created (F8.6
            // review round, minor 10 remainder): a throw here loses only
            // this source's contribution.
            created += catching {
                scanSource(source, page, follows, prefsSnapshot, sourceBaselineKey, now, complete)
            }.getOrDefault(emptyList())
        }
        // The post-source stages must not discard the events the sources
        // already created (F8.6 review round, minor 10): a failure here
        // still returns them.
        val rechecked =
            if (firstEverScan) {
                // Minor 8: the first-ever scan only captures the state -
                // windows and baselines - and emits nothing at all, recheck
                // events included. From the next scan the bounded recheck
                // runs normally.
                emptyList()
            } else {
                catching { recheckTrackedWorks(now) }.getOrDefault(emptyList())
            }
        catching { scanSeenDao.pruneOlderThan(now - SCAN_SEEN_RETENTION_MS) }
        return created + rechecked
    }

    /**
     * One source's page against its own baseline and window (F8.2-F8.4).
     * [complete] gates only the WRITES (baseline advance, window recording):
     * a partial or cached page emits against the state the last complete
     * scan left, and the event ids keep the emission idempotent.
     */
    private suspend fun scanSource(
        source: BookSource,
        page: org.readaloud.app.domain.model.SourcePage,
        follows: List<Follow>,
        prefsSnapshot: Preferences,
        sourceBaselineKey: Preferences.Key<Long>,
        now: Long,
        complete: Boolean,
    ): List<UpdateEvent> {
        val precision = addedAtPrecision(source)
        val baseline = prefsSnapshot[sourceBaselineKey]
        val events = mutableListOf<UpdateEvent>()

        when (precision) {
            AddedAtPrecision.NONE -> {
                // F8.4/M45: no addedAt to compare - the recorded window is the
                // de-dup record. An empty window means this source has never
                // completed a scan: emit nothing (no flood of page-0 history,
                // and a follow created later never backfills seen books).
                val seen = scanSeenDao.allFor(source.name).mapTo(mutableSetOf()) { it.bookId }
                if (seen.isNotEmpty()) {
                    for (book in page.books) {
                        if (book.id in seen) continue
                        val match = matchReason(book, follows) ?: continue
                        record(buildEvent(book, match, now), events)
                    }
                }
                if (complete) {
                    // The window is the UNFILTERED first page (F8.4 review
                    // round): a book today's language filter hides is still
                    // recorded as seen.
                    recordWindow(source, windowIdsOf(page), now)
                }
            }
            AddedAtPrecision.FULL, AddedAtPrecision.DAY -> {
                if (baseline == null) {
                    // First completed observation of this source: flood
                    // suppression. A DAY source's baseline lands on `now`,
                    // so a same-day rescan would otherwise present the page-0
                    // history as new (the day window starts at midnight):
                    // capture this page's ids as the first-observation
                    // marker (F8 re-check round, item a).
                    if (complete && precision == AddedAtPrecision.DAY) {
                        recordWindow(source, page.books.map { it.id }, now)
                    }
                } else {
                    // Day-precision sources compare against the START of the
                    // baseline's day in their own zone (F8.3/H24); full-
                    // precision sources use the baseline itself.
                    val windowStart = when (precision) {
                        AddedAtPrecision.DAY -> startOfDay(baseline, zoneId(source))
                        else -> baseline
                    }
                    // While this scan still runs on the baseline's day, the
                    // first observation's page-0 ids are not new (F8 re-check
                    // round, item a); on a later day the day window alone
                    // decides.
                    val seenIds = if (precision == AddedAtPrecision.DAY &&
                        startOfDay(now, zoneId(source)) == windowStart
                    ) {
                        scanSeenDao.allFor(source.name).mapTo(mutableSetOf()) { it.bookId }
                    } else {
                        emptySet()
                    }
                    for (book in page.books) {
                        val addedAt = book.addedAt
                        // A card without a parseable date cannot be proven old
                        // - it stays a candidate and the event id dedupes it.
                        if (addedAt != null && addedAt < windowStart) continue
                        if (book.id in seenIds) continue
                        val match = matchReason(book, follows) ?: continue
                        record(buildEvent(book, match, now), events)
                    }
                }
                if (complete) {
                    updatePrefs.edit { it[sourceBaselineKey] = now }
                }
            }
        }
        return events
    }

    /** The scan window of a page: its raw ids when the source filtered. */
    private fun windowIdsOf(page: org.readaloud.app.domain.model.SourcePage): List<String> =
        page.windowIds ?: page.books.map { it.id }

    /**
     * Records the scan window for a COMPLETE page (F8.4): `last_seen_at` is
     * refreshed for the ids the page still carries (the pruning key follows
     * current presence, F8.4 review round), and missing ids are inserted
     * with their first sighting - never overwriting an existing one.
     */
    private suspend fun recordWindow(source: BookSource, ids: List<String>, now: Long) {
        if (ids.isNotEmpty()) {
            scanSeenDao.touch(source.name, ids, now)
        }
        scanSeenDao.insertIfAbsent(
            ids.map { ScanSeenEntity(source.name, it, firstSeenAt = now, lastSeenAt = now) },
        )
    }

    private fun buildEvent(book: Book, match: Match, now: Long) = UpdateEvent(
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

    /**
     * Idempotent recording (plan Task 15.3): an event only counts as created
     * when the store did not have it yet - a rescan never duplicates one or
     * resets its seen/dismissed state.
     */
    private suspend fun record(event: UpdateEvent, into: MutableList<UpdateEvent>) {
        if (updateRepository.recordIfAbsent(event)) into += event
    }

    /**
     * Bounded availability recheck for tracked works (unified catalogue
     * design 5.4, review remediation F8.7): the next batch comes from
     * [TrackedWorkRepository.nextForRecheck], so successive scans rotate
     * through the tracked list. EVERY attempt writes `last_attempted_at`
     * (F8.7 review round) - a permanently failing source keeps rotating
     * instead of freezing the batch - while `last_checked_at` advances only
     * when the check was COMPLETE: a thrown search, or outcomes containing
     * FAILED, TIMED_OUT or OFFLINE, a zero-source fan-out or a partial page
     * all count as incomplete ([org.readaloud.app.domain.model.DiscoveryResults.isCompleteCheck]).
     * A found recording emits ONE deduplicated event per (work, recording);
     * matching is the shared title+author [WorkIdentity] rule (M44).
     */
    private suspend fun recheckTrackedWorks(now: Long): List<UpdateEvent> {
        val works = trackedWorkRepository.nextForRecheck(MAX_TRACKED_RECHECK_PER_SCAN)
        val created = mutableListOf<UpdateEvent>()
        for (work in works) {
            val results = catching {
                discoveryRepository.search(
                    org.readaloud.app.domain.model.DiscoveryQuery(text = work.title),
                )
            }.getOrNull()
            // The attempt happened whether or not the search came back.
            trackedWorkRepository.recordAttempt(work.workKey, now)
            // A thrown check is incompleteness: skip, never "unavailable".
            if (results == null) continue
            for (book in results.books) {
                if (!WorkIdentity.matches(work.title, work.author, book.title, book.author)) {
                    continue
                }
                record(
                    UpdateEvent(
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
                    ),
                    created,
                )
            }
            if (results.isCompleteCheck()) {
                trackedWorkRepository.recordCheck(work.workKey, now)
            }
        }
        return created
    }

    /**
     * The one-time upgrade seed (F8.2 review round): on the first scan after
     * the F8 upgrade the frozen global baseline is copied into the sources
     * enabled at that moment (never overwriting an existing per-source key),
     * and the store is marked seeded. From then on a null per-source
     * baseline means "never scanned": the source's first complete scan
     * records `now` and emits nothing.
     */
    private suspend fun ensurePerSourceSeeded(
        enabled: List<BookSource>,
        settings: org.readaloud.app.domain.model.AppSettings,
        now: Long,
    ): Pair<Preferences, Boolean> {
        val current = updatePrefs.dataWithIoFallback().first()
        if (current[KEY_BASELINES_SEEDED] == true) return Pair(current, false)
        val globalSeed = current[KEY_UPDATE_BASELINE]
        updatePrefs.edit { prefs ->
            if (globalSeed != null) {
                for (source in enabled) {
                    baselineKey(source, settings)?.let { key ->
                        if (prefs[key] == null) prefs[key] = globalSeed
                    }
                }
            }
            prefs[KEY_BASELINES_SEEDED] = true
        }
        return Pair(updatePrefs.dataWithIoFallback().first(), true)
    }

    /**
     * Per-source `addedAt` precision (F8.3/H24). Knigavuhe prints dates
     * without a time (parsed at midnight Europe/Moscow, see
     * `KnigavuheScraper.parseRussianDate`); Internet Archive maps date-only
     * stamps to midnight UTC. ABS server cards carry full timestamps;
     * LibriVox and akniga expose no addition date at all (F8.4).
     */
    private enum class AddedAtPrecision { NONE, DAY, FULL }

    private fun addedAtPrecision(source: BookSource): AddedAtPrecision = when (source) {
        BookSource.LIBRIVOX, BookSource.AKNINGA -> AddedAtPrecision.NONE
        BookSource.KNIGAVUHE, BookSource.INTERNET_ARCHIVE -> AddedAtPrecision.DAY
        // Yandex: publication_date is a full timestamp (Yandex plan Y1.6) -
        // but the anonymous search page carries no addedAt and new-releases
        // ships the honest empty page, so the scan window never sees Yandex
        // additions: NONE keeps the scanner from inventing precision.
        BookSource.YANDEX_BOOKS -> AddedAtPrecision.NONE
        // Litres: no anonymous new-releases surface (LI0.3 deferral) - the
        // scan window never sees additions: NONE (the Yandex shape).
        BookSource.LITRES -> AddedAtPrecision.NONE
        // libro.fm: created_at exists on the details payload, but new-releases
        // ships the honest empty page until the curated playlist is pinned
        // (plan L1.6/L0.4) - the scan window never sees additions: NONE keeps
        // the scanner from inventing precision (the Yandex reasoning).
        BookSource.LIBRO_FM -> AddedAtPrecision.NONE
        BookSource.YOUTUBE -> AddedAtPrecision.NONE
        BookSource.ABS_SERVER -> AddedAtPrecision.FULL
    }

    private fun zoneId(source: BookSource): ZoneId = when (source) {
        BookSource.KNIGAVUHE -> ZoneId.of("Europe/Moscow")
        else -> ZoneOffset.UTC
    }

    private fun startOfDay(epochMillis: Long, zone: ZoneId): Long =
        Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDate()
            .atStartOfDay(zone).toInstant().toEpochMilli()

    private data class Match(val type: FollowEntityType, val label: String)

    private companion object {
        /** Bounded per scan: rechecks are opportunistic, not exhaustive. */
        const val MAX_TRACKED_RECHECK_PER_SCAN = 10

        /**
         * scan_seen retention (F8.4/D8): rows leave by age alone, judged by
         * the book's LAST sighting on the page. Longer than the longest
         * plausible catalogue-page residence, shorter than a year of
         * accumulation.
         */
        const val SCAN_SEEN_RETENTION_MS = 90L * 24 * 60 * 60 * 1000
    }

    private fun matchReason(book: Book, follows: List<Follow>): Match? {
        follows.firstOrNull {
            book.author.isNotBlank() &&
                matchesFollowIdentity(it, book.source, FollowEntityType.AUTHOR, book.author)
        }?.let { return Match(FollowEntityType.AUTHOR, it.displayName) }

        book.narrator?.let { narrator ->
            follows.firstOrNull {
                narrator.isNotBlank() &&
                    matchesFollowIdentity(it, book.source, FollowEntityType.NARRATOR, narrator)
            }?.let { return Match(FollowEntityType.NARRATOR, it.displayName) }
        }

        book.genres.firstOrNull { genre ->
            follows.any { matchesFollowIdentity(it, book.source, FollowEntityType.GENRE, genre) }
        }?.let { return Match(FollowEntityType.GENRE, it) }

        book.seriesName?.let { seriesName ->
            val seriesExternalId = book.seriesId ?: seriesName
            follows.firstOrNull {
                seriesExternalId.isNotBlank() &&
                    matchesFollowIdentity(it, book.source, FollowEntityType.SERIES, seriesExternalId)
            }?.let { return Match(FollowEntityType.SERIES, it.displayName) }
        }
        return null
    }
}
