package org.readaloud.app.data.notifications

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Whether the app may post notifications right now. The decision lives
 * behind this small seam so the digest delivery (and everything that trusts
 * it - the delivery marker) can be driven by tests without touching the
 * device's permission state: revoking a granted runtime permission makes
 * the system kill the app process, which takes an in-process instrumentation
 * down with it (F8.1 review).
 */
interface NotificationPermission {

    /** True when a notification may be posted and seen by the listener. */
    fun canPost(): Boolean
}

/**
 * The production decision, exactly what [UpdateNotifier] checked inline
 * before: the POST_NOTIFICATIONS runtime permission on API 33+, AND
 * [NotificationManagerCompat.areNotificationsEnabled] - the Android 10-12
 * system-settings switch, which on 13+ is also false when the listener
 * turned the app's notifications off while the permission stayed granted.
 */
@Singleton
class AndroidNotificationPermission @Inject constructor(
    @ApplicationContext private val context: Context,
) : NotificationPermission {

    override fun canPost(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }
}
