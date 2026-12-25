package me.azraftaohid.miniclient.contract

import java.io.File
import java.net.Socket
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.RemoteRef
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.editing.runInTime
import me.azraftaohid.miniclient.protocol.ChangeResult
import me.azraftaohid.miniclient.protocol.UploadFile
import me.azraftaohid.miniclient.protocol.serverErrorOf
import me.azraftaohid.miniclient.transfers.ExistingName
import me.azraftaohid.miniclient.transfers.ExistingName.REPLACE
import me.azraftaohid.miniclient.transfers.SourcesInMemory
import me.azraftaohid.miniclient.transfers.TransferSetup
import me.azraftaohid.miniclient.transfers.TransferState
import me.azraftaohid.miniclient.transfers.Zeros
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

    // Through the queue

    /** What the server writes down about every request. */
    private val requestLine = Regex("\"(GET|HEAD|POST) (\\S+) HTTP")

    /**
     * Runs [block] with the app connected to a server on [served]. Then the server's own log must show that the app has
     * read only folders, and has deleted nothing.
     */
    private fun transfer(
        served: File,
        vararg options: String,
        block: suspend CoroutineScope.(TransferSetup) -> Unit,
    ) = MiniserveProcess.start(version, served, "-u", "-v", *options).use { server ->
        TransferSetup(folder.newFolder()).use { app ->
            runInTime {
                app.addServer(server.access().address)
                block(app)
            }
        }
        val requests = requestLine.findAll(server.output()).map { it.groupValues[1] to it.groupValues[2] }
            .filter { (_, target) -> target != MiniserveProcess.HEALTHCHECK_PATH }.toList()
        assertTrue("$requests", requests.any { (method, target) -> method == "GET" && target.startsWith("/?") })
        val forbidden = requests.filter { (method, target) ->
            method == "GET" && !target.startsWith("/?") || target.startsWith("/rm")
        }
        assertEquals(emptyList<Pair<String, String>>(), forbidden)
    }

    private suspend fun TransferSetup.awaitResult(id: String) = awaitEnd(id).run { Triple(state, name, message) }

    @Test
    fun `replacing does what the server allows, and never downloads or deletes a file`() {
        val expected = mapOf(
            "overwrite" to Triple(TransferState.COMPLETED, "a.txt", null),
            "error" to Triple(TransferState.FAILED, "a.txt", ServerError.ReplaceRefused("a.txt").message),
            "rename" to Triple(
                TransferState.COMPLETED, "a-1.txt",
                "The server kept the existing \"a.txt\" and stored this file as \"a-1.txt\".",
            ),
        )
        for ((duplicates, result) in expected) {
            val served = folder.newFolder()
            served.write("a.txt", "old")
            transfer(served, "-o", duplicates, "-R") { app ->
                assertEquals(duplicates, result, app.awaitResult(app.upload("a.txt", "new".toByteArray(), REPLACE)))
            }
            val files = when (duplicates) {
                "overwrite" -> mapOf("a.txt" to "new")
                "error" -> mapOf("a.txt" to "old")
                else -> mapOf("a.txt" to "old", "a-1.txt" to "new")
            }
            assertEquals(duplicates, files, served.listFiles().orEmpty().associate { it.name to it.readText() })
        }
    }

    @Test
    fun `replacing a file with one of the same size and content is noticed`() {
        val served = folder.newFolder()
        served.write("a.txt", "same")
        transfer(served, "-o", "overwrite") { app ->
            val result = app.awaitResult(app.upload("a.txt", "same".toByteArray(), REPLACE))
            assertEquals(Triple(TransferState.COMPLETED, "a.txt", null), result)
        }
    }

    @Test
    fun `an existing name is asked about, or gets a number`() {
        for (duplicates in listOf("overwrite", "error", "rename")) {
            val served = folder.newFolder()
            served.write("a.txt", "old")
            transfer(served, "-o", duplicates) { app ->
                app.awaitState(app.upload("a.txt", "new".toByteArray()), TransferState.NEEDS_DECISION)
                assertEquals(listOf("a.txt"), served.list()?.toList())
                val both = app.awaitResult(app.upload("a.txt", "both".toByteArray(), ExistingName.KEEP_BOTH))
                assertEquals(Triple(TransferState.COMPLETED, "a-1.txt", null), both)
            }
            assertEquals("old" to "both", served.resolve("a.txt").readText() to served.resolve("a-1.txt").readText())
        }
    }

    @Test
    fun `cancelling a transfer in the middle leaves nothing on the server`() {
        val served = folder.newFolder("served")
        val temporary = folder.newFolder("temporary")
        transfer(served, "--temp-directory", temporary.path) { app ->
            app.sources.files["large"] = SourcesInMemory.Source("a.bin", 300_000_000) { Zeros(300_000_000) }
            val id = app.engine.upload("large", RemoteRef("a", RemotePath.ROOT))
            app.awaitState(id, TransferState.RUNNING)
            // More than all buffers on the way can hold, so the server has stored some of it.
            app.engine.progress.first {
                app.queue.find(id)?.state == TransferState.RUNNING && (it[id]?.bytes ?: 0) in 50_000_000..250_000_000
            }
            withTimeout(1_000) { app.engine.cancel(id) }
            awaitTrue { temporary.list()?.size == 0 }
            assertEquals(emptyList<String>(), served.list()?.toList())
            assertEquals(TransferState.CANCELLED, app.queue.find(id)?.state)
        }
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun versions() = MiniserveVersion.entries
    }
}
