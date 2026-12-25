package me.azraftaohid.miniclient.protocol

import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Cancelling stops the network within one second (`INV-24`). */
class CancellableCallTest {

    private val server = MockWebServer()
    private val failure = CompletableDeferred<IOException>()
    private val client = OkHttpClient.Builder()
        .eventListener(object : EventListener() {
            override fun callFailed(call: Call, ioe: IOException) {
                failure.complete(ioe)
            }
        })
        .build()

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.close()

    private fun call() = client.newCall(Request.Builder().url(server.url("/")).build())

    @Test
    fun `returns what was read`() = runBlocking {
        server.enqueue(MockResponse(body = "hello"))
        assertEquals("hello", call().await { it.body.string() })
    }

    @Test
    fun `failures while reading reach the caller`() {
        server.enqueue(MockResponse(body = "hello"))
        assertThrows(IllegalStateException::class.java) {
            runBlocking { call().await { error("Cannot read this") } }
        }
    }

    @Test
    fun `cancelling while waiting for an answer stops the request`() = runBlocking {
        server.enqueue(MockResponse.Builder().headersDelay(30, TimeUnit.SECONDS).build())
        val call = call()
        val job = launch(Dispatchers.Default) { call.await { } }
        server.takeRequest()

        withTimeout(1_000) {
            job.cancelAndJoin()
            failure.await()
        }
        assertTrue(call.isCanceled())
    }

    @Test
    fun `cancelling while reading stops the read`() = runBlocking {
        server.enqueue(
            MockResponse.Builder().body("x".repeat(100_000)).throttleBody(1_000, 1, TimeUnit.SECONDS).build(),
        )
        val reading = CompletableDeferred<Unit>()
        val readFailure = CompletableDeferred<Throwable>()
        val closed = AtomicReference<Call>()
        val result = async(Dispatchers.Default) {
            val call = call()
            closed.set(call)
            call.await { response ->
                response.body.source().require(1)
                reading.complete(Unit)
                try {
                    response.body.bytes()
                } catch (e: IOException) {
                    readFailure.complete(e)
                    throw e
                }
            }
        }
        reading.await()

        withTimeout(1_000) {
            result.cancelAndJoin()
            readFailure.await()
        }
        assertTrue(closed.get().isCanceled())
    }

    @Test
    fun `awaitToEnd returns what was read, also if reading suspends`() = runBlocking {
        server.enqueue(MockResponse(body = "hello"))
        val text = call().awaitToEnd { response ->
            delay(10)
            response.body.string()
        }
        assertEquals("hello", text)
    }

    @Test
    fun `awaitToEnd passes on failures`() {
        server.enqueue(MockResponse(body = "hello"))
        assertThrows(IllegalStateException::class.java) {
            runBlocking { call().awaitToEnd { error("Cannot read this") } }
        }
        server.close()
        assertThrows(IOException::class.java) { runBlocking { call().awaitToEnd { } } }
    }

    @Test
    fun `awaitToEnd stops waiting for an answer when it is cancelled`() = runBlocking {
        server.enqueue(MockResponse.Builder().headersDelay(30, TimeUnit.SECONDS).build())
        val call = call()
        val job = launch(Dispatchers.Default) { call.awaitToEnd { } }
        server.takeRequest()
        withTimeout(1_000) { job.cancelAndJoin() }
        assertTrue(call.isCanceled())
    }

    @Test
    fun `after a cancellation, awaitToEnd returns only when nothing is being read any more`() = runBlocking {
        server.enqueue(
            MockResponse.Builder().body("x".repeat(100_000)).throttleBody(1_000, 1, TimeUnit.SECONDS).build(),
        )
        val reading = CompletableDeferred<Unit>()
        val hasEnded = AtomicBoolean()
        val job = launch(Dispatchers.Default) {
            call().awaitToEnd { response ->
                try {
                    response.body.source().require(1)
                    reading.complete(Unit)
                    response.body.bytes()
                } finally {
                    // Like a last piece that is still being written to a file.
                    Thread.sleep(200)
                    hasEnded.set(true)
                }
            }
        }
        reading.await()
        withTimeout(1_000) { job.cancelAndJoin() }
        assertTrue(hasEnded.get())
    }
}
