// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.prodwire

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dagger.hilt.android.EntryPointAccessors
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.data.remote.librivox.LibriVoxApi
import org.readaloud.app.di.TransportObservationGraph
import retrofit2.Retrofit
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import okhttp3.MediaType.Companion.toMediaType

/**
 * D01.3 transport evidence, first bounded slice: a CONTROLLED catalogue
 * request and redirect through the REAL production transport, plus the
 * unexpected/unaccounted negatives and the reconciliation red controls, per
 * DISCOVERY_SINGLE_RELEASE_E2E ("Trigger catalogue, enrichment, image,
 * redirect and background requests separately and fail if any bypass
 * observation") and the D01 production target ("Replace only endpoint
 * boundaries with controlled services ... reconcile with device-level
 * outbound observation to fail on unaccounted traffic").
 *
 * What is production here: the observed call factory is the PRODUCTION
 * singleton out of the running graph - the debug-source-set
 * [TransportObservationGraph] entry point (accessors woven only into the
 * debug variant's component; every binding and provider is the unchanged
 * production one), and every call is executed by that factory's real client
 * chain (retry, ReadAloud User-Agent, per-call timeout, the client's real
 * redirect policy). What is fixture here: the Retrofit INSTANCE is
 * test-constructed - it wraps the production factory with the production
 * [Json] and the REAL LibriVox API declaration, but its BASE URL is the
 * loopback fixture server, so the production Retrofit singletons themselves
 * are never re-pointed. No public source is contacted, no TLS or credential
 * policy is touched.
 *
 * Evidence status: compile-verified and host-verified (a JVM replay drives
 * the same fixture routes through a real MockWebServer against the real
 * reconciler, including the interleaved bypass, redirect-profile and
 * fail-closed scenarios); the device run is PENDING - the production route
 * is executed by the coordinator, and these cases have no device pass
 * recorded yet. The wider device-level outbound observation (failing on
 * traffic outside the controlled windows entirely) is UNIMPLEMENTED - no
 * code exists for it in this slice; the BYPASSED_ON_SERVER detection here
 * is scoped to the controlled loopback server's window only.
 *
 * Response-chain scope (precise): the in-app collector records the hops of
 * COMPLETED response chains only. A failed attempt (e.g. the fixture
 * disconnecting after the request was recorded) has no response to read and
 * is never claimed as a hop; the production retry contract delivers several
 * attempts to the server while only the final one can complete - so
 * unpaired server-side attempts FAIL the reconciliation closed
 * (BYPASSED_ON_SERVER / MISSING_LEDGER_ENTRY), which the failure control
 * proves; no universal hop claim is made.
 *
 * Capture minimization: collectors retain ONLY the ledger's pinned query
 * fields ([PINNED_QUERY_FIELDS]); unpinned values are dropped at capture
 * and proven absent by a red control below. The debug build's BASIC request
 * logging may still PRINT the synthetic loopback URLs in logcat - the
 * minimization governs the retained evidence records, not debug logs.
 */
@RunWith(AndroidJUnit4::class)
@ProductionWired
class ProductionTransportObservationTest {

    private lateinit var graph: TransportObservationGraph
    private lateinit var server: MockWebServer
    private lateinit var productionCallFactory: Call.Factory
    private lateinit var observingFactory: ObservingCallFactory
    private lateinit var libriVoxApi: LibriVoxApi

    // Per-test dispatcher behavior (a fresh test instance per method, so
    // these never leak between cases). Null = default ungated behavior.
    // The arrival gate is a CompletableDeferred: the test awaits it
    // SUSPENDINGLY (a blocking latch here would stall the runBlocking event
    // loop before the catalogue coroutine ever starts).
    private var catalogueDispatchedGate: CompletableDeferred<Unit>? = null

    /** The catalogue 301 response is HELD until the bypass request was
     *  fully served, which makes the server's record order exactly
     *  [catalogue, bypass, redirect]: MockWebServer queues each request
     *  BEFORE dispatch, so only holding a response (not a later one's
     *  dispatch) can interleave the records deterministically. */
    private var catalogueHoldsUntilBypassServed: CountDownLatch? = null
    private var bypassServedGate: CountDownLatch? = null

    /** When set, the redirect's Location echoes the catalogue request's
     *  query - the real server misbehavior the redirect-profile control
     *  exercises. */
    private var echoQueryOnRedirect = false

