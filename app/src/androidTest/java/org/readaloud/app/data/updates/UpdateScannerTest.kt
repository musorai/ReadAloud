package org.readaloud.app.data.updates

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.data.local.prefs.KEY_UPDATE_BASELINE
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.FakeUpdateRepository
import org.readaloud.app.testing.InMemoryPreferencesDataStore

/**
 * Task 15.3 acceptance (scan half): first-scan flood suppression, matched
 * events with grounded reasons, idempotent rescans that preserve seen state,
 * and baseline-relative emission. Runs on the fake graph; the baseline store
 * is a fresh in-memory DataStore per test.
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

    private fun seedBook(id: String, addedAt: Long, author: String = "Author A") {
        FakeHolder.bookRepository.books.clear()
        FakeHolder.bookRepository.books.add(
            Book(
                id = id,
                source = BookSource.LIBRIVOX,
                title = "Book $id",
                author = author,
                addedAt = addedAt,
            ),
        )
    }

    private fun followAuthorA() {
        kotlinx.coroutines.runBlocking {
            FakeHolder.followRepository.follow(
                FollowEntityType.AUTHOR, BookSource.LIBRIVOX, "a1", "Author A",
            )
        }
    }

    @Test
    fun firstScanRecordsBaselineAndEmitsNothing() = runTest {
        followAuthorA()
        seedBook("b1", addedAt = System.currentTimeMillis() - 1000)

        val created = scanner.scan()
        assertEquals(0, created)
        assertTrue(updateRepository.events.value.isEmpty())
        // The baseline exists now; the feed starts from what arrives next.
        val baseline = prefs.data.first()[KEY_UPDATE_BASELINE]
        assertTrue(baseline != null && baseline > 0)
    }

    @Test
    fun laterScanEmitsMatchedEventsWithGroundedReason() = runTest {
        followAuthorA()
        seedBook("b1", addedAt = System.currentTimeMillis() - 1000)
        scanner.scan() // baseline
        val baseline = prefs.data.first()[KEY_UPDATE_BASELINE]!!

        // A new book from the followed author, added after the baseline.
        seedBook("b2", addedAt = baseline + 5_000)
        val created = scanner.scan()
        assertEquals(1, created)
        val event = updateRepository.events.value.single()
        assertEquals("LIBRIVOX:b2:AUTHOR", event.id)
        assertEquals(FollowEntityType.AUTHOR, event.reasonType)
        assertEquals("Author A", event.reasonLabel)
        assertEquals("Book b2", event.title)
    }

    @Test
    fun rescanIsIdempotentAndKeepsSeenState() = runTest {
        followAuthorA()
        seedBook("b1", addedAt = System.currentTimeMillis() - 1000)
        scanner.scan()
        val baseline = prefs.data.first()[KEY_UPDATE_BASELINE]!!
        seedBook("b2", addedAt = baseline + 5_000)
        scanner.scan()
        updateRepository.markSeen("LIBRIVOX:b2:AUTHOR")

        // Rescan with the same catalogue: no duplicates, seen stays seen.
        val created = scanner.scan()
        assertEquals(0, created)
        val events = updateRepository.events.value
        assertEquals(1, events.size)
        assertTrue(events.single().seen)
    }

    @Test
    fun booksOlderThanTheBaselineAreNotEmitted() = runTest {
        followAuthorA()
        scanner.scan() // baseline = now
        val baseline = prefs.data.first()[KEY_UPDATE_BASELINE]!!
        seedBook("old", addedAt = baseline - 60_000)
        val created = scanner.scan()
        assertEquals(0, created)
        assertTrue(updateRepository.events.value.isEmpty())
    }

    @Test
    fun disabledSourceIsNeverScanned() = runTest {
        // Unified catalogue design 3: the scan scope follows the user's
        // enablement. With only LibriVox enabled, a new Internet Archive book
        // matching a follow is never discovered.
        kotlinx.coroutines.runBlocking {
            FakeHolder.settingsRepository.setEnabledSources(listOf("LIBRIVOX"))
        }
        kotlinx.coroutines.runBlocking {
            FakeHolder.followRepository.follow(
                FollowEntityType.AUTHOR, BookSource.INTERNET_ARCHIVE, "ia1", "Author IA",
            )
        }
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
        assertEquals(0, created)
        assertTrue(updateRepository.events.value.isEmpty())
        // LibriVox was still scanned (its page came back empty from the fake).
        assertTrue(baseline > 0)
    }

    @Test
    fun withoutFollowsNoEventsAreRecorded() = runTest {
        seedBook("b1", addedAt = System.currentTimeMillis())
        val created = scanner.scan()
        assertEquals(0, created)
        assertTrue(updateRepository.events.value.isEmpty())
        // With no follows there is nothing to match; the baseline stays unset
        // so the first real scan still starts clean.
        assertNull(prefs.data.first()[KEY_UPDATE_BASELINE])
    }
}