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

    /** Whether a scan that just created [created] events posts immediately. */
    fun shouldPostOnScan(
        notificationsEnabled: Boolean,
        digest: UpdateDigest,
        created: Int,
    ): Boolean = notificationsEnabled && digest == UpdateDigest.OFF && created > 0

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
}