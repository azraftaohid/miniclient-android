package me.azraftaohid.miniclient.transfers

import java.io.IOException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.RemoteRef
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.editing.FakeMiniserve
import me.azraftaohid.miniclient.editing.lostAnswer
import me.azraftaohid.miniclient.editing.quickWebServer
import me.azraftaohid.miniclient.editing.runInTime
import me.azraftaohid.miniclient.protocol.address
import me.azraftaohid.miniclient.storage.newKey
import mockwebserver3.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Uploads: existing names, confirmation and lost connections (`INV-22`, `INV-24`, `INV-26`, `OD-18`, `XFER-02`). */
class UploadTaskTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val nas = FakeMiniserve()
    private val server = quickWebServer(nas)
    private val key = newKey()
    private val sources = SourcesInMemory()
    private val waits: MutableList<Long> = Collections.synchronizedList(mutableListOf())
    @Volatile private var wait: suspend () -> Unit = {}
    private lateinit var app: TransferSetup

    @Before
    fun start() {
        server.start()
        app = newApp()
        runInTime { app.addServer(server.address()) }
    }

    @After
    fun stop() {
        app.close()
        server.close()
        // Whatever a test is about, uploads never do this.
        assertEquals("A file was downloaded or deleted", emptyList<String>(), nas.log.filter { it.isForbidden })
    }

    private val String.isForbidden get() = startsWith("read") || startsWith("delete")

    private fun newApp() = TransferSetup(folder.root, sources, key) { duration ->
        waits += duration.inWholeSeconds
        wait()
    }

    private fun test(block: suspend CoroutineScope.() -> Unit) = runInTime(block)

    private suspend fun upload(name: String, content: String, ifExists: ExistingName = ExistingName.ASK): String =
        app.upload(name, content.toByteArray(), ifExists)

    private suspend fun assertCompletes(id: String, name: String, message: String? = null) {
        val item = app.awaitEnd(id)
        assertEquals(Triple(TransferState.COMPLETED, name, message), Triple(item.state, item.name, item.message))
    }

    private suspend fun assertFails(id: String, error: ServerError) {
        val item = app.awaitEnd(id)
        assertEquals(TransferState.FAILED to error.message, item.state to item.message)
    }

    private fun kept(name: String, copy: String) = "The server kept the existing \"$name\" and stored this file as \"$copy\"."

    // Free names

    @Test
    fun `a free name needs only the receipt`() = test {
        val id = upload("a.txt", "new")
        assertCompletes(id, "a.txt")
        assertEquals(3L, app.queue.find(id)?.size)
        assertEquals(mapOf("a.txt" to "new"), nas.contents())
        assertEquals(listOf("list", "check a.txt", "upload a.txt"), nas.log.toList())
    }

    @Test
    fun `open views of the folder reload after an upload`() = test {
        val folders = mutableListOf<RemoteRef>()
        val files = mutableListOf<RemoteRef>()
        val watching = listOf(
            launch { app.files.changedFolders.toList(folders) }, launch { app.files.changedFiles.toList(files) },
        )
        delay(100)
        nas.folders += "sub"
        app.awaitEnd(app.upload("a.txt", ByteArray(1), folder = RemotePath(listOf("sub"))))
        while (folders.isEmpty() || files.isEmpty()) delay(10)
        assertEquals(listOf(RemoteRef("a", RemotePath(listOf("sub")))), folders)
        assertEquals(listOf(RemoteRef("a", RemotePath(listOf("sub", "a.txt")))), files)
        watching.forEach { it.cancel() }
    }

    @Test
    fun `without a receipt, the headers tell whether the file has arrived`() = test {
        // Something between the app and the server hides the answer.
        nas.answer = { action, response -> if (action.startsWith("upload")) MockResponse(body = "OK") else response }
        assertCompletes(upload("a.txt", "new"), "a.txt")

        nas.instead = { if (it.startsWith("upload")) MockResponse(body = "Log in") else null }
        assertFails(upload("b.txt", "new"), ServerError.NotConfirmed)
        assertEquals(setOf("a.txt"), nas.contents().keys)
    }

    @Test
    fun `a folder that takes no uploads says so before anything is sent`() = test {
        nas.canUpload = false
        assertFails(upload("a.txt", "new"), ServerError.UploadsNotAllowed)
        assertEquals(emptyList<String>(), nas.uploads)
    }

    // Existing names

    @Test
    fun `an existing file is never replaced without a decision`() = test {
        nas.files["a.txt"] = "old"
        val id = upload("a.txt", "new")
        val asking = app.awaitState(id, TransferState.NEEDS_DECISION)
        assertEquals(ServerError.NameTaken("a.txt").message, asking.message)
        assertEquals(emptyList<String>(), nas.uploads)
        app.engine.continueUnfinished()
        app.engine.networkAvailable()

        // Also after a restart, it is still a question.
        app.close()
        app.awaitClosed()
        app = newApp()
        assertEquals(asking, app.engine.items.first().single())
        assertEquals(1, app.engine.countUnfinished("a"))
        app.engine.continueUnfinished()
        assertEquals(emptyList<String>(), nas.uploads)
        assertEquals("old", nas.files["a.txt"])

        app.engine.decide(id, ExistingName.REPLACE)
        assertCompletes(id, "a.txt")
        assertEquals("new", nas.files["a.txt"])
    }

    @Test
    fun `a name that the page does not show is still taken`() = test {
        // For example, the server hides the file, or does not tell upper from lower case.
        nas.files["a.txt"] = "old"
        nas.instead = { if (it == "list") FakeMiniserve().run { listPage() } else null }
        app.awaitState(upload("a.txt", "new"), TransferState.NEEDS_DECISION)
        assertCompletes(upload("a.txt", "new", ExistingName.KEEP_BOTH), "a-1.txt")
        assertEquals("old", nas.files["a.txt"])
    }

    /** The page of an empty folder. */
    private fun FakeMiniserve.listPage(): MockResponse {
        val other = quickWebServer(this).apply { start() }
        val html = other.use { it.url("/").toUrl().readText() }
        return MockResponse.Builder().setHeader("Content-Type", "text/html").body(html).build()
    }

    @Test
    fun `keeping both uses the first free name`() = test {
        nas.duplicates = FakeMiniserve.Duplicates.ERROR
        nas.files.putAll(mapOf("a.txt" to "old", "a-1.txt" to "old", ".env" to "old"))
        nas.folders += "a-2.txt"
        assertCompletes(upload("a.txt", "new", ExistingName.KEEP_BOTH), "a-3.txt")
        assertCompletes(upload(".env", "new", ExistingName.KEEP_BOTH), ".env-1")
        assertCompletes(upload("b.txt", "new", ExistingName.KEEP_BOTH), "b.txt")
        assertEquals("old", nas.files["a.txt"])
    }

    @Test
    fun `skipping sends nothing`() = test {
        nas.files["a.txt"] = "old"
        val item = app.awaitEnd(upload("a.txt", "new", ExistingName.SKIP))
        assertEquals(TransferState.CANCELLED to "Skipped, because \"a.txt\" already exists.", item.state to item.message)
        assertEquals(emptyList<String>(), nas.uploads)
    }

    @Test
    fun `replacing compares the headers`() = test {
        nas.files["a.txt"] = "old"
        assertCompletes(upload("a.txt", "new", ExistingName.REPLACE), "a.txt")
        assertEquals("new", nas.files["a.txt"])
        assertEquals(listOf("list", "check a.txt", "upload a.txt", "check a.txt"), nas.log.toList())
    }

    @Test
    fun `a server that refuses to replace fails the upload, and nothing is deleted`() = test {
        nas.duplicates = FakeMiniserve.Duplicates.ERROR
        nas.files["a.txt"] = "old"
        assertFails(upload("a.txt", "new", ExistingName.REPLACE), ServerError.ReplaceRefused("a.txt"))
        assertEquals(mapOf("a.txt" to "old"), nas.contents())
        assertEquals(emptyList<Long>(), waits.toList())
    }

    @Test
    fun `a server that renames is not taken for one that replaces`() = test {
        nas.duplicates = FakeMiniserve.Duplicates.RENAME
        // One of the same size was there before, and is not the new one.
        nas.files.putAll(mapOf("a.txt" to "old", "a-1.txt" to "abc"))
        assertCompletes(upload("a.txt", "new", ExistingName.REPLACE), "a-2.txt", kept("a.txt", "a-2.txt"))
        assertEquals(mapOf("a.txt" to "old", "a-1.txt" to "abc", "a-2.txt" to "new"), nas.contents())
    }

    @Test
    fun `folders and links are not replaced`() = test {
        nas.files["target"] = "old"
        nas.links["link"] = "target"
        nas.folders += "folder"
        for (name in listOf("link", "folder")) {
            assertFails(upload(name, "new", ExistingName.REPLACE), ServerError.NotReplaceable(name))
        }
        assertEquals(emptyList<String>(), nas.uploads)
    }

    @Test
    fun `a name that somebody takes at the last moment is asked about too`() = test {
        nas.duplicates = FakeMiniserve.Duplicates.ERROR
        var isFirst = true
        nas.before = {
            if (it == "upload a.txt" && isFirst) {
                isFirst = false
                // The same size as the upload. The app must not think that this is its own file.
                nas.change("a.txt", "xxx")
            }
        }
        val id = upload("a.txt", "new")
        app.awaitState(id, TransferState.NEEDS_DECISION)
        app.engine.decide(id, ExistingName.KEEP_BOTH)
        assertCompletes(id, "a-1.txt")
        assertEquals("xxx", nas.files["a.txt"])
    }

    @Test
    fun `two uploads of the same name do not replace each other`() = test {
        val gate = CountDownLatch(1)
        nas.before = { if (it == "upload a.txt") gate.await(10, TimeUnit.SECONDS) }
        val first = upload("a.txt", "first")
        while ("upload a.txt" !in nas.log) delay(10)
        val asking = upload("a.txt", "second")
        val keeping = upload("a.txt", "third", ExistingName.KEEP_BOTH)
        assertCompletes(keeping, "a-1.txt")
        gate.countDown()
        assertCompletes(first, "a.txt")
        app.awaitState(asking, TransferState.NEEDS_DECISION)
        assertEquals(mapOf("a.txt" to "first", "a-1.txt" to "third"), nas.contents())
    }

    // Lost connections

    /** Loses the answer to the first upload, after the server has stored the file. */
    private fun loseFirstAnswer() {
        var isFirst = true
        nas.answer = { action, response ->
            if (action.startsWith("upload") && isFirst) lostAnswer().also { isFirst = false } else response
        }
    }

    @Test
    fun `a file that has arrived is not sent again`() = test {
        for (duplicates in FakeMiniserve.Duplicates.entries) {
            nas.clear()
            nas.log.clear()
            nas.duplicates = duplicates
            loseFirstAnswer()
            assertCompletes(upload("a.txt", "new"), "a.txt")
            assertEquals("$duplicates", listOf("upload a.txt"), nas.uploads)
            assertEquals(mapOf("a.txt" to "new"), nas.contents())
        }
    }

    @Test
    fun `a replacement that has arrived is not sent again`() = test {
        nas.files["a.txt"] = "old"
        loseFirstAnswer()
        assertCompletes(upload("a.txt", "new", ExistingName.REPLACE), "a.txt")
        assertEquals(listOf("upload a.txt"), nas.uploads)

        nas.duplicates = FakeMiniserve.Duplicates.RENAME
        nas.files["b.txt"] = "old"
        loseFirstAnswer()
        assertCompletes(upload("b.txt", "new", ExistingName.REPLACE), "b-1.txt", kept("b.txt", "b-1.txt"))
        assertEquals(listOf("upload a.txt", "upload b.txt"), nas.uploads)
    }

    @Test
    fun `a file that has not arrived is sent again, and read for its hash only once`() = test {
        var isFirst = true
        nas.instead = { if (it.startsWith("upload") && isFirst) lostAnswer().also { isFirst = false } else null }
        assertCompletes(upload("a.txt", "new"), "a.txt")
        assertEquals(listOf(2L), waits.toList())
        assertEquals(listOf("upload a.txt", "upload a.txt"), nas.uploads)
        assertEquals("One hash and two uploads", 3, sources.opened.size)
    }

    @Test
    fun `a killed app finds out whether its file has arrived`() = test {
        for ((name, hasArrived) in mapOf("a.txt" to true, "b.txt" to false)) {
            val isWaiting = CompletableDeferred<Unit>()
            wait = {
                isWaiting.complete(Unit)
                awaitCancellation()
            }
            nas.log.clear()
            if (hasArrived) loseFirstAnswer() else nas.instead = { if (it == "upload $name") lostAnswer() else null }
            val id = upload(name, "new")
            isWaiting.await()
            app.close()
            app.awaitClosed()
            nas.instead = { null }
            app = newApp()
            app.awaitState(id, TransferState.PAUSED)
            app.engine.continueUnfinished()
            assertCompletes(id, name)
            assertEquals(if (hasArrived) 1 else 2, nas.uploads.size)
        }
    }

    @Test
    fun `after a restart, uploads up to 25 MiB go on without the user`() = test {
        val limit = 25L * 1024 * 1024
        // The app was killed before it knew the hash, or even the size.
        for ((name, size) in listOf("small" to limit, "large" to limit + 1, "unknown" to null)) {
            sources.files[name] = SourcesInMemory.Source(name, size) { Zeros(1_000) }
            val details = UploadDetails(name, ExistingName.ASK)
            app.queue.add(
                TransferItem(name, "a", RemotePath.ROOT, TransferKind.UPLOAD, name, TransferState.PAUSED, upload = details),
            )
        }
        assertTrue(app.engine.recover())
        assertCompletes("small", "small")
        for (id in listOf("large", "unknown")) {
            val item = app.queue.find(id)
            assertEquals(TransferState.PAUSED to TransferEngine.TAP_MESSAGE, item?.run { state to message })
        }
        assertEquals(listOf("upload small"), nas.uploads)

        app.engine.continueUnfinished()
        for (id in listOf("large", "unknown")) assertCompletes(id, id)
    }

    @Test
    fun `five lost connections end in waiting for the network`() = test {
        nas.instead = { lostAnswer() }
        app.awaitState(upload("a.txt", "new"), TransferState.WAITING_FOR_NETWORK)
        assertEquals("Reading for the hash is no progress", listOf(2L, 4L, 8L, 16L), waits.toList())
    }

    // The file on the phone

    @Test
    fun `cancelling while the hash is calculated stops within a second`() = test {
        val uri = "content://files/large"
        // Slow, like a file in a cloud. All of it would take a minute.
        val size = 400_000_000L
        sources.files[uri] = SourcesInMemory.Source("large.bin", size) {
            object : java.io.FilterInputStream(Zeros(size)) {
                override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { Thread.sleep(10) }
            }
        }
        val id = app.engine.upload(uri, RemoteRef("a", RemotePath.ROOT))
        app.awaitState(id, TransferState.HASHING)
        val progress = app.engine.progress.first { (it[id]?.bytes ?: 0) > 0 }.getValue(id)
        assertEquals(size, progress.totalBytes)
        assertTrue("$progress", progress.bytes < size)

        withTimeout(1_000) { app.engine.cancel(id) }
        assertEquals(TransferState.CANCELLED, app.queue.find(id)?.state)
        assertEquals(emptyMap<String, TransferProgress>(), app.engine.progress.value)
        assertEquals(emptyList<String>(), nas.log.toList())
    }

    @Test
    fun `a size that nobody knows, or that is wrong, does not matter`() = test {
        for ((index, size) in listOf(null, 1L, 1_000_000L).withIndex()) {
            val uri = "content://files/x$index"
            sources.files[uri] = SourcesInMemory.Source("$index.bin", size) { Zeros(200_000) }
            assertCompletes(app.engine.upload(uri, RemoteRef("a", RemotePath.ROOT)), "$index.bin")
            assertEquals(200_000, nas.files["$index.bin"]?.length)
        }
    }

    @Test
    fun `a file that cannot be read fails, and Retry reads it again`() = test {
        val uri = "content://files/x"
        sources.files[uri] = SourcesInMemory.Source("a.txt", 3) { throw IOException("Deleted") }
        val id = app.engine.upload(uri, RemoteRef("a", RemotePath.ROOT))
        assertFails(id, ServerError.UnreadableUpload)
        assertTrue(uri in sources.kept)

        sources.files[uri] = SourcesInMemory.Source("a.txt", 3) { "new".byteInputStream() }
        app.engine.retry(id)
        assertCompletes(id, "a.txt")
    }

    @Test
    fun `access is given back when nobody needs the file any more`() = test {
        val uri = sources.add("a.txt", "new".toByteArray())
        nas.files["b.txt"] = "old"
        val root = RemoteRef("a", RemotePath.ROOT)
        val asking = app.engine.upload(uri, root, name = "b.txt")
        app.awaitState(asking, TransferState.NEEDS_DECISION)
        assertCompletes(app.engine.upload(uri, root), "a.txt")
        delay(100)
        assertEquals(setOf(uri), sources.kept.toSet())

        app.engine.decide(asking, ExistingName.REPLACE)
        assertCompletes(asking, "b.txt")
        withTimeout(5.seconds) { while (sources.kept.isNotEmpty()) delay(10) }
    }

    @Test
    fun `clearing gives back access to files that were not uploaded`() = test {
        nas.canUpload = false
        val id = upload("a.txt", "text")
        app.awaitState(id, TransferState.FAILED)
        assertEquals(1, sources.kept.size)
        app.engine.clearEnded()
        assertEquals(emptySet<String>(), sources.kept)
        assertEquals(emptyList<TransferItem>(), app.engine.items.first())
    }

    @Test
    fun `a skipped file is asked about again when it is repeated`() = test {
        nas.files["a.txt"] = "old"
        val id = upload("a.txt", "new", ExistingName.SKIP)
        app.awaitState(id, TransferState.CANCELLED)
        app.engine.retry(id)
        app.awaitState(id, TransferState.NEEDS_DECISION)
        app.engine.decide(id, ExistingName.KEEP_BOTH)
        assertCompletes(id, "a-1.txt")
        assertEquals("old", nas.files["a.txt"])
    }

    @Test
    fun `deleting the server stops its uploads and gives back access`() = test {
        nas.files["a.txt"] = "old"
        app.awaitState(upload("a.txt", "new"), TransferState.NEEDS_DECISION)
        app.engine.deleteForServer("a")
        assertEquals(emptyList<TransferItem>(), app.engine.items.first())
        assertEquals(emptySet<String>(), sources.kept.toSet())
    }

    @Test
    fun `names that cannot be sent fail before the file is read`() = test {
        for (name in listOf("a/b", "a\nb", "..")) assertFails(upload(name, "x"), ServerError.InvalidName(name))
        assertEquals(emptyList<String>(), sources.opened.toList())
        val nameless = app.engine.upload(sources.add(null, ByteArray(1)), RemoteRef("a", RemotePath.ROOT))
        assertCompletes(nameless, "upload")
    }
}
