// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.util

import java.util.concurrent.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `catching` contract (review remediation plan rule 0.2, task F0.4): the
 * caller's cancellation is rethrown, a timeout nested INSIDE the block is an
 * ordinary failure, and so is every other error.
 */
class CatchingTest {

    private fun parse(text: String): Int = catching { text.toInt() }.getOrDefault(-1)

    @Test
    fun successIsReturned() {
        assertEquals(3, catching { 1 + 2 }.getOrThrow())
    }

    @Test
    fun ordinaryErrorsAreCapturedLikeRunCatching() {
        val failure = catching { "nope".toInt() }
        assertTrue(failure.isFailure)
        assertTrue(failure.exceptionOrNull() is NumberFormatException)
        // Callable from plain, non-suspending code.
        assertEquals(-1, parse("nope"))
        assertEquals(42, parse("42"))
    }

    @Test
    fun aCancellationExceptionThrownInPlainCodeIsRethrown() {
        // Not a coroutine cancellation, but the class rule holds everywhere:
        // a CancellationException never becomes a Result.
        assertThrows(CancellationException::class.java) {
            catching<Int> { throw CancellationException("stop") }
        }
    }

    @Test
    fun callerCancellationIsRethrownWithItsOwnReason() = runTest {
        var rethrown: CancellationException? = null
        var ranAfterCatching = false
        val job = launch {
            try {
                catching { awaitCancellation() }
            } catch (e: CancellationException) {
                rethrown = e
                throw e
            }
            // Unreachable while the job is cancelled: the failure branch is skipped.
            ranAfterCatching = true
        }
        runCurrent()
        job.cancel(CancellationException("stop"))

        job.join()

        assertEquals("stop", rethrown?.message)
        assertFalse("a cancelled coroutine must not continue past catching", ranAfterCatching)
        assertTrue(job.isCancelled)
    }

    @Test
    fun cancellationInsideANestedTimeoutThatHasNotExpiredIsRethrown() = runTest {
        // The withTimeout below is not what fired: the OUTER job was cancelled
        // first, so this is the caller's cancellation, not a nested timeout.
        var ranAfterCatching = false
        val job = launch {
            catching { withTimeout(60_000) { awaitCancellation() } }
            ranAfterCatching = true
        }
        runCurrent()
        job.cancelAndJoin()

        assertFalse(ranAfterCatching)
        assertTrue(job.isCancelled)
    }

    @Test
    fun nestedTimeoutIsCapturedAsAFailureAndTheCallerContinues() = runTest {
        val outcome = async {
            val result = catching { withTimeout(100) { delay(10_000) } }
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull() is TimeoutCancellationException)
            "continued"
        }

        assertEquals("continued", outcome.await())
    }

    /**
     * The documented limit of the class-only distinction: a `withTimeout`
     * that WRAPS the call is also reported as a failure. The coroutine is
     * still cancelled - its next suspension point rethrows - so only the
     * non-suspending fallback of this call site runs.
     */
    @Test
    fun aTimeoutOfAnOuterWithTimeoutIsAFailureAndStillEndsTheCaller() = runTest {
        val sawFailure = CompletableDeferred<Boolean>()
        var ranPastTheNextSuspension = false
        val outcome = async {
            withTimeout(100) {
                val result = catching { delay(10_000) }
                sawFailure.complete(result.exceptionOrNull() is TimeoutCancellationException)
                delay(10_000)
                ranPastTheNextSuspension = true
            }
        }

        val fromAwait = try {
            outcome.await()
            null
        } catch (e: TimeoutCancellationException) {
            e
        }

        assertNotNull("the outer timeout still cancels the coroutine", fromAwait)
        assertTrue(sawFailure.await())
        assertFalse(ranPastTheNextSuspension)
    }
}
