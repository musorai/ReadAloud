// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.updates

import kotlinx.coroutines.flow.update
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.data.local.prefs.KEY_BASELINES_SEEDED
import org.readaloud.app.data.local.prefs.KEY_UPDATE_BASELINE
import org.readaloud.app.data.local.prefs.baselineKey
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.SourcePage
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.FakeUpdateRepository
import org.readaloud.app.testing.InMemoryPreferencesDataStore

/**
 * F8.9 acceptance (scan half) and the F8 review round: first-scan flood
 * suppression that still fetches and records, matched events with grounded
 * reasons, idempotent rescans that preserve seen state, per-source baselines
 * advanced only on complete successes (F8.2/H23), partial and cached pages
 * emitting against the unchanged state, day-precision windows across zones
 * (F8.3/H24), the scan_seen window for sources without addedAt (F8.4/M45),
 * the returning created-event list (F8.6/M42) and the rotating bounded
 * tracked-work recheck (F8.7/M43, M44). Runs on the fake graph; the baseline
 * store is a fresh in-memory DataStore per test and the scan window lives in
 * FakeHolder's in-memory Room. Date-carrying sources run as the fake's ABS
 * server page (full timestamps) or Knigavuhe/Internet Archive pages (day
 * precision); LibriVox stands in for the no-addedAt sources.
 */
@RunWith(AndroidJUnit4::class)
class UpdateScannerTest {

    private lateinit var updateRepository: FakeUpdateRepository
    private lateinit var prefs: InMemoryPreferencesDataStore
    private lateinit var scanner: UpdateScanner

    @Before
    fun setup() {
        FakeHolder.reset()
        updateRepository = FakeUpdateRepository()
        prefs = InMemoryPreferencesDataStore()
        scanner = UpdateScanner(
            FakeHolder.bookRepository,
            FakeHolder.followRepository,
            updateRepository,
            FakeHolder.settingsRepository,
            // The real federated discovery runs over the fake book repository
            // (mirroring the test graph's binding); tracked works come from
            // the fake store, seeded per test.
            org.readaloud.app.data.repository.UnifiedDiscoveryRepository(
                FakeHolder.bookRepository,
                FakeHolder.entitySearchRepository,
                FakeHolder.settingsRepository,
                object : org.readaloud.app.data.remote.NetworkMonitor {
                    override val isOnline = kotlinx.coroutines.flow.flowOf(true)
                    override val isOnWifiFlow = kotlinx.coroutines.flow.flowOf(true)
                    override fun isCurrentlyOnline(): Boolean = true
                    override fun isOnWifi(): Boolean = true
                },
                FakeHolder.playbackRepository,
            ),
            FakeHolder.trackedWorkRepository,
            FakeHolder.database.scanSeenDao(),
            prefs,
        )
    }

    @After
    fun teardown() {
        // seedBook mutates the shared fake catalogue; restore it immediately so
        // a later test class never loads its launch-time feed against stale
        // books (the activity launches before the next class's @Before reset).
        FakeHolder.reset()
    }

    /** Replaces the fake catalogue with ONE LibriVox book (no-addedAt source). */
    private fun seedBook(id: String, author: String = "Author A") {
        FakeHolder.bookRepository.books.clear()
        FakeHolder.bookRepository.books.add(
            Book(
                id = id,
                source = BookSource.LIBRIVOX,
                title = "Book $id",
                author = author,
            ),
        )
    }

    /** Puts one page of books on a source's browse feed. */
    private fun browsePage(source: BookSource, books: List<Book>) {
        FakeHolder.bookRepository.perSourceBrowse = mapOf(source to books)
    }

    /** Enables exactly the given sources (ABS additionally needs its account). */
    private fun enableSources(vararg sources: BookSource) {
        kotlinx.coroutines.runBlocking {
            FakeHolder.settingsRepository.setEnabledSources(sources.map { it.name })
            if (BookSource.ABS_SERVER in sources) {
                // F3: the ABS URL is owned by the connection, not a plain setter.
                FakeHolder.settingsRepository.state.update {
                    it.copy(absUrl = "http://server.test", absUsername = "test-user")
                }
            }
        }
    }

    private fun follow(type: FollowEntityType = FollowEntityType.AUTHOR, source: BookSource, name: String) {
        kotlinx.coroutines.runBlocking {
            FakeHolder.followRepository.follow(type, source, name, name)
        }
    }

    private suspend fun baselineOf(source: BookSource): Long? {
        val key = baselineKey(source, FakeHolder.settingsRepository.state.value) ?: return null
        return prefs.data.first()[key]
    }

    private fun absBook(id: String, addedAt: Long, author: String = "Author A") = Book(
        id = id,
        source = BookSource.ABS_SERVER,
        title = "Book $id",
        author = author,
        addedAt = addedAt,
    )

    // --- First scan and baseline-relative emission (existing contract) ---

    @Test
    fun firstScanFetchesRecordsTheWindowAndEmitsNothing() = runTest {
        // F8.2 review round, minor 8: the first-ever scan fetches, records
        // the scan window (no-addedAt source) and the baselines, and emits
        // nothing - the feed starts from what arrives after it.
        enableSources(BookSource.LIBRIVOX)
        follow(source = BookSource.LIBRIVOX, name = "Author A")
        seedBook("b1")

        val created = scanner.scan()
        assertTrue(created.isEmpty())
        assertTrue(updateRepository.events.value.isEmpty())
        // The window is recorded: the second scan can tell new from old.
        assertEquals(
            1,
            FakeHolder.database.scanSeenDao().allFor("LIBRIVOX").size,
        )
        // The frozen global seed stays untouched; the no-addedAt source
        // carries no baseline (its window is the de-dup record).
        assertNull(prefs.data.first()[KEY_UPDATE_BASELINE])
        assertNull(baselineOf(BookSource.LIBRIVOX))
        // The seeding marker is set: later-enabled sources get no stale seed.
        assertEquals(true, prefs.data.first()[KEY_BASELINES_SEEDED])
    }

