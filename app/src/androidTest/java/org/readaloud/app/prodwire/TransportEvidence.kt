// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.prodwire

import java.io.IOException
import java.util.Collections
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import okhttp3.mockwebserver.RecordedRequest

/**
 * The ReadAloud User-Agent the production API-qualified client puts on every
 * request (NetworkModule.USER_AGENT - duplicated here as the ledger's
 * expected value on purpose: if production changes its UA contract, the
 * ledger below MUST start failing until the expectation is re-pinned).
 */
const val PRODUCTION_USER_AGENT = "ReadAloud/0.1 (personal audiobook app)"

/**
 * The narrow identity a transport record is reconciled on: the outbound
 * destination, the method and the encoded path. Query parameters are NOT
 * part of the identity - they are compared between the paired collectors
 * and against the ledger entry's exact profile field-by-field, so a request
 * with the right path but the wrong payload is reported as a field
 * violation, never silently consumed.
 */
data class RequestIdentity(
    val destination: String,
    val method: String,
    val encodedPath: String,
) {
    override fun toString() = "$method $destination$encodedPath"
}

/**
 * One wire request observed IN-APP.
 *
 * SCOPE (deliberately narrow, never overclaimed): this record exists only
 * for requests that produced a COMPLETED response chain (the call returned
 * a response). A failed attempt - connect failure, timeout, disconnect
 * after the request was sent - has no response to read hops from and is
 * never claimed as a hop; OkHttp route recovery and the app-level
 * RetryInterceptor can deliver several attempts to the server while the
 * completed chain records only the attempt that produced the final
 * response. Unpaired server-side evidence of such attempts fails the
 * reconciliation (BYPASSED_ON_SERVER - fail closed) instead of being
 * silently accepted or misclaimed.
 *
 * Capture minimization: [queryFields] retains ONLY the ledger's pinned
 * field names (the collector is constructed with that allowlist), and for
 * those names EVERY value in wire order
 * ([okhttp3.HttpUrl.queryParameterValues]): repeated parameters stay
 * repeats and a bare parameter (no `=`) stays a null value, so
 * `title=ok&title=changed` can never masquerade as `title=ok`. Unpinned
 * query values are dropped at capture and never retained in any evidence
 * record. (The debug build's BASIC HttpLoggingInterceptor may still PRINT
 * request lines with the synthetic loopback URLs in logcat - minimization
 * governs the retained evidence records, not debug logs.)
 */
data class WireHop(
    val identity: RequestIdentity,
    /** Only the allowlisted (pinned) query names the wire carried, mapped
     *  to EVERY value in wire order (repeats repeated, bare = null). An
     *  absent pinned name is an absent key - a missing pinned field is
     *  detectable. */
    val queryFields: Map<String, List<String?>>,
    /** The wire User-Agent header value, or null when the hop carried none. */
    val userAgent: String?,
    /** The HTTP status this hop answered with. */
    val responseCode: Int,
)

/**
 * One request observed by the INDEPENDENT side: the controlled server's own
 * record of what the device sent to it - including attempts that never
 * produced a completed in-app response (retries, failed attempts). The same
 * capture minimization as [WireHop] applies to [queryFields].
 */
data class ServerObservation(
    val identity: RequestIdentity,
    /** Only the allowlisted (pinned) query names the wire carried, mapped
     *  to EVERY value in wire order (repeats repeated, bare = null). */
    val queryFields: Map<String, List<String?>>,
    /** The wire User-Agent header value, or null when none was sent. */
    val userAgent: String?,
)

/**
 * One narrow expected request in the evidence ledger. The retained query
 * profile is EXACT: [requiredQueryFields] pins the names and their FULL
 * value sequences (planned values are singletons) that may be carried - a
 * retained name outside the profile, or a pinned name with any other value
 * sequence (repeats, bare nulls, different values - on either collector)
 * is a violation, which is what enforces e.g. a redirect entry's empty
 * query even when both collectors agree on the extra fields. A ledger
 * entry with no observed request is itself a violation - an unobserved
 * path must never be reported as covered.
 */
data class LedgerEntry(
    val identity: RequestIdentity,
    /** Query name -> the exact required value sequence (planned values
     *  are singletons); the EXACT retained query profile (nothing beyond
     *  these names may be carried). */
    val requiredQueryFields: Map<String, List<String>> = emptyMap(),
    /** Exact required User-Agent value; null = the field is not pinned. */
    val requiredUserAgent: String? = null,
)

