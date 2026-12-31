// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import org.readaloud.app.MainActivity
import org.readaloud.app.R
import org.readaloud.app.domain.model.UpdateEvent
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.util.catching

/**
 * Posts the updates summary notification (plan Task 15.3). Opt-in only, and
 * only with the runtime permission: with permission denied nothing posts and
 * the in-app feed remains the contract. The notification opens the app; the
 * feed itself lists every event regardless of mute state.
 *
 * [postSummary] returns true ONLY after the notification was actually
 * posted - a denied permission or a failed notify returns false, so the
 * caller (the digest worker) does not advance its delivery marker. The
 * permission decision is the injected [NotificationPermission] seam (F8.1
 * review: tests drive it with a pinned fake instead of revoking the device
 * permission, which would kill the app process).
 */
@Singleton
class UpdateNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val notificationPermission: NotificationPermission,
) {

    suspend fun postSummary(eligible: List<UpdateEvent>): Boolean {
        if (eligible.isEmpty()) return false
        if (!notificationPermission.canPost()) {
            // Denied or blocked in system settings: the feed stays useful,
            // nothing is posted - and the delivery marker must not advance
            // for a summary the listener never saw.
            return false
        }
        ensureChannel()
        val title = context.getString(R.string.notification_updates_title)
        val text = context.resources.getQuantityString(
            R.plurals.notification_updates_count,
            eligible.size,
            eligible.size,
        )
        val intent = Intent(context, MainActivity::class.java)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.readaloud_brand_mark)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(context, 0, intent, flags))
            .build()
        // The permission decision is the seam above: canPost() checked the
        // POST_NOTIFICATIONS grant and the system-settings switch, so the
        // lint-visible check happens there, not inline here.
        @android.annotation.SuppressLint("MissingPermission")
        val posted = catching {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
            true
        }.getOrDefault(false)
        return posted
    }

    private fun ensureChannel() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.notification_channel_updates),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ),
            )
        }
    }

    companion object {
        const val CHANNEL_ID = "updates"
        const val NOTIFICATION_ID = 1001
    }
}