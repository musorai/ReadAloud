// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.testing

import android.Manifest
import android.os.Build
import androidx.test.rule.GrantPermissionRule
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * Grants POST_NOTIFICATIONS where the platform has it - API 33+ - and does
 * nothing below, where granting it is impossible.
 *
 * `GrantPermissionRule.grant(POST_NOTIFICATIONS)` throws
 * `SecurityException: Error granting runtime permission` on every API below
 * 33: the platform has no such permission to grant, the rule fails inside
 * its own statement, and EVERY test of the class fails before any body runs
 * (the D01 API 29 baseline: 127 failures, all this one exception). Below 33
 * the grant is also simply unnecessary - notifications need no runtime
 * permission there - so the no-op keeps the same tests running, ungranted
 * and unasked. Nothing about a test's assertions changes; on API 33+ this
 * IS a plain `GrantPermissionRule` (the delegate is built once and applied
 * exactly where the rule sat before): same grant, same statement semantics,
 * same rule ordering.
 *
 * Use it as the class-level `notificationPermission` rule wherever the
 * system permission dialog would otherwise cover the activity under test,
 * or the foreground service should keep its notification visible:
 *
 * ```
 * @get:Rule
 * val notificationPermission = NotificationPermissionRule()
 * ```
 */
class NotificationPermissionRule : TestRule {

    /** The real grant, built eagerly like `GrantPermissionRule.grant` would be. */
    private val delegate: TestRule = GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)

    override fun apply(base: Statement, description: Description): Statement =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            delegate.apply(base, description)
        } else {
            base
        }
}