    @Test
    fun laterScanEmitsMatchedEventsWithGroundedReason() = runTest {
        enableSources(BookSource.ABS_SERVER)
        follow(source = BookSource.ABS_SERVER, name = "Author A")
        browsePage(BookSource.ABS_SERVER, emptyList())
        scanner.scan() // first scan: records the baseline, emits nothing
        val baseline = baselineOf(BookSource.ABS_SERVER)!!

        // A new book from the followed author, added after the baseline.
        browsePage(BookSource.ABS_SERVER, listOf(absBook("abs2", addedAt = baseline + 5_000)))
        val created = scanner.scan()
        assertEquals(1, created.size)
        val event = created.single()
        assertEquals("ABS_SERVER:abs2:AUTHOR", event.id)
        assertEquals(FollowEntityType.AUTHOR, event.reasonType)
        assertEquals("Author A", event.reasonLabel)
        assertEquals("Book abs2", event.title)
        // The recorded feed carries it too.
        assertEquals("ABS_SERVER:abs2:AUTHOR", updateRepository.events.value.single().id)
    }

    @Test
    fun rescanIsIdempotentAndKeepsSeenState() = runTest {
        enableSources(BookSource.ABS_SERVER)
        follow(source = BookSource.ABS_SERVER, name = "Author A")
        browsePage(BookSource.ABS_SERVER, emptyList())
        scanner.scan()
        val baseline = baselineOf(BookSource.ABS_SERVER)!!
        browsePage(BookSource.ABS_SERVER, listOf(absBook("abs2", addedAt = baseline + 5_000)))
        scanner.scan()
        updateRepository.markSeen("ABS_SERVER:abs2:AUTHOR")

        // Rescan with the same catalogue: no duplicates, seen stays seen.
        val created = scanner.scan()
        assertTrue(created.isEmpty())
        val events = updateRepository.events.value
        assertEquals(1, events.size)
        assertTrue(events.single().seen)
    }

    @Test
    fun booksOlderThanTheBaselineAreNotEmitted() = runTest {
        enableSources(BookSource.ABS_SERVER)
        follow(source = BookSource.ABS_SERVER, name = "Author A")
        browsePage(BookSource.ABS_SERVER, emptyList())
        scanner.scan() // baseline = now
        val baseline = baselineOf(BookSource.ABS_SERVER)!!
        browsePage(BookSource.ABS_SERVER, listOf(absBook("old", addedAt = baseline - 60_000)))
        val created = scanner.scan()
        assertTrue(created.isEmpty())
        assertTrue(updateRepository.events.value.isEmpty())
    }

    @Test
    fun nullAddedAtStaysACandidateForADateSource() = runTest {
        // F8.9: a card whose date failed to parse cannot be proven old; it
        // stays a candidate and the deterministic event id dedupes it.
        enableSources(BookSource.KNIGAVUHE)
        follow(source = BookSource.KNIGAVUHE, name = "Author A")
        scanner.scan() // first scan of the source: records the baseline
        browsePage(
            BookSource.KNIGAVUHE,
            listOf(
                Book(
                    id = "kh1",
                    source = BookSource.KNIGAVUHE,
                    title = "Book kh1",
                    author = "Author A",
                    addedAt = null, // the date the scraper could not parse
                ),
            ),
        )
        val created = scanner.scan()
        assertEquals(1, created.size)
        assertEquals("KNIGAVUHE:kh1:AUTHOR", created.single().id)
    }

    @Test
    fun disabledSourceIsNeverScanned() = runTest {
        // Unified catalogue design 3: the scan scope follows the user's
        // enablement. With only LibriVox enabled, a new Internet Archive book
        // matching a follow is never discovered.
        enableSources(BookSource.LIBRIVOX)
        follow(source = BookSource.INTERNET_ARCHIVE, name = "Author IA")
        FakeHolder.bookRepository.perSourceBrowse = mapOf(
            BookSource.INTERNET_ARCHIVE to listOf(
                Book(
                    id = "ia-book",
                    source = BookSource.INTERNET_ARCHIVE,
                    title = "IA Book",
                    author = "Author IA",
                    addedAt = System.currentTimeMillis() + 10_000,
                ),
            ),
            BookSource.LIBRIVOX to listOf(
                Book(id = "lv-x", source = BookSource.LIBRIVOX, title = "Lv X", author = "Author X"),
            ),
        )

        scanner.scan() // first scan: LibriVox's window is recorded
        // A second scan with the new IA book present: the disabled source is
        // not queried, so no event exists to emit.
        val created = scanner.scan()
        assertTrue(created.isEmpty())
        assertTrue(updateRepository.events.value.isEmpty())
        // LibriVox was still scanned (its window keeps growing); the window
        // is the NONE-precision source's scan record.
        assertEquals(1, FakeHolder.database.scanSeenDao().allFor("LIBRIVOX").size)
    }

    // --- F8.2/H23 + review round: per-source baselines and seeding ---