    @Before
    fun setUp() {
        ProdwiredGraph.requireProductionApplication()
        graph = EntryPointAccessors.fromApplication(
            ApplicationProvider.getApplicationContext<Context>(),
            TransportObservationGraph::class.java,
        )
        server = MockWebServer()
        server.start()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty().substringBefore('?')
                return when (path) {
                    CATALOGUE_PATH -> {
                        catalogueDispatchedGate?.complete(Unit)
                        catalogueHoldsUntilBypassServed?.await(10, TimeUnit.SECONDS)
                        val location = server.url(REDIRECT_TARGET_PATH).newBuilder()
                        if (echoQueryOnRedirect) {
                            val incoming = ("http://h" + request.path.orEmpty()).toHttpUrl()
                            for (name in incoming.queryParameterNames) {
                                location.addQueryParameter(name, incoming.queryParameter(name))
                            }
                        }
                        MockResponse()
                            .setResponseCode(HTTP_MOVED_PERMANENTLY)
                            .setHeader("Location", location.build().toString())
                    }
                    REDIRECT_TARGET_PATH -> MockResponse()
                        .setResponseCode(HTTP_OK)
                        .setHeader("Content-Type", "application/json")
                        .setBody(SYNTHETIC_FEED_JSON)
                    SINGLE_HOP_PATH -> MockResponse()
                        .setResponseCode(HTTP_OK)
                        .setHeader("Content-Type", "application/json")
                        .setBody(SYNTHETIC_FEED_JSON)
                    BYPASS_PATH -> {
                        bypassServedGate?.countDown()
                        MockResponse().setResponseCode(404).setBody("""{"error":"unmapped"}""")
                    }
                    FAILURE_PATH ->
                        // Recorded by the server, then the socket closes
                        // without a response: a failed attempt that can
                        // never appear in a completed response chain.
                        MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
                    else -> MockResponse()
                        .setResponseCode(404)
                        .setHeader("Content-Type", "application/json")
                        .setBody("""{"error":"unmapped prodwire fixture path"}""")
                }
            }
        }
        // The REAL production transport (factory = retry + ReadAloud UA +
        // per-call timeout around the API-qualified client), observed by a
        // prodwire-only wrapper that adds recording and nothing else, and
        // retains only the ledger's pinned query fields.
        productionCallFactory = graph.apiCallFactory()
        observingFactory = ObservingCallFactory(productionCallFactory, PINNED_QUERY_FIELDS)
        // The REAL LibriVox service declaration on the production call
        // factory and production Json - only the base URL (the endpoint
        // boundary) points at the controlled loopback server, keeping the
        // production request shape /api/feed/audiobooks/. This Retrofit
        // instance is the fixture's, not a production singleton.
        libriVoxApi = Retrofit.Builder()
            .baseUrl(server.url(BASE_PATH))
            .callFactory(observingFactory)
            .addConverterFactory(
                graph.json().asConverterFactory("application/json".toMediaType()),
            )
            .build()
            .create(LibriVoxApi::class.java)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    /**
     * POSITIVE: the controlled catalogue request, its redirect and the
     * synthetic fixture's decode - with destination, redirect chain and the
     * pinned request fields recorded narrowly on BOTH collectors - reconcile
     * exactly with zero violations.
     */
    @Test
    fun catalogueRequestAndRedirectAreObservedAndReconciled() {
        runBlocking {
            val feed = libriVoxApi.getBooks(title = ANCHORED_TITLE, limit = SYNTHETIC_LIMIT)

            // The synthetic fixture decoded through the production serializer.
            assertEquals(SYNTHETIC_BOOK_ID, feed.books.single().id)
            assertEquals(SYNTHETIC_BOOK_TITLE, feed.books.single().title)

            // Narrow in-app transport records: exactly two wire hops, in order.
            val hops = observingFactory.wireHops
            assertEquals("expected exactly the request and its redirect hop", 2, hops.size)
            with(hops[0]) {
                assertEquals("GET", identity.method)
                assertEquals(CATALOGUE_PATH, identity.encodedPath)
                assertEquals(loopbackDestination(), identity.destination)
                assertEquals(301, responseCode)
                assertEquals(PRODUCTION_USER_AGENT, userAgent)
                // The provider contract fields, exact singleton sequences.
                assertEquals(listOf(ANCHORED_TITLE), queryFields["title"])
                assertEquals(listOf("json"), queryFields["format"])
                assertEquals(listOf(SYNTHETIC_LIMIT.toString()), queryFields["limit"])
            }
            with(hops[1]) {
                assertEquals(REDIRECT_TARGET_PATH, identity.encodedPath)
                assertEquals(loopbackDestination(), identity.destination)
                assertEquals(200, responseCode)
                assertEquals(PRODUCTION_USER_AGENT, userAgent)
                assertTrue("the redirect target carries no retained query in-app", queryFields.isEmpty())
            }

            // The controlled server's independent record of device activity.
            val serverObservations = drainServerObservations()
            assertEquals(2, serverObservations.size)
            with(serverObservations[1]) {
                assertEquals(REDIRECT_TARGET_PATH, identity.encodedPath)
                assertTrue(
                    "the redirect target carries no retained query on the server side either",
                    queryFields.isEmpty(),
                )
            }

            val violations = TransportReconciler.reconcile(positiveLedger(), hops, serverObservations)
            assertTrue("reconciliation must be clean, was $violations", violations.isEmpty())

            // Binding identity: the observed factory is the production
            // singleton Retrofit builds the APIs on (same instance on every
            // access), and it is the API call factory - the per-call-timeout
            // wrapper - not a test replacement.
            assertSame(productionCallFactory, graph.apiCallFactory())
            assertTrue(
                "expected the production API call factory, got " +
                    productionCallFactory::class.java.name,
                productionCallFactory::class.java.name.endsWith("ApiCallFactory"),
            )
            Log.i(
                TAG,
                "catalogue evidence: 2 wire hops (301 -> 200) on ${loopbackDestination()}, " +
                    "UA and title/format/limit pinned on both collectors, reconciliation clean",
            )
        }
    }

    /**
     * NEGATIVE 1 (unexpected): a request the production transport makes but
     * the ledger does not account for must be reported - exactly one
     * UNEXPECTED_REQUEST violation naming it. The ledger carries BOTH
     * controlled baseline entries (the catalogue request AND its redirect
     * target, which the route always produces), so the sole unexpected
     * traffic is the deliberately unledgered request.
     */
    @Test
    fun unexpectedRequestIsReportedByReconciliation() {
        runBlocking {
            libriVoxApi.getBooks(title = ANCHORED_TITLE, limit = SYNTHETIC_LIMIT)
            // Deliberately unledgered request on the SAME observed transport.
            observingFactory.newCall(
                Request.Builder().url(server.url("/api/feed/unaccounted")).build(),
            ).execute().use { response ->
                assertEquals(404, response.code)
            }

            val violations =
                TransportReconciler.reconcile(
                    positiveLedger(),
                    observingFactory.wireHops,
                    drainServerObservations(),
                )

            assertEquals(
                "exactly the unaccounted request is unexpected, was $violations",
                1,
                violations.size,
            )
            assertEquals(TransportViolationKind.UNEXPECTED_REQUEST, violations.single().kind)
            assertTrue(
                "the violation must name the unaccounted path, was: ${violations.single()}",
                violations.single().detail.contains("/api/feed/unaccounted"),
            )
            Log.i(TAG, "negative evidence: unexpected request detected -> ${violations.single()}")
        }
    }

    /**
     * NEGATIVE 2 (bypassed, sequential): a request that never crosses the
     * observed production transport boundary - as an unhooked Coil or
     * worker client would - still reaches the controlled server, and the
     * reconciler must flag exactly that. The ledger again carries both
     * controlled baseline entries, so exactly the bypassed request is
     * reported (bypassed and unaccounted - by construction both).
     */
    @Test
    fun bypassedRequestWithoutInAppObservationIsReported() {
        runBlocking {
            libriVoxApi.getBooks(title = ANCHORED_TITLE, limit = SYNTHETIC_LIMIT)
            // The bypass simulation: a plain client unconnected to the
            // production graph - no in-app record can exist for its request.
            OkHttpClient().newCall(
                Request.Builder().url(server.url(BYPASS_PATH)).build(),
            ).execute().close()

            val violations =
                TransportReconciler.reconcile(
                    positiveLedger(),
                    observingFactory.wireHops,
                    drainServerObservations(),
                )

            assertEquals(
                "exactly the bypassed request's two detections, was $violations",
                2,
                violations.size,
            )
            val bypassed = violations.first { it.kind == TransportViolationKind.BYPASSED_ON_SERVER }
            val unexpected = violations.first { it.kind == TransportViolationKind.UNEXPECTED_REQUEST }
            assertTrue(bypassed.detail.contains(BYPASS_PATH))
            assertTrue(unexpected.detail.contains(BYPASS_PATH))
            Log.i(TAG, "negative evidence: bypassed request detected -> $bypassed / $unexpected")
        }
    }

    /**
     * NEGATIVE 2b (bypassed, interleaved): the exact mutation the pairing
     * rule must attribute cleanly - the unaccounted request arrives at the
     * controlled server BETWEEN the app's catalogue hop and its redirect
     * hop (the fixture holds the redirect response until the bypass was
     * dispatched, so the server record order is exactly
     * [catalogue, bypass, redirect] while the in-app order stays
     * [catalogue, redirect]). Positional pairing would misreport this as a
     * sequence mismatch plus a false BYPASS for the legitimate redirect;
     * identity-based pairing attributes the bypass exactly, keeps the
     * redirect paired, and finds no sequence violation.
     */
    @Test
    fun interleavedBypassIsAttributedExactly() {
        val catalogueDispatched = CompletableDeferred<Unit>()
        val bypassServed = CountDownLatch(1)
        catalogueDispatchedGate = catalogueDispatched
        catalogueHoldsUntilBypassServed = bypassServed
        bypassServedGate = bypassServed

        runBlocking {
            val feed = async { libriVoxApi.getBooks(title = ANCHORED_TITLE, limit = SYNTHETIC_LIMIT) }
            // SUSPENDING wait: the async child starts the catalogue call on
            // the event loop while the parent suspends; the dispatcher
            // completes the gate from the server thread once the catalogue
            // request was dispatched (a blocking latch.await here would
            // stall the event loop before the child ever starts).
            withTimeout(10_000) { catalogueDispatched.await() }
            val bypass = thread(start = true) {
                OkHttpClient().newCall(
                    Request.Builder().url(server.url(BYPASS_PATH)).build(),
                ).execute().close()
            }
            // Completing at all proves the held 301 was released by the
            // served bypass - the redirect follow necessarily queued AFTER
            // the bypass record, so the interleaving actually happened.
            assertEquals(SYNTHETIC_BOOK_ID, feed.await().books.single().id)
            bypass.join(10_000)
        }

        val observations = drainServerObservations()
        assertEquals(3, observations.size)
        assertEquals(CATALOGUE_PATH, observations[0].identity.encodedPath)
        assertEquals(BYPASS_PATH, observations[1].identity.encodedPath)
        assertEquals(REDIRECT_TARGET_PATH, observations[2].identity.encodedPath)

        val violations =
            TransportReconciler.reconcile(positiveLedger(), observingFactory.wireHops, observations)

        assertEquals(
            "exactly the bypass attribution, was $violations",
            2,
            violations.size,
        )
        assertTrue(
            violations.any {
                it.kind == TransportViolationKind.BYPASSED_ON_SERVER &&
                    it.detail.contains(BYPASS_PATH)
            },
        )
        assertTrue(
            violations.any {
                it.kind == TransportViolationKind.UNEXPECTED_REQUEST &&
                    it.detail.contains(BYPASS_PATH)
            },
        )
        assertTrue(
            "the legitimate redirect must never be shifted into a violation",
            violations.none { it.detail.contains(REDIRECT_TARGET_PATH) },
        )
        assertTrue(
            "interleaved third-party traffic is not a sequence mismatch",
            violations.none { it.kind == TransportViolationKind.SEQUENCE_MISMATCH },
        )
        Log.i(TAG, "negative evidence: interleaved bypass attributed exactly -> $violations")
    }

    /**
     * NEGATIVE 3 (required field): an OBSERVED single-hop fixture (the
     * production transport on the no-redirect route, so the baseline
     * redirect is not part of this case) with only the EXPECTED User-Agent
     * varied to a wrong value. The wire UA stays the production one, so the
     * sole violation kind is the field mismatch - reported once per
     * collector (server-side and in-app-side), each naming the wrong
     * expectation and the production value the request actually carried.
     */
    @Test
    fun variedExpectedUserAgentIsTheSoleViolation() {
        driveSingleHopRequest()

        val violations = TransportReconciler.reconcile(
            listOf(singleHopLedger(VARIED_EXPECTED_USER_AGENT)),
            observingFactory.wireHops,
            drainServerObservations(),
        )

        assertEquals(
            "exactly the field mismatch on both collectors, was $violations",
            2,
            violations.size,
        )
        assertTrue(
            "no violation may be anything but the field mismatch",
            violations.all {
                it.kind == TransportViolationKind.MISSING_REQUIRED_FIELD &&
                    it.detail.contains("User-Agent") &&
                    it.detail.contains(VARIED_EXPECTED_USER_AGENT)
            },
        )
        assertTrue(
            "the actual wire value must be the production UA (the expectation was wrong, " +
                "not the client): ${violations.first { it.detail.contains("server-side") }}",
            violations.any { it.detail.contains(PRODUCTION_USER_AGENT) },
        )
        Log.i(TAG, "negative evidence: field mismatch detected -> $violations")
    }

    /**
     * RED CONTROL 1 (order sensitivity): the server's records deliberately
     * REORDERED. Identity matching pairs both calls correctly - and the
     * relative-order check must then reject the swap with a
     * SEQUENCE_MISMATCH naming both calls (identity-multiset matching
     * without an order check would reconcile this cleanly - the overclaim).
     */
    @Test
    fun reorderedServerRecordsBreakSequenceAgreement() {
        val destination = "http://loopback.invalid:1"
        val first = RequestIdentity(destination, "GET", "/first")
        val second = RequestIdentity(destination, "GET", "/second")
        val hops = listOf(hopOf(first, 200), hopOf(second, 200))
        val reordered = listOf(obsOf(second), obsOf(first))

        val violations = TransportReconciler.reconcile(
            listOf(LedgerEntry(first), LedgerEntry(second)),
            hops,
            reordered,
        )

        assertEquals(
            "a reordered server record must not reconcile: $violations",
            1,
            violations.size,
        )
        val mismatch = violations.single()
        assertEquals(TransportViolationKind.SEQUENCE_MISMATCH, mismatch.kind)
        assertTrue(
            "the finding must name both inverted calls, was: $mismatch",
            mismatch.detail.contains("/first") && mismatch.detail.contains("/second"),
        )
        Log.i(TAG, "red control: reordered server records rejected -> $mismatch")
    }

    /**
     * RED CONTROL 2 (both collectors checked): the paired request carries a
     * wrong User-Agent on BOTH collectors against the pinned value. A
     * server-only check would report half the truth - each collector's
     * failure must be named with its side.
     */
    @Test
    fun fieldMismatchIsFlaggedOnBothCollectors() {
        val identity = RequestIdentity("http://loopback.invalid:1", "GET", "/pinned")
        val ledger = listOf(
            LedgerEntry(
                identity = identity,
                requiredQueryFields = mapOf("title" to listOf(ANCHORED_TITLE)),
                requiredUserAgent = PRODUCTION_USER_AGENT,
            ),
        )
        val wrongAgent = "okhttp/4.12.0"
        val hops = listOf(
            hopOf(identity, 200, queryFields = mapOf("title" to listOf(ANCHORED_TITLE)), userAgent = wrongAgent),
        )
        val observations = listOf(
            obsOf(identity, queryFields = mapOf("title" to listOf(ANCHORED_TITLE)), userAgent = wrongAgent),
        )

        val violations = TransportReconciler.reconcile(ledger, hops, observations)

        assertEquals(
            "both collectors must fail the pinned User-Agent: $violations",
            2,
            violations.size,
        )
        assertTrue(
            "no violation may be anything but the field mismatch",
            violations.all {
                it.kind == TransportViolationKind.MISSING_REQUIRED_FIELD &&
                    it.detail.contains("User-Agent")
            },
        )
        assertTrue(violations.any { it.detail.contains("server-side record") })
        assertTrue(violations.any { it.detail.contains("in-app transport record") })
        Log.i(TAG, "red control: field mismatch flagged on both collectors -> $violations")
    }

    /**
     * RED CONTROL 3 (capture minimization): an observed request carrying an
     * UNPINNED query value. The value must never be retained in either
     * evidence record (a capture-everything collector is red here), and
     * within the pinned allowlist the traffic still reconciles clean.
     */
    @Test
    fun unpinnedQueryFieldsAreNeverRetained() {
        val url = server.url(SINGLE_HOP_PATH).newBuilder()
            .addQueryParameter("title", ANCHORED_TITLE)
            .addQueryParameter("format", "json")
            .addQueryParameter("limit", SYNTHETIC_LIMIT.toString())
            .addQueryParameter(UNPINNED_FIELD, "must-never-be-retained")
            .build()
        observingFactory.newCall(Request.Builder().url(url).build()).execute().use { response ->
            assertEquals(200, response.code)
        }

        val hops = observingFactory.wireHops
        val observations = drainServerObservations()

        // The decisive part: no record retains the unpinned value, and no
        // record retains anything beyond the pinned allowlist.
        assertEquals(1, hops.size)
        assertEquals(1, observations.size)
        for (retained in hops.map { it.queryFields } + observations.map { it.queryFields }) {
            assertEquals(
                "only the pinned fields may be retained, was $retained",
                PINNED_QUERY_FIELDS,
                retained.keys,
            )
        }

        // Within the pinned allowlist the traffic is exactly what the ledger
        // pins: clean reconciliation documents the narrow-contract scope.
        val violations = TransportReconciler.reconcile(
            listOf(singleHopLedger(PRODUCTION_USER_AGENT)),
            hops,
            observations,
        )
        assertTrue(
            "the pinned traffic must reconcile clean, was $violations",
            violations.isEmpty(),
        )
        Log.i(
            TAG,
            "red control: unpinned query value ('$UNPINNED_FIELD') dropped at capture; " +
                "retained keys ${hops.single().queryFields.keys}",
        )
    }

    /**
     * RED CONTROL 4 (paired-field agreement, ledger-independent): the
     * paired redirect records disagree - the server's record carries a
     * title the in-app hop does not (the regression shape of a query
     * appearing server-side only). The collectors' retained views must
     * agree regardless of what the ledger pins, and the server-side extra
     * field also violates the redirect entry's exact empty profile.
     */
    @Test
    fun collectorDisagreementOnRedirectTitleIsFlagged() {
        val identity = RequestIdentity(loopbackDestination(), "GET", REDIRECT_TARGET_PATH)
        val ledger = listOf(
            LedgerEntry(
                identity = identity,
                requiredQueryFields = emptyMap(),
                requiredUserAgent = PRODUCTION_USER_AGENT,
            ),
        )
        val hops = listOf(hopOf(identity, 200, userAgent = PRODUCTION_USER_AGENT))
        val observations = listOf(
            obsOf(
                identity,
                queryFields = mapOf("title" to listOf(ANCHORED_TITLE)),
                userAgent = PRODUCTION_USER_AGENT,
            ),
        )

        val violations = TransportReconciler.reconcile(ledger, hops, observations)

        assertEquals(
            "the server-only title must be flagged twice: disagreement + exact profile, " +
                "was $violations",
            2,
            violations.size,
        )
        assertTrue(
            violations.any {
                it.kind == TransportViolationKind.COLLECTOR_DISAGREEMENT &&
                    it.detail.contains("title")
            },
        )
        assertTrue(
            violations.any {
                it.kind == TransportViolationKind.UNEXPECTED_QUERY_FIELD &&
                    it.detail.contains("server-side record") &&
                    it.detail.contains("title")
            },
        )
        Log.i(TAG, "red control: server-only title flagged -> $violations")
    }

    /**
     * RED CONTROL 5 (redirect profile against a real server misbehavior):
     * the fixture's Location ECHOES the catalogue request's query, OkHttp
     * follows it, and BOTH collectors then carry the same retained fields
     * on the redirect hop. The collectors agree - and the redirect entry's
     * exact empty profile still fails on both sides. Nothing else is
     * flagged: the pairing, agreement and ledger identity all hold.
     */
    @Test
    fun redirectQueryEchoViolatesProfileOnBothCollectors() {
        echoQueryOnRedirect = true
        runBlocking {
            libriVoxApi.getBooks(title = ANCHORED_TITLE, limit = SYNTHETIC_LIMIT)
        }

        val hops = observingFactory.wireHops
        val observations = drainServerObservations()
        assertEquals(2, hops.size)
        assertEquals(2, observations.size)
        // The redirect hop really carried the echoed query on both sides.
        assertTrue(hops[1].queryFields.containsKey("title"))
        assertTrue(observations[1].queryFields.containsKey("title"))

        val violations = TransportReconciler.reconcile(positiveLedger(), hops, observations)

        // The echo carries all three pinned fields onto the redirect hop,
        // and the redirect entry's exact empty profile fails per field per
        // collector: 3 fields x 2 collectors = 6 violations, nothing else.
        assertEquals(
            "exactly the redirect profile breaches on both collectors, was $violations",
            6,
            violations.size,
        )
        assertTrue(
            "no violation may be anything but the exact-profile breach",
            violations.all { it.kind == TransportViolationKind.UNEXPECTED_QUERY_FIELD },
        )
        for (field in listOf("title", "format", "limit")) {
            assertTrue(
                "the echoed '$field' must be named, was $violations",
                violations.any { it.detail.contains("'$field'") },
            )
        }
        assertTrue(violations.any { it.detail.contains("server-side record") })
        assertTrue(violations.any { it.detail.contains("in-app transport record") })
        Log.i(TAG, "red control: echoed redirect query violates the profile -> $violations")
    }

    /**
     * RED CONTROL 6 (ledger cardinality): two identical requests on both
     * collectors with only ONE ledger entry. Identity pairing consumes the
     * two hops one-to-one and stays clean; ledger consumption must refuse
     * to cover the second request with the already-used entry.
     */
    @Test
    fun duplicateRequestCannotReuseOneLedgerEntry() {
        val identity = RequestIdentity(loopbackDestination(), "GET", SINGLE_HOP_PATH)
        val ledger = listOf(
            LedgerEntry(
                identity = identity,
                requiredQueryFields = pinnedQueryExpectations(),
                requiredUserAgent = PRODUCTION_USER_AGENT,
            ),
        )
        val hops = listOf(
            hopOf(identity, 200, pinnedQueryExpectations(), PRODUCTION_USER_AGENT),
            hopOf(identity, 200, pinnedQueryExpectations(), PRODUCTION_USER_AGENT),
        )
        val observations = listOf(
            obsOf(identity, pinnedQueryExpectations(), PRODUCTION_USER_AGENT),
            obsOf(identity, pinnedQueryExpectations(), PRODUCTION_USER_AGENT),
        )

        val violations = TransportReconciler.reconcile(ledger, hops, observations)

        assertEquals(
            "the duplicate must not be covered by the consumed entry: $violations",
            1,
            violations.size,
        )
        val unexpected = violations.single()
        assertEquals(TransportViolationKind.UNEXPECTED_REQUEST, unexpected.kind)
        assertTrue(unexpected.detail.contains(SINGLE_HOP_PATH))
        Log.i(TAG, "red control: duplicate request not covered by one entry -> $unexpected")
    }

    /**
     * FAILURE CONTROL (fail closed, no universal hop claim): the fixture
     * records each attempt server-side and disconnects WITHOUT a response.
     * The production transport retries (GET, max attempts) and then fails
     * terminally - no completed response chain exists, so the in-app
     * collector records NO hop for it, and the reconciliation must fail
     * loudly on the server-side evidence instead of claiming coverage:
     * every attempt is BYPASSED_ON_SERVER and both unexecuted ledger
     * entries are MISSING_LEDGER_ENTRY.
     */
    @Test
    fun failedAttemptsWithoutCompletedChainFailClosed() {
        var failedTerminally = false
        try {
            observingFactory.newCall(
                Request.Builder().url(server.url(FAILURE_PATH)).build(),
            ).execute()
        } catch (expected: IOException) {
            failedTerminally = true
        }
        assertTrue(
            "the failed attempts must surface as a terminal transport failure",
            failedTerminally,
        )

        // Completed-response-chain scope: a failed attempt produces NO hop.
        assertEquals(
            "a failed attempt must never be claimed as a hop",
            0,
            observingFactory.wireHops.size,
        )

        val observations = drainServerObservations()
        assertEquals(
            "the production retry contract delivered exactly its max attempts",
            RETRY_MAX_ATTEMPTS,
            observations.size,
        )
        assertTrue(observations.all { it.identity.encodedPath == FAILURE_PATH })

        val violations =
            TransportReconciler.reconcile(positiveLedger(), observingFactory.wireHops, observations)

        val bypassed = violations.filter { it.kind == TransportViolationKind.BYPASSED_ON_SERVER }
        val unexpected = violations.filter { it.kind == TransportViolationKind.UNEXPECTED_REQUEST }
        val missing = violations.filter { it.kind == TransportViolationKind.MISSING_LEDGER_ENTRY }
        assertEquals(
            "each attempt is bypassed (no in-app record can exist), each attempt is "
                + "unledgered, and both unexecuted ledger entries are missing: $violations",
            RETRY_MAX_ATTEMPTS + RETRY_MAX_ATTEMPTS + 2,
            violations.size,
        )
        assertEquals(RETRY_MAX_ATTEMPTS, bypassed.size)
        assertEquals(RETRY_MAX_ATTEMPTS, unexpected.size)
        assertEquals(2, missing.size)
        assertTrue(bypassed.all { it.detail.contains(FAILURE_PATH) })
        Log.i(
            TAG,
            "failure control: ${observations.size} server-side attempts with no completed " +
                "chain fail closed -> ${violations.size} violations",
        )
    }

    /**
     * PINNED-FIDELITY regression (bare value): a BARE pinned parameter
     * (`title` without `=` - no value at all) is retained as a null in its
     * value sequence, which violates the ledger's exact singleton profile
     * on BOTH collectors while the paired records agree.
     */
    @Test
    fun barePinnedTitleViolatesExactProfile() {
        val url = server.url(SINGLE_HOP_PATH).newBuilder()
            .addQueryParameter("title", null)
            .addQueryParameter("format", "json")
            .addQueryParameter("limit", SYNTHETIC_LIMIT.toString())
            .build()
        observingFactory.newCall(Request.Builder().url(url).build()).execute().use { response ->
            assertEquals(200, response.code)
        }

        val hops = observingFactory.wireHops
        val observations = drainServerObservations()
        // Fidelity: the bare value is a null inside the retained sequence.
        assertEquals(listOf<String?>(null), hops.single().queryFields["title"])
        assertEquals(listOf<String?>(null), observations.single().queryFields["title"])

        val violations =
            TransportReconciler.reconcile(listOf(singleHopLedger(PRODUCTION_USER_AGENT)), hops, observations)
        assertEquals(
            "the bare value must fail the exact singleton profile on both collectors, " +
                "was $violations",
            2,
            violations.size,
        )
        assertTrue(
            violations.all {
                it.kind == TransportViolationKind.MISSING_REQUIRED_FIELD &&
                    it.detail.contains("title")
            },
        )
        Log.i(TAG, "fidelity regression: bare title retained as [null] and flagged -> $violations")
    }

    /**
     * PINNED-FIDELITY regression (repeats): `title=ok&title=changed` is
     * retained as the FULL two-value sequence in wire order, which violates
     * the ledger's exact singleton profile on BOTH collectors while the
     * paired records agree - a first-value-only recorder would silently
     * pass the repeated request as `title=ok`.
     */
    @Test
    fun repeatedPinnedTitleViolatesExactProfile() {
        val url = server.url(SINGLE_HOP_PATH).newBuilder()
            .addQueryParameter("title", "ok")
            .addQueryParameter("title", "changed")
            .addQueryParameter("format", "json")
            .addQueryParameter("limit", SYNTHETIC_LIMIT.toString())
            .build()
        observingFactory.newCall(Request.Builder().url(url).build()).execute().use { response ->
            assertEquals(200, response.code)
        }

        val hops = observingFactory.wireHops
        val observations = drainServerObservations()
        // Fidelity: BOTH values, in wire order, on both collectors.
        assertEquals(listOf<String?>("ok", "changed"), hops.single().queryFields["title"])
        assertEquals(listOf<String?>("ok", "changed"), observations.single().queryFields["title"])

        val violations =
            TransportReconciler.reconcile(listOf(singleHopLedger(PRODUCTION_USER_AGENT)), hops, observations)
        assertEquals(
            "the repeated values must fail the exact singleton profile on both collectors, " +
                "was $violations",
            2,
            violations.size,
        )
        assertTrue(
            violations.all {
                it.kind == TransportViolationKind.MISSING_REQUIRED_FIELD &&
                    it.detail.contains("title")
            },
        )
        assertTrue(
            violations.first { it.detail.contains("in-app transport record") }.detail.contains("ok, changed"),
        )
        Log.i(TAG, "fidelity regression: repeated title retained as [ok, changed] and flagged")
    }

    // ---------------------------------------------------------------------
    // Fixture and ledger helpers

    /** The controlled baseline ledger: the catalogue request AND the
     *  redirect target its route always produces. */
    private fun positiveLedger() = listOf(
        catalogueLedgerEntry(),
        redirectTargetLedgerEntry(),
    )

    /** The narrow ledger entry for the controlled catalogue request. */
    private fun catalogueLedgerEntry() = LedgerEntry(
        identity = RequestIdentity(
            destination = loopbackDestination(),
            method = "GET",
            encodedPath = CATALOGUE_PATH,
        ),
        requiredQueryFields = pinnedQueryExpectations(),
        requiredUserAgent = PRODUCTION_USER_AGENT,
    )

    /** The redirect target: the ledger's EXACT retained query profile pins
     *  an empty query (a Location that echoed the request's query would
     *  violate it on both collectors); the User-Agent persists across the
     *  redirect hop. */
    private fun redirectTargetLedgerEntry() = LedgerEntry(
        identity = RequestIdentity(
            destination = loopbackDestination(),
            method = "GET",
            encodedPath = REDIRECT_TARGET_PATH,
        ),
        requiredQueryFields = emptyMap(),
        requiredUserAgent = PRODUCTION_USER_AGENT,
    )

    /** The observed single-hop fixture's ledger entry; the expected
     *  User-Agent is a parameter so the field-mismatch negative can vary
     *  ONLY that expectation. */
    private fun singleHopLedger(expectedUserAgent: String) = LedgerEntry(
        identity = RequestIdentity(
            destination = loopbackDestination(),
            method = "GET",
            encodedPath = SINGLE_HOP_PATH,
        ),
        requiredQueryFields = pinnedQueryExpectations(),
        requiredUserAgent = expectedUserAgent,
    )

    private fun pinnedQueryExpectations() = mapOf(
        "title" to listOf(ANCHORED_TITLE),
        "format" to listOf("json"),
        "limit" to listOf(SYNTHETIC_LIMIT.toString()),
    )

    /** One observed request through the production transport on the
     *  no-redirect fixture route. */
    private fun driveSingleHopRequest() {
        observingFactory.newCall(
            Request.Builder().url(singleHopUrl()).build(),
        ).execute().use { response ->
            assertEquals(200, response.code)
        }
    }

    private fun singleHopUrl() = server.url(SINGLE_HOP_PATH).newBuilder()
        .addQueryParameter("title", ANCHORED_TITLE)
        .addQueryParameter("format", "json")
        .addQueryParameter("limit", SYNTHETIC_LIMIT.toString())
        .build()

    private fun loopbackDestination(): String =
        with(server.url(BASE_PATH)) { "$scheme://$host:$port" }

    /** The server's chronological record of every request it received. */
    private fun drainServerObservations(): List<ServerObservation> =
        List(server.requestCount) { server.takeRequest().toServerObservation(PINNED_QUERY_FIELDS) }

    /** Pure-data hop for the reconciliation red controls. */
    private fun hopOf(
        identity: RequestIdentity,
        responseCode: Int,
        queryFields: Map<String, List<String?>> = emptyMap(),
        userAgent: String? = null,
    ) = WireHop(identity, queryFields, userAgent, responseCode)

    /** Pure-data observation for the reconciliation red controls. */
    private fun obsOf(
        identity: RequestIdentity,
        queryFields: Map<String, List<String?>> = emptyMap(),
        userAgent: String? = null,
    ) = ServerObservation(identity, queryFields, userAgent)

    companion object {
        private const val TAG = "ProdwireTransport"

        /** The production LibriVox request shape, on the controlled host. */
        private const val BASE_PATH = "/api/feed/"
        private const val CATALOGUE_PATH = "/api/feed/audiobooks/"
        private const val REDIRECT_TARGET_PATH = "/api/feed/audiobooks/found"

        /** The no-redirect fixture route (observed single-hop cases). */
        private const val SINGLE_HOP_PATH = "/api/feed/audiobooks/single"

        /** The unaccounted third-party path for the bypass cases. */
        private const val BYPASS_PATH = "/api/feed/bypassed"

        /** The route that is recorded server-side and then disconnected
         *  without a response (failed-attempt fail-closed control). */
        private const val FAILURE_PATH = "/api/feed/failure"

        private const val HTTP_MOVED_PERMANENTLY = 301
        private const val HTTP_OK = 200

        /** The provider contract's anchored-prefix query (Retrofit encodes
         *  the caret to %5E - LibriVoxApi KDoc). */
        private const val ANCHORED_TITLE = "^prodwire fixture"

        private const val SYNTHETIC_LIMIT = 3
        private const val SYNTHETIC_BOOK_ID = "prodwire-fix-0001"
        private const val SYNTHETIC_BOOK_TITLE = "Prodwire Transport Fixture (synthetic)"

        /** The capture allowlist: ONLY these query fields are retained by
         *  either collector; everything else is dropped at capture. */
        private val PINNED_QUERY_FIELDS = setOf("title", "format", "limit")

        /** A query field no ledger entry pins - used by the red control to
         *  prove unpinned values are never retained. */
        private const val UNPINNED_FIELD = "debug"

        /** A deliberately WRONG expected User-Agent for the field-mismatch
         *  negative - the wire value stays the production one. */
        private const val VARIED_EXPECTED_USER_AGENT =
            "ReadAloud/0.0 (deliberately stale expectation)"

        /** The production API retry contract (RetryInterceptor max attempts)
         *  that the fail-closed control asserts server-side. */
        private const val RETRY_MAX_ATTEMPTS = 3

        /** Synthetic feed fixture (.invalid URLs, synthetic ids/names only). */
        private val SYNTHETIC_FEED_JSON = """
            {"books":[{
              "id": "$SYNTHETIC_BOOK_ID",
              "title": "$SYNTHETIC_BOOK_TITLE",
              "language": "English",
              "num_sections": "2",
              "totaltime": "01:00:00",
              "totaltimesecs": 3600,
              "url_librivox": "https://fixture.invalid/prodwire-fix-0001/",
              "authors": [{"id": "9001", "first_name": "Prodwire", "last_name": "Fixture"}],
              "genres": [{"id": "1", "name": "Fixture"}],
              "sections": []
            }]}
        """.trimIndent()
    }
}
