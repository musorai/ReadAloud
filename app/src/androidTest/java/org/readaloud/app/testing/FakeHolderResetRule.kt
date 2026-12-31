// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.testing

import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * Resets the fakes BEFORE other rules' statements run - most importantly
 * before [WorkManagerTestRule] installs its fresh WorkManager instance.
 *
 * Ordering: JUnit applies rules lowest order first, so the lowest-ordered
 * rule's statement runs FIRST, and every `@Before` runs inside all of them.
 * A plain `@Before` reset therefore runs AFTER the WorkManager rule's
 * install and leaves a millisecond window in which a reschedule coroutine
 * left over from an earlier class can land in the fresh WorkManager
 * database; this rule cancels and joins that scope ahead of the install
 * (review follow-up on UpdateDigestSchedulerTest).
 *
 * Use it with an order LOWER than the WorkManager rule's:
 *
 * ```
 * @get:Rule(order = 0) val hiltRule = HiltAndroidRule(this)
 * @get:Rule(order = 1) val resetBeforeWorkManager = FakeHolderResetRule()
 * @get:Rule(order = 2) val workManagerRule = WorkManagerTestRule()
 * ```
 */
class FakeHolderResetRule : TestRule {

    override fun apply(base: Statement, description: Description): Statement =
        object : Statement() {
            override fun evaluate() {
                FakeHolder.reset()
                base.evaluate()
            }
        }
}
