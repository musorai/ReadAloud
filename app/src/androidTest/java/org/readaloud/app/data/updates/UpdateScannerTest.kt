package org.readaloud.app.data.updates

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
 * F8.9 acceptance (scan half): first-scan flood suppression, matched events
 * with grounded reasons, idempotent rescans that preserve seen state,
 * baseline-relative emission, per-source baselines advanced only on complete
 * successes (F8.2/H23), day-precision windows across zones (F8.3/H24), the
 * scan_seen window for sources without addedAt (F8.4/M45), the returning
 * created-event list (F8.6/M42) and the rotating bounded tracked-work recheck
 * (F8.7/M43, M44). Runs on the fake graph; the baseline store is a fresh
 * in-memory DataStore per test and the scan window lives in FakeHolder's
 * in-memory Room. Date-carrying sources run as the fake's ABS server page
 * (full timestamps) or Knigavuhe/Internet Archive pages (day precision);
 * LibriVox stands in for the no-addedAt sources.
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

    /** Enables exactly the given sources (ABS additionally needs a URL). */
    private fun enableSources(vararg sources: BookSource) {
        kotlinx.coroutines.runBlocking {
            FakeHolder.settingsRepository.setEnabledSources(sources.map { it.name })
            if (BookSource.ABS_SERVER in sources) {
                FakeHolder.settingsRepository.setAbsUrl("http://server.test")
            }
        }
    }

    private fun follow(type: FollowEntityType = FollowEntityType.AUTHOR, source: BookSource, name: String) {
        kotlinx.coroutines.runBlocking {
            FakeHolder.followRepository.follow(type, source, "f-$source-$name", name)
        }
    }

    private suspend fun baselineOf(source: BookSource): Long? =
        prefs.data.first()[baselineKey(source)]

    private fun absBook(id: String, addedAt: Long, author: String = "Author A") = Book(
        id = id,
        source = BookSource.ABS_SERVER,
        title = "Book $id",
        author = author,
        addedAt = addedAt,
    )

    // --- First scan and baseline-relative emission (existing contract) ---

    @Test
    fun firstScanRecordsBaselineAndEmitsNothing() = runTest {
        follow(source = BookSource.LIBRIVOX, name = "Author A")
        seedBook("b1")

        val created = scanner.scan()
        assertTrue(created.isEmpty())
        assertTrue(updateRepository.events.value.isEmpty())
        // The global seed exists now; the feed starts from what arrives next.
        val baseline = prefs.data.first()[KEY_UPDATE_BASELINE]
        assertTrue(baseline != null && baseline > 0)
        // No per-source baseline was advanced: the first scan fetched nothing.
        assertNull(baselineOf(BookSource.LIBRIVOX))
    }

    @Test
    fun laterScanEmitsMatchedEventsWithGroundedReason() = runTest {
        enableSources(BookSource.ABS_SERVER)
        follow(source = BookSource.ABS_SERVER, name = "Author A")
        scanner.scan() // baseline
        val seed = prefs.data.first()[KEY_UPDATE_BASELINE]!!

        // A new book from the followed author, added after the baseline.
        browsePage(BookSource.ABS_SERVER, listOf(absBook("abs2", addedAt = seed + 5_000)))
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
        scanner.scan()
        val seed = prefs.data.first()[KEY_UPDATE_BASELINE]!!
        browsePage(BookSource.ABS_SERVER, listOf(absBook("abs2", addedAt = seed + 5_000)))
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
        scanner.scan() // baseline = now
        val seed = prefs.data.first()[KEY_UPDATE_BASELINE]!!
        browsePage(BookSource.ABS_SERVER, listOf(absBook("old", addedAt = seed - 60_000)))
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
        scanner.scan() // baseline (global seed)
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
        )

        scanner.scan() // baseline
        val baseline = prefs.data.first()[KEY_UPDATE_BASELINE]!!
        // A second scan with the new IA book present: the disabled source is
        // not queried, so no event exists to emit.
        val created = scanner.scan()
        assertTrue(created.isEmpty())
        assertTrue(updateRepository.events.value.isEmpty())
        // LibriVox was still scanned (its page came back empty from the fake).
        assertTrue(baseline > 0)
    }

    // --- F8.2/H23: per-source baselines, advanced only on complete success ---

    @Test
    fun perSourceBaselinesAreSeededFromTheGlobalBaseline() = runTest {
        // The upgrade seed: with no per-source keys yet, a source's window is
        // the global pre-F8 baseline.
        enableSources(BookSource.KNIGAVUHE)
        follow(source = BookSource.KNIGAVUHE, name = "Author K")
        scanner.scan() // writes the global seed
        val seed = prefs.data.first()[KEY_UPDATE_BASELINE]!!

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
                    // A full day before the seed: outside the day window.
                    addedAt = seed - 25 * 86_400_000L,
                ),
            ),
        )
        val created = scanner.scan()
        // Seeded window: only the book added after the seed emits.
        assertEquals(listOf("KNIGAVUHE:kh-new:AUTHOR"), created.map { it.id })
        // The source's own baseline is now advanced past the global seed.
        assertTrue(baselineOf(BookSource.KNIGAVUHE)!! >= seed)
    }

    @Test
    fun aFailedSourceIsSkippedAndItsBaselineStaysUntouched() = runTest {
        follow(source = BookSource.LIBRIVOX, name = "Author A")
        scanner.scan()
        val seed = prefs.data.first()[KEY_UPDATE_BASELINE]!!
        // Knigavuhe succeeds while LibriVox throws: isolation per source.
        enableSources(BookSource.LIBRIVOX, BookSource.KNIGAVUHE)
        follow(source = BookSource.KNIGAVUHE, name = "Author K")
        browsePage(
            BookSource.KNIGAVUHE,
            listOf(
                Book(
                    id = "kh1",
                    source = BookSource.KNIGAVUHE,
                    title = "Book kh1",
                    author = "Author K",
                    addedAt = seed + 86_400_000,
                ),
            ),
        )
        FakeHolder.bookRepository.throwOnBrowseSources = setOf(BookSource.LIBRIVOX)
        seedBook("b-new")

        val created = scanner.scan()
        // Knigavuhe's event lands; LibriVox's new book does not.
        assertEquals(listOf("KNIGAVUHE:kh1:AUTHOR"), created.map { it.id })
        assertTrue(updateRepository.events.value.none { it.id == "LIBRIVOX:b-new:AUTHOR" })
        // The failed source's baseline stays untouched (it was never advanced);
        // the healthy one now carries its own timestamp.
        assertNull(baselineOf(BookSource.LIBRIVOX))
        assertNotNull(baselineOf(BookSource.KNIGAVUHE))
        assertTrue(baselineOf(BookSource.KNIGAVUHE)!! >= seed)
    }

    @Test
    fun theFailedSourcesCatchUpAfterTheSourceRecovers() = runTest {
        enableSources(BookSource.ABS_SERVER)
        follow(source = BookSource.ABS_SERVER, name = "Author A")
        scanner.scan()
        val seed = prefs.data.first()[KEY_UPDATE_BASELINE]!!
        FakeHolder.bookRepository.throwOnBrowseSources = setOf(BookSource.ABS_SERVER)
        assertTrue(scanner.scan().isEmpty())

        // Recovery: the book that arrived during the outage now emits - the
        // untouched baseline kept the window open.
        FakeHolder.bookRepository.throwOnBrowseSources = emptySet()
        browsePage(BookSource.ABS_SERVER, listOf(absBook("abs-outage", addedAt = seed + 5_000)))
        val created = scanner.scan()
        assertEquals(listOf("ABS_SERVER:abs-outage:AUTHOR"), created.map { it.id })
    }

    @Test
    fun partialAndCachedPagesNeverAdvanceTheBaseline() = runTest {
        enableSources(BookSource.ABS_SERVER)
        follow(source = BookSource.ABS_SERVER, name = "Author A")
        scanner.scan()
        val seed = prefs.data.first()[KEY_UPDATE_BASELINE]!!
        // One complete scan with an empty page: the source's own baseline
        // now exists and has moved past the global seed.
        browsePage(BookSource.ABS_SERVER, emptyList())
        assertTrue(scanner.scan().isEmpty())
        val baseline = baselineOf(BookSource.ABS_SERVER)!!
        // The source's own baseline now exists (it was seeded from the global
        // seed before this scan).
        assertTrue(baseline >= seed)
        val waitingBook = absBook("abs-part", addedAt = baseline + 5_000)

        // A PARTIAL page: known incomplete. Nothing emits and the baseline
        // does not move.
        FakeHolder.bookRepository.perSourceBrowsePages =
            mapOf(BookSource.ABS_SERVER to SourcePage(books = listOf(waitingBook), partial = true))
        assertTrue(scanner.scan().isEmpty())
        assertEquals(baseline, baselineOf(BookSource.ABS_SERVER))

        // A CACHED page is not a confirmed-live observation either.
        FakeHolder.bookRepository.perSourceBrowsePages =
            mapOf(BookSource.ABS_SERVER to SourcePage(books = listOf(waitingBook), fromCache = true))
        assertTrue(scanner.scan().isEmpty())
        assertEquals(baseline, baselineOf(BookSource.ABS_SERVER))

        // The complete page that follows emits the waiting book once.
        FakeHolder.bookRepository.perSourceBrowsePages = null
        browsePage(BookSource.ABS_SERVER, listOf(waitingBook))
        assertEquals(
            listOf("ABS_SERVER:abs-part:AUTHOR"),
            scanner.scan().map { it.id },
        )
    }

    // --- F8.3/H24: day-precision addedAt across zones ---

    @Test
    fun dayPrecisionSourcesCompareAgainstTheBaselinesDayInTheirZone() = runTest {
        // Baseline 2026-06-10T12:00Z = 15:00 in Moscow (day 10 in both zones).
        val baseline = Instant.parse("2026-06-10T12:00:00Z").toEpochMilli()
        enableSources(BookSource.KNIGAVUHE, BookSource.INTERNET_ARCHIVE)
        follow(source = BookSource.KNIGAVUHE, name = "Author K")
        follow(source = BookSource.INTERNET_ARCHIVE, name = "Author IA")
        // Seed the per-source baselines directly (the upgrade-seeded state);
        // the global seed is present too, exactly as on an upgraded install.
        prefs.updateData {
            it.toMutablePreferences()
                .apply {
                    this[KEY_UPDATE_BASELINE] = baseline
                    this[baselineKey(BookSource.KNIGAVUHE)] = baseline
                    this[baselineKey(BookSource.INTERNET_ARCHIVE)] = baseline
                }
        }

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

    // --- F8.4/M45: the scan_seen window for sources without addedAt ---

    @Test
    fun noneAddedAtSourceEmitsOnlyAfterItsFirstCompleteScan() = runTest {
        enableSources(BookSource.LIBRIVOX)
        follow(source = BookSource.LIBRIVOX, name = "Author A")
        seedBook("b1")
        scanner.scan() // global seed only; nothing fetched
        assertTrue(updateRepository.events.value.isEmpty())

        // A PARTIAL page during the first observation: the window is NOT
        // recorded (a complete success only).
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
        scanner.scan() // seed
        // First observation: the window (b1, b9) is recorded; even b1 - whose
        // author was followed before this scan - waits for the next arrival.
        assertTrue(scanner.scan().isEmpty())
        assertTrue(updateRepository.events.value.isEmpty())

        // The follow for Author B arrives now, after the last successful scan.
        follow(source = BookSource.LIBRIVOX, name = "Author B")
        assertTrue(scanner.scan().isEmpty())
        assertTrue(updateRepository.events.value.isEmpty())
    }

    @Test
    fun dismissedEventsStayDismissedAcrossRescans() = runTest {
        follow(source = BookSource.LIBRIVOX, name = "Author A")
        seedBook("b1")
        scanner.scan() // seed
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

        scanner.scan() // baseline only: no emission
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
        scanner.scan() // baseline
        assertTrue(scanner.scan().isEmpty())
        assertTrue(updateRepository.events.value.isEmpty())
    }

    @Test
    fun trackedRecheckFailureIsNotUnavailabilityAndDoesNotAdvance() = runTest {
        // A failed check emits nothing (it is incompleteness, never a claim)
        // and leaves last_checked_at alone (F8.7/M43): the work is first in
        // line for the next scan. A later successful check emits the
        // deduplicated event.
        trackWork()
        FakeHolder.bookRepository.throwOnSources = setOf(
            BookSource.LIBRIVOX, BookSource.INTERNET_ARCHIVE, BookSource.AKNINGA,
        )
        scanner.scan() // baseline
        assertTrue(scanner.scan().isEmpty())
        assertTrue(updateRepository.events.value.isEmpty())
        assertNull(
            "a FAILED/TIMED_OUT recheck must not advance last_checked_at",
            FakeHolder.trackedWorkRepository.get("OL1W")!!.lastCheckedAt,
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
        scanner.scan() // baseline
        assertEquals(10, scanner.scan().size)
    }

    @Test
    fun secondBoundedScanRotatesTheWorks() = runTest {
        // F8.9/M43: the batch is the LEAST RECENTLY CHECKED, so the second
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
        scanner.scan() // baseline
        val first = scanner.scan()
        // Rotation order (NULL last_checked_at first, then oldest track):
        // OL0..OL9, not the newest tracks first.
        assertEquals(
            (0..9).map { "AVAIL:OL$it:LIBRIVOX:lv$it" }.toSet(),
            first.map { it.id }.toSet(),
        )

        val second = scanner.scan()
        // The two never-checked works lead the batch; the eight oldest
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
        scanner.scan() // baseline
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
        // With no follows there is nothing to match; the baseline stays unset
        // so the first real scan still starts clean.
        assertNull(prefs.data.first()[KEY_UPDATE_BASELINE])
    }
}