    @Test
    fun perSourceBaselinesAreSeededFromTheGlobalBaselineOnUpgrade() = runTest {
        // The upgrade seed: the frozen global baseline is copied into the
        // sources enabled at the first post-upgrade scan, once.
        enableSources(BookSource.KNIGAVUHE)
        follow(source = BookSource.KNIGAVUHE, name = "Author K")
        val seed = System.currentTimeMillis() - 3_600_000
        prefs.updateData {
            it.toMutablePreferences().apply { this[KEY_UPDATE_BASELINE] = seed }
        }

        browsePage(
            BookSource.KNIGAVUHE,
            listOf(
                Book(
                    id = "kh-new",
                    source = BookSource.KNIGAVUHE,
                    title = "New for Knigavuhe",
                    author = "Author K",
                    // Day-precision card (a Moscow midnight) after the seed.
                    addedAt = seed + 86_400_000,
                ),
                Book(
                    id = "kh-old",
                    source = BookSource.KNIGAVUHE,
                    title = "Old for Knigavuhe",
                    author = "Author K",
                    // Weeks before the seed: outside the day window.
                    addedAt = seed - 25 * 86_400_000L,
                ),
            ),
        )
        val created = scanner.scan()
        // Seeded window: only the book added after the seed emits.
        assertEquals(listOf("KNIGAVUHE:kh-new:AUTHOR"), created.map { it.id })
        assertEquals(true, prefs.data.first()[KEY_BASELINES_SEEDED])
        // The source's own baseline now carries its own scan timestamp.
        assertTrue(baselineOf(BookSource.KNIGAVUHE)!! >= seed)
    }

    @Test
    fun aSourceEnabledLaterNeverFloodsItsFirstScan() = runTest {
        // F8.2 review round: the global seed is frozen, so a source enabled
        // AFTER the upgrade seed has no baseline - its first complete scan
        // records `now` and emits nothing, whatever page-0 history matches.
        enableSources(BookSource.LIBRIVOX)
        follow(source = BookSource.LIBRIVOX, name = "Author A")
        scanner.scan()
        scanner.scan()
        assertEquals(true, prefs.data.first()[KEY_BASELINES_SEEDED])

        // Knigavuhe joins now, with a month of history that matches a follow.
        enableSources(BookSource.LIBRIVOX, BookSource.KNIGAVUHE)
        follow(source = BookSource.KNIGAVUHE, name = "Author K")
        browsePage(
            BookSource.KNIGAVUHE,
            listOf(
                Book(
                    id = "kh-history",
                    source = BookSource.KNIGAVUHE,
                    title = "A month old",
                    author = "Author K",
                    addedAt = System.currentTimeMillis() - 30 * 86_400_000L,
                ),
            ),
        )
        val first = scanner.scan()
        assertTrue(first.isEmpty())
        assertTrue(updateRepository.events.value.isEmpty())
        assertNotNull(baselineOf(BookSource.KNIGAVUHE))

        // The next scan emits only what is genuinely new.
        browsePage(
            BookSource.KNIGAVUHE,
            listOf(
                Book(
                    id = "kh-history",
                    source = BookSource.KNIGAVUHE,
                    title = "A month old",
                    author = "Author K",
                    addedAt = System.currentTimeMillis() - 30 * 86_400_000L,
                ),
                Book(
                    id = "kh-fresh",
                    source = BookSource.KNIGAVUHE,
                    title = "Fresh",
                    author = "Author K",
                    addedAt = System.currentTimeMillis() + 86_400_000L,
                ),
            ),
        )
        val second = scanner.scan()
        assertEquals(listOf("KNIGAVUHE:kh-fresh:AUTHOR"), second.map { it.id })
    }

    @Test
    fun aFailedSourceIsSkippedAndItsBaselineStaysUntouched() = runTest {
        enableSources(BookSource.LIBRIVOX, BookSource.KNIGAVUHE)
        follow(source = BookSource.LIBRIVOX, name = "Author A")
        follow(source = BookSource.KNIGAVUHE, name = "Author K")
        browsePage(
            BookSource.KNIGAVUHE,
            listOf(
                Book(
                    id = "kh1",
                    source = BookSource.KNIGAVUHE,
                    title = "Book kh1",
                    author = "Author K",
                    addedAt = System.currentTimeMillis() + 86_400_000,
                ),
            ),
        )
        // Knigavuhe's first complete scan records its baseline, captures the
        // page as the first-observation window (F8 re-check round, item a)
        // and emits nothing; LibriVox throws from the very first scan.
        FakeHolder.bookRepository.throwOnBrowseSources = setOf(BookSource.LIBRIVOX)
        assertTrue(scanner.scan().isEmpty())
        val khBaseline = baselineOf(BookSource.KNIGAVUHE)!!
        assertEquals(1, FakeHolder.database.scanSeenDao().allFor("KNIGAVUHE").size)

        // Knigavuhe advances; kh1 - already on page 0 at the first scan -
        // stays silent on the same-day rescan, and the NEW arrival kh2 emits.
        browsePage(
            BookSource.KNIGAVUHE,
            listOf(
                Book(
                    id = "kh1",
                    source = BookSource.KNIGAVUHE,
                    title = "Book kh1",
                    author = "Author K",
                    addedAt = System.currentTimeMillis() + 86_400_000,
                ),
                Book(
                    id = "kh2",
                    source = BookSource.KNIGAVUHE,
                    title = "Book kh2",
                    author = "Author K",
                    addedAt = System.currentTimeMillis() + 86_400_000,
                ),
            ),
        )
        val created = scanner.scan()
        assertEquals(listOf("KNIGAVUHE:kh2:AUTHOR"), created.map { it.id })
        assertNull(baselineOf(BookSource.LIBRIVOX))
        assertEquals(0, FakeHolder.database.scanSeenDao().allFor("LIBRIVOX").size)
        assertTrue(baselineOf(BookSource.KNIGAVUHE)!! >= khBaseline)
    }