/** Why reconciliation failed. Every kind must be individually provable. */
enum class TransportViolationKind {
    /** The server received device activity no in-app record accounts for
     *  (a bypassed path, or an attempt with no completed response chain -
     *  fail closed, never silently accepted). */
    BYPASSED_ON_SERVER,

    /** The in-app transport recorded a hop the server never received. */
    UNDELIVERED_IN_APP,

    /** A wire request no ledger entry accounts for. */
    UNEXPECTED_REQUEST,

    /** A ledgered request failed one of its required-field checks. */
    MISSING_REQUIRED_FIELD,

    /** A ledger entry's request was never observed - unproven coverage. */
    MISSING_LEDGER_ENTRY,

    /** Matched calls whose relative order differs between the collectors. */
    SEQUENCE_MISMATCH,

    /** Two paired records (in-app and server) disagree on a retained field
     *  value - checked regardless of what the ledger pins. */
    COLLECTOR_DISAGREEMENT,

    /** A retained query field carried beyond the ledger entry's exact
     *  profile (e.g. a query echoed onto a redirect hop). */
    UNEXPECTED_QUERY_FIELD,
}

data class TransportViolation(
    val kind: TransportViolationKind,
    val detail: String,
) {
    override fun toString() = "$kind: $detail"
}

/**
 * Reconciles the three independent records of the same outbound traffic:
 * the in-app transport observation ([inAppHops]), the controlled server's
 * own record of device activity ([serverObservations]) and the evidence
 * ledger ([ledger]). Returns every violation; an empty list means the
 * observed traffic, the ledger and the server agree exactly.
 *
 * PAIRING IS BY IDENTITY, INDEPENDENT OF POSITION: each server observation
 * matches the in-app hop with the same identity (consumed, first match).
 * An extra server path interleaved between genuine calls is therefore
 * attributed to exactly that bypass - a legitimate call after it is never
 * shifted into a false BYPASSED_ON_SERVER. Extras on either side become
 * BYPASSED_ON_SERVER / UNDELIVERED_IN_APP. Duplicate identities are
 * consumed one-to-one, so two identical requests need two ledger entries.
 *
 * THEN the matched pairs' RELATIVE ORDER must agree: when the in-app
 * transport recorded call A before call B, the server must have received A
 * before B - a reordered server record is a SEQUENCE_MISMATCH naming both
 * calls (decisive against identity-multiset matching, which would
 * reconcile a swap cleanly).
 *
 * PAIRED FIELDS ARE COMPARED REGARDLESS OF THE LEDGER: every matched pair's
 * retained query fields and User-Agent must agree between the two
 * collectors (COLLECTOR_DISAGREEMENT), and each matched pair is checked
 * against its ledger entry's EXACT retained profile on BOTH sides - a
 * pinned field missing or differing is MISSING_REQUIRED_FIELD; a retained
 * field beyond the profile (even when both collectors agree on it) is
 * UNEXPECTED_QUERY_FIELD.
 *
 * Ledger accounting stays greedy first-match on identity, entries consumed.
 */
object TransportReconciler {

