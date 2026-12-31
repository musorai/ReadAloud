// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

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
 * before. Pre-13 it is IDENTICAL to the old behavior: there is no runtime
 * request, so [NotificationManagerCompat.areNotificationsEnabled] - the
 * system-settings notifications switch - decides alone. On 13+ it is
 * EQUIVALENT to the POST_NOTIFICATIONS runtime check: the system toggle
 * grants and revokes that permission, so the switch and the grant move
 * together.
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
