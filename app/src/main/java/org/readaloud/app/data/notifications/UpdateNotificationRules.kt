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
     * ENABLES update notifications. Pre-13 the permission is granted at
     * install; 13+ without the grant requests it with the system dialog.
     */
    fun permissionActionOnEnable(sdkInt: Int, granted: Boolean): NotificationPermissionAction =
        if (sdkInt >= 33 && !granted) {
            NotificationPermissionAction.REQUEST
        } else {
            NotificationPermissionAction.NONE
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
    /** Nothing to do: granted, or the decision belongs to a pre-13 install. */
    NONE,
    /** Launch the system POST_NOTIFICATIONS dialog. */
    REQUEST,
    /** The dialog (or settings) said no: show the hint with the settings link. */
    OFFER_SETTINGS,
}