    fun reconcile(
        ledger: List<LedgerEntry>,
        inAppHops: List<WireHop>,
        serverObservations: List<ServerObservation>,
    ): List<TransportViolation> {
        val violations = mutableListOf<TransportViolation>()

        // 1) Order-independent identity matching (one-to-one, consumed):
        //    an interleaved extra server path is attributed to itself, and
        //    the calls around it keep their correct pairing.
        val hopOfObservation = IntArray(serverObservations.size) { -1 }
        val hopConsumed = BooleanArray(inAppHops.size)
        for ((oi, observation) in serverObservations.withIndex()) {
            val hi = inAppHops.indices.firstOrNull { candidate ->
                !hopConsumed[candidate] && inAppHops[candidate].identity == observation.identity
            }
            if (hi == null) {
                violations += TransportViolation(
                    TransportViolationKind.BYPASSED_ON_SERVER,
                    "the controlled server received ${observation.identity} but no " +
                        "in-app transport record accounts for it",
                )
            } else {
                hopConsumed[hi] = true
                hopOfObservation[oi] = hi
            }
        }
        for ((hi, hop) in inAppHops.withIndex()) {
            if (!hopConsumed[hi]) {
                violations += TransportViolation(
                    TransportViolationKind.UNDELIVERED_IN_APP,
                    "the in-app transport recorded ${hop.identity} " +
                        "(HTTP ${hop.responseCode}) but the controlled server " +
                        "never received it",
                )
            }
        }

        // 2) Relative order of the MATCHED pairs: the in-app sequence order
        //    must agree with the server sequence order.
        val matchedByHopOrder = serverObservations.withIndex()
            .mapNotNull { (oi, _) ->
                hopOfObservation[oi].takeIf { it >= 0 }?.let { Triple(it, oi, inAppHops[it]) }
            }
            .sortedBy { it.first }
        for ((previous, current) in matchedByHopOrder.zipWithNext()) {
            if (current.second < previous.second) {
                violations += TransportViolation(
                    TransportViolationKind.SEQUENCE_MISMATCH,
                    "the in-app transport recorded ${current.third.identity} after " +
                        "${previous.third.identity} but the server received " +
                        "${current.third.identity} before ${previous.third.identity}",
                )
            }
        }

        // 3) Paired fields must agree between collectors, regardless of the
        //    ledger (the retained allowlist is the same on both sides).
        for ((oi, observation) in serverObservations.withIndex()) {
            val hi = hopOfObservation[oi]
            if (hi < 0) continue
            val hop = inAppHops[hi]
            for (field in hop.queryFields.keys + observation.queryFields.keys) {
                val inApp = hop.queryFields[field]
                val server = observation.queryFields[field]
                if (inApp != server) {
                    violations += TransportViolation(
                        TransportViolationKind.COLLECTOR_DISAGREEMENT,
                        "paired records disagree on query field '$field' for " +
                            "${observation.identity}: the in-app transport recorded " +
                            "'$inApp' but the server received '$server'",
                    )
                }
            }
            if (hop.userAgent != observation.userAgent) {
                violations += TransportViolation(
                    TransportViolationKind.COLLECTOR_DISAGREEMENT,
                    "paired records disagree on User-Agent for ${observation.identity}: " +
                        "the in-app transport recorded '${hop.userAgent}' but the server " +
                        "received '${observation.userAgent}'",
                )
            }
        }

        // 4) Ledger accounting (greedy first-match on identity, consumed),
        //    then the entry's exact retained profile on BOTH collectors.
        val consumedEntries = BooleanArray(ledger.size)
        for ((index, observation) in serverObservations.withIndex()) {
            val match = ledger.withIndex()
                .firstOrNull { (i, entry) -> !consumedEntries[i] && entry.identity == observation.identity }
            if (match == null) {
                violations += TransportViolation(
                    TransportViolationKind.UNEXPECTED_REQUEST,
                    "no ledger entry accounts for ${observation.identity}",
                )
                continue
            }
            consumedEntries[match.index] = true
            val entry = match.value
            checkFields(violations, entry, "server-side record", observation.queryFields, observation.userAgent)
            val hi = hopOfObservation[index]
            if (hi >= 0) {
                val hop = inAppHops[hi]
                checkFields(violations, entry, "in-app transport record", hop.queryFields, hop.userAgent)
            }
        }
        for ((i, entry) in ledger.withIndex()) {
            if (!consumedEntries[i]) {
                violations += TransportViolation(
                    TransportViolationKind.MISSING_LEDGER_ENTRY,
                    "ledger entry ${entry.identity} was never observed on the controlled server",
                )
            }
        }
        return violations
    }

    /** Checks ONE collector's record against the ledger entry: required
     *  names present with the pinned VALUE SEQUENCES (exact singleton
     *  plans, repeats kept, bare nulls kept), and nothing beyond the exact
     *  retained profile; every failure names the collector side. */
    private fun checkFields(
        violations: MutableList<TransportViolation>,
        entry: LedgerEntry,
        side: String,
        queryFields: Map<String, List<String?>>,
        userAgent: String?,
    ) {
        for ((field, expectedSequence) in entry.requiredQueryFields) {
            val actualSequence = queryFields[field]
            if (actualSequence != expectedSequence) {
                violations += TransportViolation(
                    TransportViolationKind.MISSING_REQUIRED_FIELD,
                    "$side for ${entry.identity} requires query field '$field' = " +
                        "$expectedSequence but it carried $actualSequence",
                )
            }
        }
        for (field in queryFields.keys - entry.requiredQueryFields.keys) {
            violations += TransportViolation(
                TransportViolationKind.UNEXPECTED_QUERY_FIELD,
                "$side for ${entry.identity} carries query field '$field' = " +
                    "${queryFields[field]} beyond the entry's exact query profile",
            )
        }
        val requiredAgent = entry.requiredUserAgent
        if (requiredAgent != null && userAgent != requiredAgent) {
            violations += TransportViolation(
                TransportViolationKind.MISSING_REQUIRED_FIELD,
                "$side for ${entry.identity} requires User-Agent '$requiredAgent' " +
                    "but it carried '$userAgent'",
            )
        }
    }
}

