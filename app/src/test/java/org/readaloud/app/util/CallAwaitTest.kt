// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.util

import java.io.IOException
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * `Call.await()` contract (review remediation plan F0.4) against MockWebServer:
 * the response reaches the caller, network failures propagate, and cancelling
 * the caller aborts the call - OkHttp is told to cancel and the socket of that
 * call is closed while the server is still holding the request open.
 */
class CallAwaitTest {

    private lateinit var server: MockWebServer
    private val client = OkHttpClient()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    /**
     * The platform factory, except that every socket OkHttp creates for a
     * connection is recorded when it is closed.
     */
    private class RecordingSocketFactory : SocketFactory() {
        val created = LinkedBlockingQueue<Socket>()
        val closed = LinkedBlockingQueue<Socket>()

        override fun createSocket(): Socket {
            val socket = object : Socket() {
                override fun close() {
                    closed.add(this)
                    super.close()
                }
            }
            created.add(socket)
            return socket
        }

        override fun createSocket(host: String, port: Int): Socket =
            SocketFactory.getDefault().createSocket(host, port)

        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
            SocketFactory.getDefault().createSocket(host, port, localHost, localPort)

        override fun createSocket(host: InetAddress, port: Int): Socket =
            SocketFactory.getDefault().createSocket(host, port)

        override fun createSocket(
            address: InetAddress,
            port: Int,
            localAddress: InetAddress,
            localPort: Int,
        ): Socket = SocketFactory.getDefault().createSocket(address, port, localAddress, localPort)
    }

    @Test
    fun returnsTheResponseAndTheServerSawTheRequest() = runBlocking {
        server.enqueue(
            MockResponse().setBody("chapter-bytes").setHeader("Content-Type", "audio/mpeg"),
        )
        val call = client.newCall(
            Request.Builder().url(server.url("/book/ch1.mp3")).build(),
        )

        val response = call.await()

        try {
            assertEquals(200, response.code)
            assertEquals("audio/mpeg", response.header("Content-Type"))
            assertEquals("chapter-bytes", response.body!!.string())
        } finally {
            response.close()
        }
        val recorded = server.takeRequest()
        assertEquals("/book/ch1.mp3", recorded.path)
    }

    @Test
    fun networkFailuresPropagateToTheCaller() = runBlocking {
        // The server reads the request and never answers. The client's 500 ms
        // read timeout ends the read with an IOException; OkHttp does not
        // retry a timeout that fires after the request was sent.
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val impatient = OkHttpClient.Builder().readTimeout(500, TimeUnit.MILLISECONDS).build()
        val call = impatient.newCall(Request.Builder().url(server.url("/stalled")).build())

        val thrown = try {
            call.await()
            null
        } catch (e: IOException) {
            e
        }

        assertTrue("a failed read must throw, not return: got $thrown", thrown is InterruptedIOException)
        assertTrue(call.isExecuted())
    }

    @Test
    fun cancellationAbortsTheSocket() = runBlocking {
        // The server reads the request and never answers: only the client can
        // end this call, well before the 30 s read timeout.
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val sockets = RecordingSocketFactory()
        val slowClient = OkHttpClient.Builder()
            .socketFactory(sockets)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
        val call = slowClient.newCall(Request.Builder().url(server.url("/hang")).build())
        val awaiter = launch(Dispatchers.IO) { call.await() }

        // The request has reached the server, so the socket is open and waiting.
        assertNotNull("the request never reached the server", server.takeRequest(5, TimeUnit.SECONDS))
        delay(300)
        assertFalse("an unanswered call keeps waiting", awaiter.isCompleted)
        assertTrue(sockets.closed.isEmpty())

        awaiter.cancelAndJoin()

        assertTrue(call.isCanceled())
        assertNotNull(
            "cancelling the caller must close the socket of the call",
            sockets.closed.poll(5, TimeUnit.SECONDS),
        )
    }
}
