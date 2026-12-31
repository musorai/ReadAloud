// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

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
 * digest cadence decides between immediate and deferred summaries. F8.1/F8.6
 * (H22, M49) add the digest pacing and the permission decision.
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

    // --- H22: the digest worker's lastDigestAt pacing ---

    @Test
    fun digestPeriodFollowsTheCadence() {
        assertEquals(24L * 60 * 60 * 1000, UpdateNotificationRules.digestPeriodMs(UpdateDigest.DAILY))
        assertEquals(7L * 24 * 60 * 60 * 1000, UpdateNotificationRules.digestPeriodMs(UpdateDigest.WEEKLY))
    }

    @Test
    fun digestIsDueWhenNeverDeliveredOrPastThePeriod() {
        val day = UpdateNotificationRules.digestPeriodMs(UpdateDigest.DAILY)
        // Never delivered: due immediately.
        assertTrue(UpdateNotificationRules.isDigestDue(nowMs = 1_000, lastDigestAtMs = null, periodMs = day))
        // Exactly one period after the delivery: due (the period has elapsed).
        assertTrue(UpdateNotificationRules.isDigestDue(nowMs = 1_000 + day, lastDigestAtMs = 1_000L, periodMs = day))
        // Inside the period: skipped (H22 - no double post).
        assertFalse(UpdateNotificationRules.isDigestDue(nowMs = 1_000 + day - 1, lastDigestAtMs = 1_000L, periodMs = day))
    }

    @Test
    fun freshEnqueueDelayWaitsOutTheCurrentPeriod() {
        val day = UpdateNotificationRules.digestPeriodMs(UpdateDigest.DAILY)
        // Nothing delivered yet: a fresh schedule waits a full period.
        assertEquals(day, UpdateNotificationRules.freshEnqueueDelayMs(nowMs = 5_000, lastDigestAtMs = null, periodMs = day))
        // Delivered an hour ago: the first run waits out the rest of the day.
        val oneHour = 60L * 60 * 1000
        assertEquals(
            day - oneHour,
            UpdateNotificationRules.freshEnqueueDelayMs(nowMs = 5_000 + oneHour, lastDigestAtMs = 5_000L, periodMs = day),
        )
        // A stale marker (older than the period) never delays into the past.
        assertEquals(
            0L,
            UpdateNotificationRules.freshEnqueueDelayMs(nowMs = 5_000 + 2 * day, lastDigestAtMs = 5_000L, periodMs = day),
        )
    }

    // --- M49: the POST_NOTIFICATIONS permission decision ---

    @Test
    fun enablingRequestsThePermissionOn33PlusAndOffersSettingsWhenPre13Blocked() {
        assertEquals(
            NotificationPermissionAction.REQUEST,
            UpdateNotificationRules.permissionActionOnEnable(sdkInt = 33, granted = false),
        )
        // Granted already: nothing to ask.
        assertEquals(
            NotificationPermissionAction.NONE,
            UpdateNotificationRules.permissionActionOnEnable(sdkInt = 33, granted = true),
        )
        // Pre-13 there is no runtime request: blocked notifications mean the
        // system-settings switch is off, so the hint shows immediately (the
        // same state the ON_RESUME re-check reports).
        assertEquals(
            NotificationPermissionAction.OFFER_SETTINGS,
            UpdateNotificationRules.permissionActionOnEnable(sdkInt = 29, granted = false),
        )
        assertEquals(
            NotificationPermissionAction.NONE,
            UpdateNotificationRules.permissionActionOnEnable(sdkInt = 30, granted = true),
        )
    }

    @Test
    fun deniedRequestOffersTheSettingsLinkOn33PlusOnly() {
        assertEquals(
            NotificationPermissionAction.OFFER_SETTINGS,
            UpdateNotificationRules.permissionActionAfterRequest(sdkInt = 34, granted = false),
        )
        // The dialog (or settings) granted: no hint.
        assertEquals(
            NotificationPermissionAction.NONE,
            UpdateNotificationRules.permissionActionAfterRequest(sdkInt = 34, granted = true),
        )
        // Pre-13: notifications are always on; no hint and no link.
        assertEquals(
            NotificationPermissionAction.NONE,
            UpdateNotificationRules.permissionActionAfterRequest(sdkInt = 30, granted = false),
        )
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