/**
 * The in-app transport observation point of this slice: a wrapper AROUND the
 * production call factory that records every wire hop of COMPLETED response
 * chains returned by the production client, then delegates everything else
 * unchanged. The production factory and client execute every call - only
 * recording is added, and only inside the prodwire test source set. Failed
 * attempts produce no record here (no response chain to read); their
 * server-side evidence fails the reconciliation closed.
 *
 * CAPTURE MINIMIZATION: [retainedQueryFields] is the ledger's pinned field
 * allowlist; query values outside it are dropped here and never retained in
 * any record (decisive control in the test suite). The debug build's BASIC
 * request logging may still print the synthetic loopback URLs - the
 * minimization governs retained evidence records only.
 *
 * A call that does NOT cross this wrapper (as Coil, a worker or any other
 * future-unhooked path would) produces no in-app record; the controlled
 * server still sees its bytes, and [TransportReconciler] reports exactly
 * that as [TransportViolationKind.BYPASSED_ON_SERVER].
 */
class ObservingCallFactory(
    private val delegate: Call.Factory,
    private val retainedQueryFields: Set<String>,
) : Call.Factory {

    private val hops = Collections.synchronizedList(mutableListOf<WireHop>())

    /** Snapshot of every wire hop recorded so far, chronologically. */
    val wireHops: List<WireHop> get() = synchronized(hops) { hops.toList() }

    override fun newCall(request: Request): Call = ObservedCall(delegate.newCall(request), this)

    /**
     * Flattens one finished response into its chronological wire hops: the
     * final response first in the OkHttp chain, redirects attached as
     * [Response.priorResponse] - each hop's `request` is the request that
     * reached the wire for that hop, including every interceptor's edits.
     */
    internal fun record(response: Response) {
        val chronological = generateSequence(response) { it.priorResponse }
            .toList()
            .asReversed()
        synchronized(hops) {
            for (hop in chronological) {
                val url = hop.request.url
                hops += WireHop(
                    identity = RequestIdentity(
                        destination = "${url.scheme}://${url.host}:${url.port}",
                        method = hop.request.method,
                        encodedPath = url.encodedPath,
                    ),
                    queryFields = retainOnly(url),
                    userAgent = hop.request.header("User-Agent"),
                    responseCode = hop.code,
                )
            }
        }
    }

    /** Retains ONLY the allowlisted names, mapped to EVERY value in wire
     *  order (repeats kept, bare parameter = null); a pinned name the wire
     *  did not carry is an absent key, and everything outside the
     *  allowlist is dropped. */
    private fun retainOnly(url: HttpUrl): Map<String, List<String?>> =
        retainedQueryFields.mapNotNull { name ->
            url.queryParameterValues(name).takeIf { it.isNotEmpty() }?.let { name to it }
        }.toMap()
}

/** Delegating call that records the finished response's hop chain. */
private class ObservedCall(
    private val delegate: Call,
    private val factory: ObservingCallFactory,
) : Call by delegate {

    override fun execute(): Response {
        val response = delegate.execute()
        factory.record(response)
        return response
    }

    // Retrofit's suspend functions drive calls through enqueue, so the
    // async path records before the caller's continuation resumes.
    override fun enqueue(responseCallback: Callback) {
        delegate.enqueue(
            object : Callback {
                override fun onResponse(call: Call, response: Response) {
                    factory.record(response)
                    responseCallback.onResponse(call, response)
                }

                override fun onFailure(call: Call, e: IOException) {
                    responseCallback.onFailure(call, e)
                }
            },
        )
    }
}

/**
 * The controlled server's side of the record: derives the narrow observation
 * from what actually arrived on the socket, retaining ONLY [retainedQueryFields]
 * (the ledger's pinned allowlist - unpinned values are never retained).
 * Loopback cleartext is the controlled substrate the shipped network security
 * config documents for exactly this purpose; no production TLS policy is
 * touched.
 */
fun RecordedRequest.toServerObservation(retainedQueryFields: Set<String>): ServerObservation {
    val host = headers["Host"]
        ?: error("controlled-server request without a Host header: $requestLine")
    val url: HttpUrl = ("http://$host" + path.orEmpty()).toHttpUrl()
    return ServerObservation(
        identity = RequestIdentity(
            destination = "http://${url.host}:${url.port}",
            method = method.orEmpty(),
            encodedPath = url.encodedPath,
        ),
        queryFields = retainedQueryFields.mapNotNull { name ->
            url.queryParameterValues(name).takeIf { it.isNotEmpty() }?.let { name to it }
        }.toMap(),
        userAgent = headers["User-Agent"],
    )
}