    @Test
    fun theFailedSourcesCatchUpAfterTheSourceRecovers() = runTest {
        enableSources(BookSource.ABS_SERVER)
        follow(source = BookSource.ABS_SERVER, name = "Author A")
        browsePage(BookSource.ABS_SERVER, emptyList())
        scanner.scan()
        val baseline = baselineOf(BookSource.ABS_SERVER)!!
        FakeHolder.bookRepository.throwOnBrowseSources = setOf(BookSource.ABS_SERVER)
        assertTrue(scanner.scan().isEmpty())
        assertEquals(baseline, baselineOf(BookSource.ABS_SERVER))

        // Recovery: the book that arrived during the outage now emits - the
        // untouched baseline kept the window open.
        FakeHolder.bookRepository.throwOnBrowseSources = emptySet()
        browsePage(BookSource.ABS_SERVER, listOf(absBook("abs-outage", addedAt = baseline + 5_000)))
        val created = scanner.scan()
        assertEquals(listOf("ABS_SERVER:abs-outage:AUTHOR"), created.map { it.id })
    }

    @Test
    fun partialAndCachedPagesEmitButNeverAdvanceTheState() = runTest {
        enableSources(BookSource.ABS_SERVER)
        follow(source = BookSource.ABS_SERVER, name = "Author A")
        browsePage(BookSource.ABS_SERVER, emptyList())
        scanner.scan()
        val baseline = baselineOf(BookSource.ABS_SERVER)!!
        val waitingBook = absBook("abs-part", addedAt = baseline + 5_000)

        // A PARTIAL page (e.g. Knigavuhe's validation budget ran out): the
        // validated match emits against the unchanged baseline (F8.2 review
        // round), but the baseline does not move.
        FakeHolder.bookRepository.perSourceBrowsePages =
            mapOf(BookSource.ABS_SERVER to SourcePage(books = listOf(waitingBook), partial = true))
        assertEquals(
            listOf("ABS_SERVER:abs-part:AUTHOR"),
            scanner.scan().map { it.id },
        )
        assertEquals(baseline, baselineOf(BookSource.ABS_SERVER))

        // A CACHED page is not a confirmed-live observation either: it emits,
        // and still advances nothing.
        val cachedBook = absBook("abs-cached", addedAt = baseline + 6_000)
        FakeHolder.bookRepository.perSourceBrowsePages =
            mapOf(BookSource.ABS_SERVER to SourcePage(books = listOf(cachedBook), fromCache = true))
        assertEquals(
            listOf("ABS_SERVER:abs-cached:AUTHOR"),
            scanner.scan().map { it.id },
        )
        assertEquals(baseline, baselineOf(BookSource.ABS_SERVER))

        // The complete page that follows advances the baseline; its books
        // dedupe to nothing.
        FakeHolder.bookRepository.perSourceBrowsePages = null
        browsePage(BookSource.ABS_SERVER, listOf(waitingBook, cachedBook))
        assertTrue(scanner.scan().isEmpty())
        assertTrue(baselineOf(BookSource.ABS_SERVER)!! >= baseline)
    }

    // --- F8.3/H24: day-precision addedAt across zones ---

    @Test
    fun dayPrecisionSourcesCompareAgainstTheBaselinesDayInTheirZone() = runTest {
        // Baseline 2026-06-10T12:00Z = 15:00 in Moscow (day 10 in both zones,
        // so the day windows only differ through their zones' offsets).
        val baseline = Instant.parse("2026-06-10T12:00:00Z").toEpochMilli()
        seedDayWindowBaselines(baseline)

        // Knigavuhe (Europe/Moscow): its dates are Moscow midnights.
        // 2026-06-10 00:00 Moscow = 2026-06-09T21:00Z: the same Moscow DAY as
        // the baseline, so the start-of-day comparison keeps it a candidate.
        val khSameDay = Instant.parse("2026-06-09T21:00:00Z").toEpochMilli()
        // 2026-06-09 00:00 Moscow = 2026-06-08T21:00Z: the previous day.
        val khPrevDay = Instant.parse("2026-06-08T21:00:00Z").toEpochMilli()
        // Internet Archive (UTC): 2026-06-10T00:00Z is the same UTC day.
        val iaSameDay = Instant.parse("2026-06-10T00:00:00Z").toEpochMilli()
        // 2026-06-09T00:00Z is the previous UTC day - and it is 03:00 on day
        // 10 in MOSCOW: the source's own zone decides, nothing else.
        val iaPrevUtcDay = Instant.parse("2026-06-09T00:00:00Z").toEpochMilli()

        FakeHolder.bookRepository.perSourceBrowsePages = mapOf(
            BookSource.KNIGAVUHE to SourcePage(
                books = listOf(
                    Book("kh-a", BookSource.KNIGAVUHE, "Kh A", "Author K", addedAt = khSameDay),
                    Book("kh-b", BookSource.KNIGAVUHE, "Kh B", "Author K", addedAt = khPrevDay),
                ),
            ),
            BookSource.INTERNET_ARCHIVE to SourcePage(
                books = listOf(
                    Book("ia-a", BookSource.INTERNET_ARCHIVE, "Ia A", "Author IA", addedAt = iaSameDay),
                    Book("ia-b", BookSource.INTERNET_ARCHIVE, "Ia B", "Author IA", addedAt = iaPrevUtcDay),
                ),
            ),
        )
        val created = scanner.scan()
        assertEquals(
            setOf("KNIGAVUHE:kh-a:AUTHOR", "INTERNET_ARCHIVE:ia-a:AUTHOR"),
            created.map { it.id }.toSet(),
        )
    }

