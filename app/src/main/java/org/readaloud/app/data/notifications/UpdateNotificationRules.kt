// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.notifications

import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.UpdateDigest
import org.readaloud.app.domain.model.UpdateEvent

/**
 * Pure delivery rules for the updates summary notification (plan Task 15.3),
 * kept testable without the platform:
 *
 * - Per-type controls mute notification reasons, never feed rows: the feed
 *   keeps every event regardless of mute state.
 * - The master switch gates everything; with it off, nothing posts.
 * - Digest OFF posts as soon as a scan creates events; DAILY/WEEKLY defer
 *   the summary to the digest cadence (the scan stays silent).
 */
object UpdateNotificationRules {

    /** Events whose reason type is not muted. */
    fun eligible(events: List<UpdateEvent>, mutedTypes: List<String>): List<UpdateEvent> =
        events.filterNot { it.reasonType.name in mutedTypes }

    /**
     * The events a scan that just finished should post NOW (review
     * remediation F8.6/M42, review round: the pure decision the worker
     * executes). Only the scan's OWN created events are considered - an old
     * unseen event never triggers a post - muted types are dropped, and
     * DAILY/WEEKLY defer to the digest job. Empty result: post nothing.
     */
    fun toPostOnScan(created: List<UpdateEvent>, settings: AppSettings): List<UpdateEvent> {
        if (!settings.updateNotificationsEnabled) return emptyList()
        if (settings.updateDigest != UpdateDigest.OFF) return emptyList()
        return eligible(created, settings.mutedUpdateTypes)
    }

    /** Whether the digest worker posts now (cadence selected, something to say). */
    fun shouldPostDigest(
        notificationsEnabled: Boolean,
        digest: UpdateDigest,
        eligibleCount: Int,
    ): Boolean = notificationsEnabled && digest != UpdateDigest.OFF && eligibleCount > 0

    /** The digest period in ms for a cadence (H22); OFF never schedules one. */
    fun digestPeriodMs(digest: UpdateDigest): Long = when (digest) {
        UpdateDigest.WEEKLY -> 7L * 24 * 60 * 60 * 1000
        else -> 24L * 60 * 60 * 1000 // DAILY (OFF has no scheduled job anyway)
    }

    /**
     * Whether a digest run is due (H22): nothing delivered yet, or the
     * cadence period has elapsed since the last delivery. A run inside the
     * period (WorkManager's clock drifting early, a reschedule edge) is
     * skipped instead of posting twice.
     */
    fun isDigestDue(nowMs: Long, lastDigestAtMs: Long?, periodMs: Long): Boolean =
        lastDigestAtMs == null || nowMs - lastDigestAtMs >= periodMs

    /**
     * The initial delay for a FRESH digest enqueue (H22): the first run of a
     * newly created schedule must not land before the current period is
     * over - after [lastDigestAtMs] + [periodMs], or a full period from now
     * when nothing was ever delivered. The worker's own [isDigestDue] guard
     * stays as the second line of defence.
     */
    fun freshEnqueueDelayMs(nowMs: Long, lastDigestAtMs: Long?, periodMs: Long): Long =
        lastDigestAtMs?.let { maxOf(0L, it + periodMs - nowMs) } ?: periodMs

    // --- M49: the POST_NOTIFICATIONS permission decision (pure, JVM-tested) ---

    /**
     * What the UI does about the notification permission when the user
     * ENABLES update notifications. 13+ without the grant requests it with
     * the system dialog. Pre-13 there is no runtime request: the grant state
     * IS the system-settings notifications switch, so a blocked app is
     * offered the settings link at once - the same state the ON_RESUME
     * re-check shows (the Android 10-12 hint must not wait for the next
     * resume). Grant state comes from the notification manager
     * (`areNotificationsEnabled`), not from a permission check alone.
     */
    fun permissionActionOnEnable(sdkInt: Int, granted: Boolean): NotificationPermissionAction =
        when {
            granted -> NotificationPermissionAction.NONE
            sdkInt >= 33 -> NotificationPermissionAction.REQUEST
            // Pre-13: notifications are blocked in system settings and there
            // is nothing to request - show the hint right away.
            else -> NotificationPermissionAction.OFFER_SETTINGS
        }

    /**
     * What the UI does after the system dialog answered (or after returning
     * from the system settings): still ungranted on 13+ shows the hint with
     * the settings link; granted (or pre-13) needs nothing.
     */
    fun permissionActionAfterRequest(sdkInt: Int, granted: Boolean): NotificationPermissionAction =
        if (sdkInt >= 33 && !granted) {
            NotificationPermissionAction.OFFER_SETTINGS
        } else {
            NotificationPermissionAction.NONE
        }
}

/** The M49 permission step the settings UI takes for update notifications. */
enum class NotificationPermissionAction {
    /** Notifications can be posted (granted, or postable pre-13): no hint. */
    NONE,
    /** Launch the system POST_NOTIFICATIONS dialog (13+, ungranted). */
    REQUEST,
    /**
     * Notifications are blocked with nothing to request (pre-13, on enable)
     * or the dialog/settings answered no (13+): show the hint with the
     * settings link.
     */
    OFFER_SETTINGS,
}