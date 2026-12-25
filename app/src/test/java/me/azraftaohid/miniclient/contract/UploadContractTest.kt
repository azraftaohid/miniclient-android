package me.azraftaohid.miniclient.contract

import java.io.InputStream
import java.net.Socket
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.protocol.ChangeResult
import me.azraftaohid.miniclient.protocol.UploadFile
import me.azraftaohid.miniclient.protocol.serverErrorOf
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Uploads and their hash (`B-7`, `B-8`, `INV-15`). */
@RunWith(Parameterized::class)
class UploadContractTest(private val version: MiniserveVersion) {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `files arrive unchanged`() {
        folder.root.write("sub/x.txt")
        val files = mapOf(
            "empty" to ByteArray(0),
            "a.bin" to ByteArray(300_000) { (it * 31 % 256).toByte() },
        )

        MiniserveProcess.start(version, folder.root, "-u").use { server ->
            runBlocking {
                val api = server.connect().api
                for ((name, bytes) in files) {
                    val sent = AtomicLong()
                    val file = UploadFile.prepare(name) { bytes.inputStream() }
                    assertEquals(ChangeResult.CONFIRMED, api.upload(pathOf("sub"), file, onProgress = sent::set))
                    assertArrayEquals(name, bytes, folder.root.resolve("sub/$name").readBytes())
                    assertEquals(bytes.size.toLong(), sent.get())
                }
            }
        }
    }

    @Test
    fun `the server discards a file that does not match its hash`() {
        MiniserveProcess.start(version, folder.root, "-u").use { server ->
            // Changed between calculating the hash and sending, without changing its size.
            val versions = ArrayDeque(listOf("before", "after!"))
            val error = serverErrorOf {
                val file = UploadFile.prepare("a.txt") { versions.removeFirst().byteInputStream() }
                server.api().upload(RemotePath.ROOT, file)
            }
            assertEquals(400, (error as ServerError.Http).status)
            assertTrue(error.message, "hash" in error.message)
            assertEquals(emptyList<String>(), folder.root.list()?.toList())
        }
    }

    @Test
    fun `an upload that is cut off leaves nothing only if it has a hash`() {
        MiniserveProcess.start(version, folder.root, "-u").use { server ->
            uploadPart(server, "with.txt", "X-File-Hash-Function: SHA256\r\nX-File-Hash: ${"0".repeat(64)}\r\n")
            awaitTrue { "did not match" in server.output() }
            uploadPart(server, "without.txt", "")
            awaitTrue { folder.root.resolve("without.txt").exists() }
            assertEquals(listOf("without.txt"), folder.root.list()?.toList())
        }
    }

    /** Announces more than it sends, and then closes the connection. */
    private fun uploadPart(server: MiniserveProcess, name: String, headers: String) {
        val port = server.baseUrl.substringAfterLast(':').toInt()
        val head = "POST /upload?path=/ HTTP/1.1\r\nHost: x\r\n$headers" +
            "Content-Type: multipart/form-data; boundary=b\r\nContent-Length: 100000000\r\n\r\n" +
            "--b\r\nContent-Disposition: form-data; name=\"file_to_upload\"; filename=\"$name\"\r\n\r\n"
        Socket("127.0.0.1", port).use { socket ->
            val output = socket.getOutputStream()
            output.write(head.toByteArray())
            // The server ignores an upload that ends before it has started to store it.
            output.write(ByteArray(5_000_000))
        }
    }

    /**
     * The server collects an upload in another folder, and deletes that file when the upload fails. But it never gets
     * there if the connection is reset instead of closed.
     */
    @Test
    fun `uploads that the app cancels leave nothing on the server`() {
        val served = folder.newFolder("served")
        val temporary = folder.newFolder("temporary")
        MiniserveProcess.start(version, served, "-u", "--temp-directory", temporary.path).use { server ->
            runBlocking {
                val file = UploadFile.prepare("a.bin") { Zeros(200_000_000) }
                repeat(5) {
                    launch(Dispatchers.IO) {
                        // More than all buffers on the way can hold, so the server has stored some of it.
                        server.api().upload(RemotePath.ROOT, file) { sent -> if (sent > 50_000_000) cancel() }
                    }.join()
                }
            }
            awaitTrue { temporary.list()?.size == 0 }
            assertEquals(emptyList<String>(), served.list()?.toList())
        }
    }

    private fun awaitTrue(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000
        while (!condition()) {
            if (System.nanoTime() > deadline) throw AssertionError("Not within 10 seconds")
            Thread.sleep(50)
        }
    }

    @Test
    fun `a taken name is reported although the file is still being sent`() {
        folder.root.write("a.bin", "original")
        val size = 60_000_000L

        MiniserveProcess.start(version, folder.root, "-u").use { server ->
            val error = serverErrorOf {
                server.api().upload(RemotePath.ROOT, UploadFile.prepare("a.bin") { Zeros(size) })
            }
            assertEquals(ServerError.NameTaken("a.bin"), error)
            assertEquals("original", folder.root.resolve("a.bin").readText())
        }
    }

    @Test
    fun `a server without uploads refuses`() {
        MiniserveProcess.start(version, folder.root).use { server ->
            val file = UploadFile.of("a.txt", ByteArray(1))
            val result = runCatching { runBlocking { server.api().upload(RemotePath.ROOT, file) } }
            assertTrue("$result", result.isFailure || result.getOrNull() == ChangeResult.UNCONFIRMED)
            assertNull(folder.root.list()?.firstOrNull())
        }
    }

    private class Zeros(private var left: Long) : InputStream() {
        override fun read(): Int = if (left == 0L) -1 else 0.also { left-- }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left == 0L) return -1
            val count = minOf(len.toLong(), left).toInt()
            b.fill(0, off, off + count)
            left -= count
            return count
        }
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun versions() = MiniserveVersion.entries
    }
}