    @Test
    fun dayWindowsDivergeWhenTheUtcAndMoscowDaysDisagree() = runTest {
        // F8.3 review round, minor 11: baseline 2026-06-10T22:00Z is 01:00 on
        // June 11 in Moscow but still June 10 in UTC - the zones disagree, so
        // each source's window pins its own zone.
        val baseline = Instant.parse("2026-06-10T22:00:00Z").toEpochMilli()
        seedDayWindowBaselines(baseline)

        val middayUtc = Instant.parse("2026-06-10T12:00:00Z").toEpochMilli()
        // Moscow midnight of June 11 = 2026-06-10T21:00Z.
        val moscowMidnight11 = Instant.parse("2026-06-10T21:00:00Z").toEpochMilli()

        FakeHolder.bookRepository.perSourceBrowsePages = mapOf(
            BookSource.KNIGAVUHE to SourcePage(
                books = listOf(
                    // Midday UTC June 10 is still June 10 in MOSCOW, one day
                    // BEFORE the baseline's Moscow day: suppressed. If the
                    // scanner wrongly used UTC for Knigavuhe, this would emit.
                    Book("kh-utc", BookSource.KNIGAVUHE, "Kh Utc", "Author K", addedAt = middayUtc),
                    // Moscow midnight of June 11: the baseline's own Moscow
                    // day - a candidate.
                    Book("kh-msk", BookSource.KNIGAVUHE, "Kh Msk", "Author K", addedAt = moscowMidnight11),
                ),
            ),
            BookSource.INTERNET_ARCHIVE to SourcePage(
                books = listOf(
                    // Midday UTC June 10 is the baseline's own UTC day: a
                    // candidate. If the scanner wrongly used Moscow for IA,
                    // this would be suppressed.
                    Book("ia-utc", BookSource.INTERNET_ARCHIVE, "Ia Utc", "Author IA", addedAt = middayUtc),
                ),
            ),
        )
        val created = scanner.scan()
        assertEquals(
            setOf("INTERNET_ARCHIVE:ia-utc:AUTHOR", "KNIGAVUHE:kh-msk:AUTHOR"),
            created.map { it.id }.toSet(),
        )
    }

    /** Seeds the upgrade-shaped state: a global baseline and per-source keys. */
    private suspend fun seedDayWindowBaselines(baseline: Long) {
        enableSources(BookSource.KNIGAVUHE, BookSource.INTERNET_ARCHIVE)
        follow(source = BookSource.KNIGAVUHE, name = "Author K")
        follow(source = BookSource.INTERNET_ARCHIVE, name = "Author IA")
        prefs.updateData {
            it.toMutablePreferences()
                .apply {
                    this[KEY_UPDATE_BASELINE] = baseline
                    this[KEY_BASELINES_SEEDED] = true
                    this[baselineKey(BookSource.KNIGAVUHE)] = baseline
                    this[baselineKey(BookSource.INTERNET_ARCHIVE)] = baseline
                }
        }
    }

    // --- F8.4/M45: the scan_seen window for sources without addedAt ---

    @Test
    fun noneAddedAtSourceEmitsOnlyAfterItsFirstCompleteScan() = runTest {
        enableSources(BookSource.LIBRIVOX)
        follow(source = BookSource.LIBRIVOX, name = "Author A")
        seedBook("b1")

        // A PARTIAL page during the first observation: the window is NOT
        // recorded (a complete success only) and nothing emits - the empty
        // window keeps the flood guard up.
        FakeHolder.bookRepository.perSourceBrowsePages =
            mapOf(
                BookSource.LIBRIVOX to
                    SourcePage(
                        books = listOf(
                            Book("b1", BookSource.LIBRIVOX, "Book b1", "Author A"),
                        ),
                        partial = true,
                    ),
            )
        assertTrue(scanner.scan().isEmpty())
        assertEquals(0, FakeHolder.database.scanSeenDao().allFor("LIBRIVOX").size)

        // First COMPLETE observation: the page is recorded as the window,
        // nothing emits - no flood of history.
        FakeHolder.bookRepository.perSourceBrowsePages = null
        assertTrue(scanner.scan().isEmpty())
        assertEquals(1, FakeHolder.database.scanSeenDao().allFor("LIBRIVOX").size)

        // The next scan emits only what is genuinely new.
        FakeHolder.bookRepository.books.add(
            Book("b2", BookSource.LIBRIVOX, "Book b2", "Author A"),
        )
        assertEquals(
            listOf("LIBRIVOX:b2:AUTHOR"),
            scanner.scan().map { it.id },
        )
    }

    @Test
    fun aFollowCreatedAfterTheScanNeverBackfillsSeenBooks() = runTest {
        // F8.4: a follow newer than the source's last successful scan emits
        // nothing for books the scan already saw.
        enableSources(BookSource.LIBRIVOX)
        follow(source = BookSource.LIBRIVOX, name = "Author A")
        seedBook("b1") // Author A, followed before the scan
        FakeHolder.bookRepository.books.add(
            Book("b9", BookSource.LIBRIVOX, "Book b9", "Author B"),
        )
        scanner.scan() // records the window (b1, b9); first observation
        assertTrue(scanner.scan().isEmpty())
        assertTrue(updateRepository.events.value.isEmpty())

        // The follow for Author B arrives now, after the last successful scan.
        follow(source = BookSource.LIBRIVOX, name = "Author B")
        assertTrue(scanner.scan().isEmpty())
        assertTrue(updateRepository.events.value.isEmpty())
    }

    @Test
    fun dismissedEventsStayDismissedAcrossRescans() = runTest {
        enableSources(BookSource.LIBRIVOX)
        follow(source = BookSource.LIBRIVOX, name = "Author A")
        seedBook("b1")
        scanner.scan() // window recorded, nothing emitted
        FakeHolder.bookRepository.books.add(
            Book("b2", BookSource.LIBRIVOX, "Book b2", "Author A"),
        )
        scanner.scan() // emits b2
        updateRepository.dismiss("LIBRIVOX:b2:AUTHOR")

        // D8: dismissed rows are the de-dup record; update_events are never
        // pruned and the rescan never resurrects the event.
        assertTrue(scanner.scan().isEmpty())
        val dismissed = updateRepository.get("LIBRIVOX:b2:AUTHOR")
        assertTrue(dismissed != null && dismissed.dismissed)
    }

