// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.util

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.TimeoutCancellationException

/**
 * `runCatching` that respects coroutine cancellation (review remediation plan
 * rule 0.2, task F0.4; finding H16).
 *
 * [runCatching] catches every `Throwable`, `CancellationException` included.
 * A cancelled coroutine therefore runs the failure branch and keeps going
 * although its job is already cancelled. [catching] captures ordinary failures
 * and rethrows the caller's cancellation, so `cancel()` still stops the work.
 *
 * The function is inline with a non-suspending lambda, so it is called the
 * same way from suspending and from plain code; the block may suspend when the
 * call site is inside a coroutine.
 *
 * Rules, by exception class:
 * - `CancellationException` is rethrown: the caller's coroutine was cancelled
 *   (`Job.cancel`, a cancelled scope, a failed sibling).
 * - [TimeoutCancellationException] is captured as `Result.failure`. The usual
 *   source is a `withTimeout` nested INSIDE the block, and that timeout is a
 *   failure of the block, not a cancellation of the caller.
 * - Every other `Throwable` is captured, as with [runCatching].
 *
 * Known limit: the two cases are told apart by class only, because an inline
 * function callable from non-suspending code has no access to the caller's
 * coroutine context. A timeout of a `withTimeout` that WRAPS the call is
 * therefore also reported as a failure. The coroutine stays cancelled: the
 * next suspension point rethrows, so only the non-suspending fallback of that
 * one call site runs. Do not wrap [catching] in a `withTimeout` and rely on
 * the rethrow.
 */
inline fun <R> catching(block: () -> R): Result<R> = try {
    Result.success(block())
} catch (t: Throwable) {
    if (t is CancellationException && t !is TimeoutCancellationException) throw t
    Result.failure(t)
}
