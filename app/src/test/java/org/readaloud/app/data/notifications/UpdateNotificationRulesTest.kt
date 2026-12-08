package org.readaloud.app.data.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.UpdateDigest
import org.readaloud.app.domain.model.UpdateEvent

/**
 * Task 15.3 delivery rules, pure: per-type mutes affect notifications only
 * (the feed keeps every event), the master switch gates everything, and the
 * digest cadence decides between immediate and deferred summaries.
 */
class UpdateNotificationRulesTest {

    private fun event(type: FollowEntityType) = UpdateEvent(
        id = "LIBRIVOX:b:${type.name}",
        bookSource = BookSource.LIBRIVOX,
        bookId = "b",
        title = "t",
        author = null,
        reasonType = type,
        reasonLabel = "label",
        createdAt = 1L,
        seen = false,
        dismissed = false,
    )

    @Test
    fun mutedTypesAreFilteredFromNotifications() {
        val events = listOf(
            event(FollowEntityType.AUTHOR),
            event(FollowEntityType.GENRE),
            event(FollowEntityType.SERIES),
        )
        val eligible = UpdateNotificationRules.eligible(events, listOf("GENRE"))
        assertEquals(
            listOf(FollowEntityType.AUTHOR, FollowEntityType.SERIES),
            eligible.map { it.reasonType },
        )
    }

    @Test
    fun emptyMutesKeepEverything() {
        val events = listOf(event(FollowEntityType.AUTHOR), event(FollowEntityType.NARRATOR))
        assertEquals(2, UpdateNotificationRules.eligible(events, emptyList()).size)
    }

    @Test
    fun scanPostsImmediatelyOnlyWhenDigestOff() {
        assertTrue(UpdateNotificationRules.shouldPostOnScan(true, UpdateDigest.OFF, 3))
        assertFalse(UpdateNotificationRules.shouldPostOnScan(false, UpdateDigest.OFF, 3))
        assertFalse(UpdateNotificationRules.shouldPostOnScan(true, UpdateDigest.DAILY, 3))
        assertFalse(UpdateNotificationRules.shouldPostOnScan(true, UpdateDigest.WEEKLY, 3))
        assertFalse(UpdateNotificationRules.shouldPostOnScan(true, UpdateDigest.OFF, 0))
    }

    @Test
    fun digestPostsOnlyOnCadenceWithSomethingToSay() {
        assertTrue(UpdateNotificationRules.shouldPostDigest(true, UpdateDigest.DAILY, 2))
        assertTrue(UpdateNotificationRules.shouldPostDigest(true, UpdateDigest.WEEKLY, 1))
        assertFalse(UpdateNotificationRules.shouldPostDigest(true, UpdateDigest.OFF, 2))
        assertFalse(UpdateNotificationRules.shouldPostDigest(false, UpdateDigest.DAILY, 2))
        assertFalse(UpdateNotificationRules.shouldPostDigest(true, UpdateDigest.DAILY, 0))
    }

    @Test
    fun storedDigestParsesLeniently() {
        assertEquals(UpdateDigest.DAILY, UpdateDigest.fromStored("DAILY"))
        assertEquals(UpdateDigest.OFF, UpdateDigest.fromStored("nonsense"))
        assertEquals(UpdateDigest.OFF, UpdateDigest.fromStored(null))
    }

    // --- toPostOnScan: the pure F8.6/M42 decision (F8 review round) ---

    private val settings = AppSettings(
        updateNotificationsEnabled = true,
        updateDigest = UpdateDigest.OFF,
    )

    @Test
    fun postsOnlyTheEventsTheScanCreated() {
        // M42: the decision sees ONLY the scan's created events. An old
        // unseen event cannot appear in the input, so it can never post:
        // the worker no longer re-queries the whole feed.
        val created = listOf(event(FollowEntityType.AUTHOR))
        assertEquals(
            listOf(FollowEntityType.AUTHOR),
            UpdateNotificationRules.toPostOnScan(created, settings).map { it.reasonType },
        )
    }

    @Test
    fun toPostOnScanDropsMutedTypes() {
        val created = listOf(
            event(FollowEntityType.AUTHOR),
            event(FollowEntityType.GENRE),
        )
        val eligible = UpdateNotificationRules.toPostOnScan(
            created,
            settings.copy(mutedUpdateTypes = listOf("GENRE")),
        )
        assertEquals(listOf(FollowEntityType.AUTHOR), eligible.map { it.reasonType })
    }

    @Test
    fun toPostOnScanStaysSilentOnADigestCadence() {
        val created = listOf(event(FollowEntityType.NARRATOR), event(FollowEntityType.AUTHOR))
        assertTrue(
            UpdateNotificationRules
                .toPostOnScan(created, settings.copy(updateDigest = UpdateDigest.DAILY))
                .isEmpty(),
        )
        assertTrue(
            UpdateNotificationRules
                .toPostOnScan(created, settings.copy(updateDigest = UpdateDigest.WEEKLY))
                .isEmpty(),
        )
    }

    @Test
    fun toPostOnScanStaysSilentWhenTheMasterSwitchIsOff() {
        val created = listOf(event(FollowEntityType.AUTHOR))
        assertTrue(
            UpdateNotificationRules
                .toPostOnScan(created, settings.copy(updateNotificationsEnabled = false))
                .isEmpty(),
        )
    }

    @Test
    fun toPostOnScanNeverInventsEventsFromAnEmptyScan() {
        assertTrue(UpdateNotificationRules.toPostOnScan(emptyList(), settings).isEmpty())
    }
}