    @Test
    fun sameDayRescanDoesNotReemitTheFirstObservationPage() = runTest {
        // F8 re-check round (item a): a day-precision source's first scan
        // lands the baseline on `now`, so a same-day rescan compares against
        // midnight and would present the page-0 history as new. The first
        // observation records the page; the same-day rescan skips those ids
        // and emits only the genuinely new arrival.
        enableSources(BookSource.KNIGAVUHE)
        follow(source = BookSource.KNIGAVUHE, name = "Author K")
        browsePage(
            BookSource.KNIGAVUHE,
            listOf(
                Book(
                    id = "kh0",
                    source = BookSource.KNIGAVUHE,
                    title = "Kh Zero",
                    author = "Author K",
                    addedAt = null, // date unknown: the day window cannot exclude it
                ),
            ),
        )
        assertTrue(scanner.scan().isEmpty())

        browsePage(
            BookSource.KNIGAVUHE,
            listOf(
                Book(
                    id = "kh0",
                    source = BookSource.KNIGAVUHE,
                    title = "Kh Zero",
                    author = "Author K",
                    addedAt = null,
                ),
                Book(
                    id = "kh-new",
                    source = BookSource.KNIGAVUHE,
                    title = "Kh New",
                    author = "Author K",
                    addedAt = System.currentTimeMillis() + 3_600_000,
                ),
            ),
        )
        val created = scanner.scan()
        assertEquals(listOf("KNIGAVUHE:kh-new:AUTHOR"), created.map { it.id })
    }

    @Test
    fun aFailingSourceWriteDoesNotDiscardEarlierSourcesEvents() = runTest {
        // F8 re-check round (item c): a throw in a LATER source's write
        // stage (here Knigavuhe's baseline advance) must not lose the events
        // an earlier source (LibriVox) already stored - the scan returns
        // everything created so far, so the worker can still notify.
        enableSources(BookSource.LIBRIVOX, BookSource.KNIGAVUHE)
        follow(source = BookSource.LIBRIVOX, name = "Author A")
        follow(source = BookSource.KNIGAVUHE, name = "Author K")
        // Both sources complete one observation each: LibriVox's window
        // captures b1, Knigavuhe's baseline lands on now.
        FakeHolder.bookRepository.perSourceBrowse = mapOf(
            BookSource.LIBRIVOX to listOf(
                Book("b1", BookSource.LIBRIVOX, "Book b1", "Author A"),
            ),
            BookSource.KNIGAVUHE to emptyList(),
        )
        assertTrue(scanner.scan().isEmpty()) // both sources captured once

        // LibriVox creates b2's event; Knigavuhe's write stage then fails.
        // The flag goes on the SCANNER's own store (`prefs`), which is the
        // DataStore this test wired into UpdateScanner.
        prefs.failUpdateData = java.io.IOException("store broken")
        FakeHolder.bookRepository.perSourceBrowse = mapOf(
            BookSource.LIBRIVOX to listOf(
                Book("b1", BookSource.LIBRIVOX, "Book b1", "Author A"),
                Book("b2", BookSource.LIBRIVOX, "Book b2", "Author A"),
            ),
            BookSource.KNIGAVUHE to listOf(
                Book(
                    id = "kh1",
                    source = BookSource.KNIGAVUHE,
                    title = "Book kh1",
                    author = "Author K",
                    addedAt = System.currentTimeMillis() + 3_600_000,
                ),
            ),
        )
        val created = scanner.scan()
        prefs.failUpdateData = null

        assertEquals(listOf("LIBRIVOX:b2:AUTHOR"), created.map { it.id })
        // b2 is in the feed; Knigavuhe's own event was recorded but is not
        // part of this scan's return (its write stage never completed).
        assertTrue(updateRepository.events.value.any { it.id == "LIBRIVOX:b2:AUTHOR" })
    }

    @Test
    fun theWindowRecordsTheUnfilteredPageIds() = runTest {
        // F8.4 review round (nit d): the window is the UNFILTERED first page.
        // A book hidden by the language filter today is recorded as seen, so
        // adding the language tomorrow never surfaces it as new.
        enableSources(BookSource.LIBRIVOX)
        follow(source = BookSource.LIBRIVOX, name = "Author A")
        FakeHolder.bookRepository.perSourceBrowsePages = mapOf(
            BookSource.LIBRIVOX to SourcePage(
                books = listOf(
                    // The filter kept only the German card.
                    Book("lv-de", BookSource.LIBRIVOX, "Lv De", "Author A"),
                ),
                windowIds = listOf("lv-de", "lv-en"),
            ),
        )
        assertTrue(scanner.scan().isEmpty()) // first observation
        assertEquals(2, FakeHolder.database.scanSeenDao().allFor("LIBRIVOX").size)

        // The language preference now includes the second book's language:
        // it is on the page, but it was seen at the first observation.
        FakeHolder.bookRepository.perSourceBrowsePages = mapOf(
            BookSource.LIBRIVOX to SourcePage(
                books = listOf(
                    Book("lv-de", BookSource.LIBRIVOX, "Lv De", "Author A"),
                    Book("lv-en", BookSource.LIBRIVOX, "Lv En", "Author A"),
                ),
            ),
        )
        assertTrue(scanner.scan().isEmpty())
        assertTrue(updateRepository.events.value.isEmpty())
    }

