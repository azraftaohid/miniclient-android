package me.azraftaohid.miniclient.protocol

import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.ServerError
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.MediaType
import okhttp3.ResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A limit applies while reading, whatever the server says about the length (`INV-27`). */
class BoundedReadTest {

    /** Never ends, and counts what was taken from it. */
    private class EndlessSource : Source {
        var bytesRead = 0L

        override fun read(sink: Buffer, byteCount: Long): Long {
            sink.write(ByteArray(byteCount.toInt()))
            bytesRead += byteCount
            return byteCount
        }

        override fun timeout() = Timeout.NONE
        override fun close() = Unit
    }

    private fun body(source: Source, length: Long) = object : ResponseBody() {
        private val buffered = source.buffer()
        override fun contentType(): MediaType? = null
        override fun contentLength() = length
        override fun source() = buffered
    }

    private fun body(bytes: ByteArray, length: Long) = body(Buffer().write(bytes), length)

    @Test
    fun `an endless body without a length is stopped at the limit`() {
        val source = EndlessSource()
        assertEquals(ServerError.TooLarge(100_000), serverErrorOf { body(source, -1).readAtMost(100_000) })
        assertTrue("Read ${source.bytesRead} bytes", source.bytesRead <= 100_000 + 8_192)
    }

    @Test
    fun `a body that is announced as too large is not read`() {
        val source = EndlessSource()
        assertEquals(ServerError.TooLarge(100), serverErrorOf { body(source, 101).readAtMost(100) })
        assertEquals(0, source.bytesRead)
    }

    @Test
    fun `a body of exactly the limit is accepted`() {
        val bytes = ByteArray(20_000) { it.toByte() }
        assertArrayEquals(bytes, body(bytes, 20_000).readAtMost(20_000))
        assertArrayEquals(bytes, body(bytes, -1).readAtMost(20_000))
        assertEquals(ServerError.TooLarge(19_999), serverErrorOf { body(bytes, -1).readAtMost(19_999) })
        assertEquals(0, body(ByteArray(0), 0).readAtMost(0).size)
        assertEquals(0, body(ByteArray(0), -1).readAtMost(0).size)
    }

    @Test
    fun `files and pages without a length are limited too`() {
        val chunked = MockResponse.Builder()
            .setHeader("Content-Disposition", "inline; filename=\"a.txt\"")
            .chunkedBody("x".repeat(1_000), 100)
            .build()
        MockWebServer().use { server ->
            server.start()
            val api = MiniserveApi(HttpClients(), ServerAccess(server.address()))
            val path = RemotePath(listOf("a.txt"))

            server.enqueue(chunked)
            assertEquals(ServerError.TooLarge(999), serverErrorOf { api.readFile(path, 999) })
            server.enqueue(chunked)
            assertEquals(1_000, runBlocking { api.readFile(path, 1_000) }.bytes.size)
        }
    }

    @Test
    fun `a file that is cut off is an error`() {
        MockWebServer().use { server ->
            server.start()
            val cut = file("hello").newBuilder().setHeader("Content-Length", "10")
                .onResponseEnd(mockwebserver3.SocketEffect.ShutdownConnection).build()
            server.enqueue(cut)
            val api = MiniserveApi(HttpClients(), ServerAccess(server.address()))
            assertEquals(ServerError.ConnectionLost, serverErrorOf { api.readFile(RemotePath(listOf("a.txt")), 99) })
        }
    }
}
