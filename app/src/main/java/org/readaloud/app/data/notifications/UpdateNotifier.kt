package org.readaloud.app.data.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import org.readaloud.app.MainActivity
import org.readaloud.app.R
import org.readaloud.app.domain.model.UpdateEvent
import org.readaloud.app.domain.repository.SettingsRepository

/**
 * Posts the updates summary notification (plan Task 15.3). Opt-in only, and
 * only with the runtime permission: with permission denied nothing posts and
 * the in-app feed remains the contract. The notification opens the app; the
 * feed itself lists every event regardless of mute state.
 */
@Singleton
class UpdateNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
) {

    suspend fun postSummary(eligible: List<UpdateEvent>) {
        if (eligible.isEmpty()) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            // Denied: the feed stays useful; nothing is posted.
            return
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
        runCatching {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        }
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