    @Test
    fun aBookStayingOnThePageIsNeverAgedOutOfTheWindow() = runTest {        // F8.4 review round, minor 7: pruning follows last_seen_at, so a book
        // that keeps its page slot stays in the window however old its first
        // sighting is.
        enableSources(BookSource.LIBRIVOX)
        follow(source = BookSource.LIBRIVOX, name = "Author A")
        seedBook("b1")
        scanner.scan() // first observation records b1 with now

        // Force the window to look ancient, then rescan: the complete page
        // refreshes last_seen_at, so the pruning pass cannot remove b1.
        val dao = FakeHolder.database.scanSeenDao()
        dao.touch("LIBRIVOX", listOf("b1"), 1_000L)
        scanner.scan()
        val seen = dao.allFor("LIBRIVOX")
        assertEquals(1, seen.size)
        assertTrue(seen.single().lastSeenAt > 1_000L)
    }

    // --- F8.7/M43, M44: the rotating bounded tracked-work recheck ---

    private fun trackWork(workKey: String = "OL1W", title: String = "Dune", trackedAt: Long = System.currentTimeMillis()) {
        kotlinx.coroutines.runBlocking {
            FakeHolder.trackedWorkRepository.track(
                org.readaloud.app.domain.model.TrackedWork(
                    workKey = workKey,
                    title = title,
                    provider = "openlibrary",
                    trackedAt = trackedAt,
                ),
            )
        }
    }

    @Test
    fun trackedWorkBecomingAvailableEmitsOneDeduplicatedEvent() = runTest {
        // Design 5.4: a tracked work that gains a recording in the enabled
        // sources emits ONE deduplicated event; rescans never repeat it.
        trackWork()
        FakeHolder.bookRepository.perSourceSearch = mapOf(
            BookSource.LIBRIVOX to listOf(
                Book(id = "lv1", source = BookSource.LIBRIVOX, title = "dune", author = "Herbert"),
            ),
        )

        scanner.scan() // first scan: no recheck, no emission
        assertTrue(updateRepository.events.value.isEmpty())

        val created = scanner.scan()
        assertEquals(1, created.size)
        val event = created.single()
        assertEquals("AVAIL:OL1W:LIBRIVOX:lv1", event.id)
        assertEquals(FollowEntityType.AVAILABILITY_FOUND, event.reasonType)
        assertEquals("Dune", event.reasonLabel)
        assertEquals("dune", event.title)
        assertEquals(BookSource.LIBRIVOX, event.bookSource)
        assertEquals("lv1", event.bookId)

        // A rescan with the same catalogue: no duplicate, seen state kept.
        val again = scanner.scan()
        assertTrue(again.isEmpty())
        assertEquals(1, updateRepository.events.value.size)
    }

    @Test
    fun trackedRecheckRespectsDisabledSources() = runTest {
        // The recheck runs through the federated scope: a recording that only
        // a DISABLED source carries is never discovered (design 3).
        enableSources(BookSource.LIBRIVOX)
        trackWork()
        FakeHolder.bookRepository.perSourceSearch = mapOf(
            BookSource.INTERNET_ARCHIVE to listOf(
                Book(id = "ia1", source = BookSource.INTERNET_ARCHIVE, title = "Dune", author = "Herbert"),
            ),
        )
        scanner.scan() // first scan
        assertTrue(scanner.scan().isEmpty())
        assertTrue(updateRepository.events.value.isEmpty())
    }

    @Test
    fun trackedRecheckFailureIsNotUnavailabilityAndDoesNotAdvance() = runTest {
        // A failed check emits nothing (it is incompleteness, never a claim),
        // leaves last_checked_at alone (F8.7/M43) - but the ATTEMPT is
        // recorded, so the work keeps its rotation slot.
        trackWork()
        FakeHolder.bookRepository.throwOnSources = setOf(
            BookSource.LIBRIVOX, BookSource.INTERNET_ARCHIVE, BookSource.AKNINGA,
        )
        scanner.scan() // first scan
        assertTrue(scanner.scan().isEmpty())
        assertTrue(updateRepository.events.value.isEmpty())
        assertNull(
            "a FAILED/TIMED_OUT recheck must not advance last_checked_at",
            FakeHolder.trackedWorkRepository.get("OL1W")!!.lastCheckedAt,
        )
        assertNotNull(
            "the failed recheck must still record the attempt",
            FakeHolder.trackedWorkRepository.get("OL1W")!!.lastAttemptedAt,
        )

        FakeHolder.bookRepository.throwOnSources = emptySet()
        FakeHolder.bookRepository.perSourceSearch = mapOf(
            BookSource.LIBRIVOX to listOf(
                Book(id = "lv1", source = BookSource.LIBRIVOX, title = "Dune", author = "Herbert"),
            ),
        )
        val retry = scanner.scan()
        assertEquals(1, retry.size)
        assertEquals("AVAIL:OL1W:LIBRIVOX:lv1", retry.single().id)
        assertTrue(FakeHolder.trackedWorkRepository.get("OL1W")!!.lastCheckedAt != null)
    }

    @Test
    fun aPermanentlyFailingRecheckStillRotatesTheBatch() = runTest {
        // F8.7 review round (major 4): every outcome fails forever. The
        // rotation runs on last_attempted_at, so the batch still moves past
        // the works it just attempted - it must not freeze on the same ten.
        kotlinx.coroutines.runBlocking {
            repeat(12) { i ->
                trackWork(
                    workKey = "OL$i",
                    title = "Work $i",
                    trackedAt = System.currentTimeMillis() + i,
                )
            }
        }
        FakeHolder.bookRepository.throwOnSources = setOf(
            BookSource.LIBRIVOX, BookSource.INTERNET_ARCHIVE, BookSource.AKNINGA,
        )
        scanner.scan() // first scan
        assertTrue(scanner.scan().isEmpty())

        // The first ten were attempted (never checked); the other two lead
        // the next batch.
        (0..9).forEach {
            assertNotNull(
                "OL$it must have been attempted",
                FakeHolder.trackedWorkRepository.get("OL$it")!!.lastAttemptedAt,
            )
            assertNull(FakeHolder.trackedWorkRepository.get("OL$it")!!.lastCheckedAt)
        }
        assertNull(FakeHolder.trackedWorkRepository.get("OL10")!!.lastAttemptedAt)
        assertNull(FakeHolder.trackedWorkRepository.get("OL11")!!.lastAttemptedAt)

        // The second scan reaches the two never-attempted works.
        assertTrue(scanner.scan().isEmpty())
        assertNotNull(FakeHolder.trackedWorkRepository.get("OL10")!!.lastAttemptedAt)
        assertNotNull(FakeHolder.trackedWorkRepository.get("OL11")!!.lastAttemptedAt)
        (0..9).forEach {
            assertEquals(
                "a failed work must never be marked checked",
                null,
                FakeHolder.trackedWorkRepository.get("OL$it")!!.lastCheckedAt,
            )
        }
    }

