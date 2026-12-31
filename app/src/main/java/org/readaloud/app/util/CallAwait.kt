// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.util

import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response

/**
 * Suspends until [Call.enqueue] completes and returns the response (review
 * remediation plan F0.4; the cancellable HTTP reads of F5.2 and F6.6 build on
 * it).
 *
 * - A network failure propagates as the [IOException] OkHttp reports.
 * - Cancelling the calling coroutine cancels the OkHttp call, which closes
 *   its socket immediately instead of leaving the request running until the
 *   read or call timeout.
 * - A response that arrives after the cancellation was sent is closed, so its
 *   connection is released.
 *
 * The response body is the caller's to close, exactly as with `execute()`.
 * Per-call timeouts are set by the caller with `call.timeout()`; this
 * function adds none.
 */
suspend fun Call.await(): Response {
    val call = this
    return suspendCancellableCoroutine { continuation ->
        call.enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(e)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    // If the coroutine was cancelled while the response was in
                    // flight, the continuation refuses the value and runs the
                    // handler instead of leaking the connection.
                    continuation.resume(response) { response.close() }
                }
            },
        )
        // Registered after enqueue: on a continuation that is already
        // cancelled the handler runs at once, so the call is cancelled in
        // either order.
        continuation.invokeOnCancellation { call.cancel() }
    }
}
