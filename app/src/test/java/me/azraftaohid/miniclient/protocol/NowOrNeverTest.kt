package me.azraftaohid.miniclient.protocol

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.Scheme
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.Sorting
import me.azraftaohid.miniclient.ui.browse.page
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A request that arrives too late can hit the file that somebody has stored since (`INV-12`). */
class NowOrNeverTest {

    private val folder = RemotePath(listOf("a b"))
    private val file = folder.child("a.txt")

    /** The first delete can have done its work, and only its answer is lost. */
    @Test
    fun `OkHttp does not send the delete again by itself`() {
        fun sentDeletes(lookedAt: Long?): Int = MockWebServer().use { server ->
            val deletes = AtomicInteger()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.method == "GET") return page("other.txt")
                    deletes.incrementAndGet()
                    return MockResponse.Builder().onResponseStart(SocketEffect.ShutdownConnection).build()
                }
            }
            server.start()
            runBlocking {
                val api = MiniserveApi(HttpClients(), ServerAccess(server.address()))
                // OkHttp trusts a connection that has worked before, and tries again when it breaks.
                api.openFolder(folder, Sorting())
                api.delete(file, lookedAt)
            }
            deletes.get()
        }
        assertEquals(1, sentDeletes(System.currentTimeMillis()))
        assertTrue("OkHttp has stopped doing this by itself", sentDeletes(lookedAt = null) > 1)
    }

    /** Closing a connection in the usual way only tells the system to send the rest, however long that takes. */
    @Test
    fun `a request that the app gives up is not sent later by the system`() {
        val upload = UploadFile.of("a.txt", "text".toByteArray())
        val now = System.currentTimeMillis()
        assertTrue(isResetByCancelling { it.delete(file, now) })
        assertTrue(isResetByCancelling { it.upload(folder, upload, now) })
        // miniserve needs the usual end to clean up after an upload.
        assertFalse(isResetByCancelling { it.delete(file) })
        assertFalse(isResetByCancelling { it.upload(folder, upload) })
    }

    @Test
    fun `later requests on the same connection end in the usual way`() {
        val now = System.currentTimeMillis()
        assertFalse(isResetByCancelling(before = { it.delete(file, now) }) { it.delete(file) })
    }

    /** Android can freeze an app at any moment, for example while it waits for an answer. */
    @Test
    fun `a change that relies on an old answer is not sent`() = MockWebServer().use { server ->
        server.start()
        val api = MiniserveApi(HttpClients(), ServerAccess(server.address()))
        val upload = UploadFile.of("a.txt", "text".toByteArray())
        val now = System.currentTimeMillis()
        // The clock can also have been set back.
        for (lookedAt in listOf(now - 660_000, now + 660_000)) {
            assertEquals(ServerError.ConnectionLost, serverErrorOf { api.upload(folder, upload, lookedAt) })
            // Then the app looks whether the file is still there.
            server.enqueue(page("a.txt"))
            assertEquals(ServerError.ConnectionLost, serverErrorOf { api.delete(file, lookedAt) })
        }
        assertEquals(listOf("GET", "GET"), List(server.requestCount) { server.takeRequest().method })
    }

    /**
     * Cancels [request] when the server has received it.
     *
     * @param before gets its answer first
     * @return whether the connection was reset and not just closed
     */
    private fun isResetByCancelling(
        before: (suspend (MiniserveApi) -> Unit)? = null,
        request: suspend (MiniserveApi) -> Unit,
    ): Boolean = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
        val address = ServerAddress(Scheme.HTTP, "127.0.0.1", server.localPort)
        val api = MiniserveApi(HttpClients(), ServerAccess(address))
        server.soTimeout = 10_000
        runBlocking {
            val calls = launch(Dispatchers.IO) {
                before?.invoke(api)
                request(api)
            }
            server.accept().use { connection ->
                connection.soTimeout = 10_000
                if (before != null) connection.confirm(connection.readHead())
                connection.readHead()
                calls.cancelAndJoin()
                try {
                    connection.getInputStream().readBytes()
                    false
                } catch (_: SocketException) {
                    true
                }
            }
        }
    }

    private fun Socket.readHead(): String {
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) head.append(getInputStream().read().toChar())
        return head.toString()
    }

    /** Answers a change like miniserve (`B-2`). */
    private fun Socket.confirm(head: String) {
        val receipt = head.lines().single { it.startsWith("Referer: ") }.removePrefix("Referer: ")
        val answer = "HTTP/1.1 303 See Other\r\nLocation: $receipt\r\nContent-Length: 0\r\n\r\n"
        getOutputStream().write(answer.toByteArray())
    }
}