    @Test
    fun trackedRecheckIsBoundedPerScan() = runTest {
        // Rechecks are opportunistic and bounded: at most ten works per run.
        kotlinx.coroutines.runBlocking {
            repeat(12) { i ->
                trackWork(
                    workKey = "OL$i",
                    title = "Work $i",
                    trackedAt = System.currentTimeMillis() + i,
                )
            }
        }
        // Every tracked work has its recording available; the scan must emit
        // at most MAX_TRACKED_RECHECK_PER_SCAN (10) events.
        FakeHolder.bookRepository.perSourceSearch = mapOf(
            BookSource.LIBRIVOX to (0..11).map {
                Book(id = "lv$it", source = BookSource.LIBRIVOX, title = "Work $it", author = "A")
            },
        )
        scanner.scan() // first scan
        assertEquals(10, scanner.scan().size)
    }

    @Test
    fun secondBoundedScanRotatesTheWorks() = runTest {
        // F8.9/M43: the batch is the LEAST RECENTLY ATTEMPTED, so the second
        // bounded scan moves past the works the first one already saw.
        kotlinx.coroutines.runBlocking {
            repeat(12) { i ->
                trackWork(
                    workKey = "OL$i",
                    title = "Work $i",
                    trackedAt = System.currentTimeMillis() + i,
                )
            }
        }
        FakeHolder.bookRepository.perSourceSearch = mapOf(
            BookSource.LIBRIVOX to (0..11).map {
                Book(id = "lv$it", source = BookSource.LIBRIVOX, title = "Work $it", author = "A")
            },
        )
        scanner.scan() // first scan
        val first = scanner.scan()
        // Rotation order (NULL last_attempted_at first, then oldest track):
        // OL0..OL9, not the newest tracks first.
        assertEquals(
            (0..9).map { "AVAIL:OL$it:LIBRIVOX:lv$it" }.toSet(),
            first.map { it.id }.toSet(),
        )

        val second = scanner.scan()
        // The two never-attempted works lead the batch; the eight oldest
        // rechecked works fill the rest (their events dedupe to nothing).
        assertEquals(
            setOf("AVAIL:OL10:LIBRIVOX:lv10", "AVAIL:OL11:LIBRIVOX:lv11"),
            second.map { it.id }.toSet(),
        )
        // OL8 and OL9 were NOT in the second batch: both keep the FIRST
        // scan's check timestamp; OL10 has now been checked.
        val checkedInFirst = FakeHolder.trackedWorkRepository.get("OL8")!!.lastCheckedAt
        assertEquals(checkedInFirst, FakeHolder.trackedWorkRepository.get("OL9")!!.lastCheckedAt)
        assertNotEquals(
            null,
            FakeHolder.trackedWorkRepository.get("OL10")!!.lastCheckedAt,
        )
    }

    @Test
    fun trackedRecheckRequiresTheWorkAuthorWhenBothSidesKnowIt() = runTest {
        // M44: the matcher is title+author. "Dune" by a different author is
        // NOT the tracked work; the same title on an author-less card cannot
        // be disproven and still matches.
        kotlinx.coroutines.runBlocking {
            FakeHolder.trackedWorkRepository.track(
                org.readaloud.app.domain.model.TrackedWork(
                    workKey = "OL1W",
                    title = "Dune",
                    author = "Herbert",
                    provider = "openlibrary",
                    trackedAt = System.currentTimeMillis(),
                ),
            )
            FakeHolder.trackedWorkRepository.track(
                org.readaloud.app.domain.model.TrackedWork(
                    workKey = "OL2W",
                    title = "Dune", // no author recorded on the work
                    provider = "openlibrary",
                    trackedAt = System.currentTimeMillis() + 1,
                ),
            )
        }
        FakeHolder.bookRepository.perSourceSearch = mapOf(
            BookSource.LIBRIVOX to listOf(
                Book(id = "lv1", source = BookSource.LIBRIVOX, title = "Dune", author = "Someone Else"),
            ),
        )
        scanner.scan() // first scan
        val created = scanner.scan()
        // OL2W (no author) matches on the title; OL1W (Herbert vs Someone
        // Else) is rejected - the false merge M44 reported.
        assertEquals(listOf("AVAIL:OL2W:LIBRIVOX:lv1"), created.map { it.id })
    }

    @Test
    fun withoutFollowsNoEventsAreRecorded() = runTest {
        seedBook("b1")
        val created = scanner.scan()
        assertTrue(created.isEmpty())
        assertTrue(updateRepository.events.value.isEmpty())
        // With no follows and no tracked works there is nothing to do: the
        // scan returns before touching the store, so the first real scan
        // still starts clean.
        assertNull(prefs.data.first()[KEY_BASELINES_SEEDED])
        assertEquals(0, FakeHolder.database.scanSeenDao().allFor("LIBRIVOX").size)
    }
}
