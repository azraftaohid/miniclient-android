package me.azraftaohid.miniclient.protocol

import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.ServerError
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UploadBodyTest {

    private fun text(body: UploadBody) = Buffer().also(body::writeTo).readUtf8()

    @Test
    fun `the form has the exact name and content`() {
        val body = UploadBody(UploadFile.of("q\"x\\y  é.txt", "content".toByteArray()))
        val boundary = requireNotNull(body.contentType().parameter("boundary"))
        val expected = "--$boundary\r\n" +
            "Content-Disposition: form-data; name=\"file_to_upload\"; filename=\"q\\\"x\\\\y  é.txt\"\r\n" +
            "Content-Type: application/octet-stream\r\n\r\n" +
            "content\r\n--$boundary--\r\n"
        assertEquals(expected, text(body))
        assertEquals(expected.toByteArray().size.toLong(), body.contentLength())
        assertTrue(body.isOneShot())
    }

    @Test
    fun `the hash and size are those of the content`() = runBlocking {
        val sha256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        val prepared = UploadFile.prepare("a") { "abc".byteInputStream() }
        for (file in listOf(prepared, UploadFile.of("a", "abc".toByteArray()))) {
            assertEquals(sha256, file.sha256)
            assertEquals(3, file.size)
        }
    }

    @Test
    fun `progress ends at the full size`() {
        val progress = mutableListOf<Long>()
        val body = UploadBody(UploadFile.of("a", ByteArray(150_000)), onProgress = progress::add)
        text(body)
        assertEquals(progress.sorted(), progress)
        assertTrue(progress.size > 1)
        assertEquals(150_000L, progress.last())
    }

    @Test
    fun `names that do not fit in a header are refused`() {
        for (name in listOf("a\r\nX-Evil: 1", "a\u007Fb", "a/b", "..", "")) {
            assertEquals(ServerError.InvalidName(name), serverErrorOf { UploadFile.of(name, ByteArray(0)) })
        }
    }

    @Test
    fun `a file that cannot be read is not a connection problem`() {
        val broken = object : InputStream() {
            override fun read(): Int = throw SecurityException("No longer allowed")
        }
        assertEquals(ServerError.UnreadableUpload, serverErrorOf { UploadFile.prepare("a") { broken } })
        assertEquals(
            ServerError.UnreadableUpload,
            serverErrorOf { UploadFile.prepare("a") { throw IOException("Deleted") } },
        )

        // Changed after its hash was calculated.
        val opened = AtomicInteger()
        MockWebServer().use { server ->
            server.start()
            val api = MiniserveApi(HttpClients(), ServerAccess(server.address()))
            for (second in listOf({ broken }, { "ab".byteInputStream() })) {
                opened.set(0)
                val error = serverErrorOf {
                    val file = UploadFile.prepare("a") {
                        if (opened.getAndIncrement() == 0) "abc".byteInputStream() else second()
                    }
                    api.upload(RemotePath.ROOT, file)
                }
                assertEquals(ServerError.UnreadableUpload, error)
            }
        }
    }

    @Test
    fun `cancelling stops an upload within a second`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().throttleBody(1_024, 1, TimeUnit.SECONDS).build())
            server.start()
            val api = MiniserveApi(HttpClients(), ServerAccess(server.address()))
            val started = CompletableDeferred<Unit>()
            val closed = CompletableDeferred<Unit>()
            // Would take far longer than the test.
            val file = UploadFile.prepare("a") {
                object : InputStream() {
                    private var left = 100_000_000
                    override fun read() = throw UnsupportedOperationException()
                    override fun read(b: ByteArray, off: Int, len: Int): Int =
                        if (left == 0) -1 else minOf(len, left).also { left -= it }

                    override fun close() {
                        if (started.isCompleted) closed.complete(Unit)
                    }
                }
            }
            val job = launch(Dispatchers.Default) {
                api.upload(RemotePath.ROOT, file) { started.complete(Unit) }
            }
            started.await()
            withTimeout(1_000) {
                job.cancelAndJoin()
                closed.await()
            }
        }
    }

    @Test
    fun `cancelling stops the calculation of the hash`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val endless = object : InputStream() {
            override fun read() = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int = len.also { started.complete(Unit) }
        }
        val job = launch(Dispatchers.Default) { UploadFile.prepare("a") { endless } }
        started.await()
        withTimeout(1_000) { job.cancelAndJoin() }
    }
}
