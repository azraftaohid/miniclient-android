package me.azraftaohid.miniclient.transfers

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.Scheme
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.editing.runInTime
import me.azraftaohid.miniclient.protocol.address
import me.azraftaohid.miniclient.storage.newKey
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The queue, retries, and resuming after an interruption (`INV-20`, `INV-21`, `INV-25`, `XFER-01`, `XFER-03`). */
class TransferEngineTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val server = MockWebServer()
    private val requests: MutableList<RecordedRequest> = Collections.synchronizedList(mutableListOf())
    @Volatile private var answer: (RecordedRequest) -> MockResponse = { MockResponse(code = 404) }

    /** How long the engine wanted to wait before each retry, in seconds. */
    private val waits: MutableList<Long> = Collections.synchronizedList(mutableListOf())
    @Volatile private var wait: suspend () -> Unit = {}

    private val key = newKey()
    private lateinit var app: TransferSetup

    @Before
    fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                return answer(request)
            }
        }
        server.start()
        app = newApp()
        runInTime { app.addServer(server.address()) }
    }

    @After
    fun stop() {
        app.close()
        server.close()
        // Whatever a test is about, every request has to look like this (`B-13`, `B-14`, `N-7`).
        for (request in requests) {
            assertNotNull("$request", request.url.queryParameter("download"))
            assertEquals("identity", request.headers["Accept-Encoding"])
            assertEquals(request.headers["Range"] == null, request.headers["If-Range"] == null)
        }
    }

    private fun newApp(time: TimeSource = TimeSource.Monotonic) =
        TransferSetup(folder.root, key = key, time = time) { duration: Duration ->
            waits += duration.inWholeSeconds
            wait()
        }

    private suspend fun restart(time: TimeSource = TimeSource.Monotonic) {
        app.awaitStored()
        app.close()
        app.awaitClosed()
        app = newApp(time)
    }

    private fun test(block: suspend CoroutineScope.() -> Unit) = runInTime(block)

    private fun path(vararg names: String) = RemotePath(names.toList())

    private fun bytes(size: Int, seed: Int = 1): ByteArray = Random(seed).nextBytes(size)

    private fun gzip(content: ByteArray): ByteArray = ByteArrayOutputStream().also { output ->
        GZIPOutputStream(output).use { it.write(content) }
    }.toByteArray()

    /** Where the client wants the server to begin. */
    private val RecordedRequest.start: Int
        get() = headers["Range"]?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0

    /**
     * Sends [content] from [start] on, or announces that and breaks the connection after [count] bytes.
     *
     * @param range the `Content-Range` header of the rest of a file, or null to leave it out
     */
    private fun send(
        content: ByteArray,
        start: Int = 0,
        count: Int = content.size - start,
        etag: String? = ETAG,
        range: String? = "bytes $start-${content.size - 1}/${content.size}",
    ): MockResponse.Builder = MockResponse.Builder().apply {
        code(if (start == 0) 200 else 206)
        setHeader("Content-Disposition", "attachment; filename=\"file\"")
        setHeader("Content-Type", "application/octet-stream")
        body(Buffer().write(content, start, count))
        setHeader("Content-Length", content.size - start)
        if (etag != null) setHeader("ETag", etag)
        if (start > 0 && range != null) setHeader("Content-Range", range)
        if (start + count < content.size) onResponseEnd(SocketEffect.ShutdownConnection)
    }

    private fun nothingAfter(size: Int, etag: String): MockResponse = MockResponse.Builder().code(416)
        .setHeader("Content-Disposition", "attachment; filename=\"file\"")
        .setHeader("Content-Range", "bytes */$size")
        .setHeader("ETag", etag)
        .build()

    private fun disconnect(): MockResponse =
        MockResponse.Builder().onResponseStart(SocketEffect.ShutdownConnection).build()

    /** Answers every connection with something that is not TLS. */
    private fun serverWithoutTls() = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).also { server ->
        thread(isDaemon = true) {
            try {
                while (true) server.accept().use { socket ->
                    val input = socket.getInputStream()
                    val buffer = ByteArray(10_000)
                    input.read(buffer)
                    socket.getOutputStream().write("HTTP/1.1 400 Bad Request\r\n\r\n".toByteArray())
                    while (input.read(buffer) >= 0) {
                        // Closing before the client does could destroy the answer.
                    }
                }
            } catch (_: IOException) {
                // The test is over.
            }
        }
    }

    /** Slow enough for a test to do something in between. */
    private fun MockResponse.Builder.slowly(): MockResponse =
        throttleBody(20_000, 100, TimeUnit.MILLISECONDS).build()

    /** Downloads the first [count] bytes of [content], and stops while the engine waits before its second attempt. */
    private suspend fun downloadPart(
        content: ByteArray,
        count: Int,
        name: String = "a.bin",
        serverId: String = "a",
        etag: String? = ETAG,
    ): String {
        val isWaiting = CompletableDeferred<Unit>()
        wait = {
            isWaiting.complete(Unit)
            awaitCancellation()
        }
        answer = { send(content, count = count, etag = etag).build() }
        val id = app.download(path(name), serverId = serverId)
        isWaiting.await()
        app.awaitState(id, TransferState.RETRYING)
        assertEquals(count.toLong(), unfinished(name).length())
        return id
    }

    private fun unfinished(name: String): File = app.downloads.unfinished.single { it.name == name }

    private fun published(name: String): File = app.downloads.published.single { it.name == name }

    private suspend fun awaitProgress(id: String) = app.engine.progress.first { (it[id]?.bytes ?: 0) > 0 }.getValue(id)

    // Downloading

    @Test
    fun `a file is visible only when it is complete`() = test {
        val content = bytes(200_000)
        answer = { send(content).slowly() }
        val id = app.download(path("docs", "a.bin"))
        awaitProgress(id)
        assertEquals(emptyList<File>(), app.downloads.published)
        assertEquals("a.bin", app.downloads.unfinished.single().name)

        val item = app.awaitEnd(id)
        assertEquals(TransferState.COMPLETED to null, item.state to item.message)
        assertEquals(200_000L, item.size)
        assertArrayEquals(content, published("a.bin").readBytes())
        assertEquals(emptyList<File>(), app.downloads.unfinished)
        assertTrue(app.downloads.isPublished(requireNotNull(item.uri)))
        app.engine.progress.first { id !in it }
        assertEquals(listOf("/docs/a.bin?download=true"), requests.map { it.target })
    }

    @Test
    fun `files and archives get their own type`() = test {
        val zip = ByteArrayOutputStream().also { output ->
            ZipOutputStream(output).use {
                it.putNextEntry(ZipEntry("docs/a.txt"))
                it.write(bytes(1_000))
            }
        }.toByteArray()
        val tarGz = gzip(bytes(1_000))
        val contents = mapOf("zip" to zip, "tar_gz" to tarGz, "tar" to bytes(2_048), "true" to bytes(10))
        answer = { send(contents.getValue(requireNotNull(it.url.queryParameter("download"))), etag = null).build() }

        val ids = listOf(TransferKind.DOWNLOAD_ZIP, TransferKind.DOWNLOAD_TAR_GZ, TransferKind.DOWNLOAD_TAR)
            .map { app.download(path("docs"), it) } + app.download(path("report.pdf"))
        for (id in ids) assertEquals(TransferState.COMPLETED to null, app.awaitEnd(id).run { state to message })

        val types = mapOf(
            "docs.zip" to "application/zip", "docs.tar.gz" to "application/gzip", "docs.tar" to "application/x-tar",
            "report.pdf" to "application/pdf",
        )
        assertEquals(types, app.downloads.mimeTypes.toMap())
        assertEquals(types.keys, app.downloads.published.map { it.name }.toSet())
        assertArrayEquals(zip, published("docs.zip").readBytes())
        assertArrayEquals(tarGz, published("docs.tar.gz").readBytes())
        assertEquals(
            setOf("/docs/?download=zip", "/docs/?download=tar_gz", "/docs/?download=tar", "/report.pdf?download=true"),
            requests.map { it.target }.toSet(),
        )
    }

    @Test
    fun `an archive that the server could not finish fails and leaves nothing`() = test {
        for ((kind, content) in listOf(
            TransferKind.DOWNLOAD_ZIP to ByteArray(0),
            TransferKind.DOWNLOAD_ZIP to bytes(1_000),
            TransferKind.DOWNLOAD_TAR_GZ to ByteArray(0),
            TransferKind.DOWNLOAD_TAR_GZ to bytes(1_000),
            TransferKind.DOWNLOAD_TAR to ByteArray(0),
        )) {
            answer = { send(content, etag = null).build() }
            val item = app.awaitEnd(app.download(path("docs"), kind))
            assertEquals("$kind", TransferState.FAILED to ServerError.BrokenArchive.message, item.state to item.message)
        }
        assertEquals(emptyList<File>(), app.downloads.published + app.downloads.unfinished)
        assertEquals("Another attempt would end in the same way", 5, requests.size)
    }

    @Test
    fun `a web page is not saved as a file`() = test {
        answer = { MockResponse.Builder().setHeader("Content-Type", "text/html").body("<h1>Log in</h1>").build() }
        val item = app.awaitEnd(app.download(path("a.bin")))
        assertEquals(TransferState.FAILED to ServerError.NotAFile.message, item.state to item.message)
        assertEquals(emptyList<File>(), app.downloads.published + app.downloads.unfinished)
        assertEquals(1, requests.size)
    }

    @Test
    fun `three transfers run at once`() = test {
        val gate = CountDownLatch(1)
        val running = AtomicInteger()
        val most = AtomicInteger()
        answer = {
            most.accumulateAndGet(running.incrementAndGet(), ::maxOf)
            gate.await(10, TimeUnit.SECONDS)
            running.decrementAndGet()
            send(bytes(10)).build()
        }
        val ids = List(8) { app.download(path("$it.bin")) }
        while (requests.size < 3) delay(10)
        // Enough for a fourth request to arrive.
        delay(300)
        val states = app.engine.items.first().map { it.state }
        val expected = List(3) { TransferState.RUNNING } + List(5) { TransferState.QUEUED }
        assertEquals(expected, states.sortedByDescending { it.ordinal })
        assertEquals(3, requests.size)

        gate.countDown()
        for (id in ids) assertEquals(TransferState.COMPLETED, app.awaitEnd(id).state)
        assertEquals(3, most.get())
    }

    // Failures

    @Test
    fun `five failures without progress end in waiting for the network`() = test {
        answer = { disconnect() }
        val id = app.download(path("a.bin"))
        val waiting = app.awaitState(id, TransferState.WAITING_FOR_NETWORK)
        assertEquals(listOf(2L, 4L, 8L, 16L), waits.toList())
        assertEquals(ServerError.ConnectionLost.message, waiting.message)
        assertTrue(waiting.state.isUnfinished)

        answer = { send(bytes(10)).build() }
        app.engine.networkAvailable()
        val item = app.awaitEnd(id)
        assertEquals(TransferState.COMPLETED to null, item.state to item.message)
    }

    @Test
    fun `a connection that cannot be made secure counts as a network failure`() = test {
        // Android reports a TLS connection that breaks in the middle like this.
        serverWithoutTls().use { socket ->
            app.addServer(ServerAddress(Scheme.HTTPS, "127.0.0.1", socket.localPort), id = "b")
            val id = app.download(path("a.bin"), serverId = "b")
            val waiting = app.awaitState(id, TransferState.WAITING_FOR_NETWORK)
            assertEquals(ServerError.SecureConnectionFailed.message, waiting.message)
        }
    }

    @Test
    fun `a flaky connection gets every byte once and waits at most a minute`() = test {
        val content = bytes(800_000)
        answer = { send(content, it.start, count = 100_000).build() }
        val item = app.awaitEnd(app.download(path("a.bin")))
        assertEquals(TransferState.COMPLETED to null, item.state to item.message)
        assertArrayEquals(content, published("a.bin").readBytes())
        assertEquals(listOf(2L, 4L, 8L, 16L, 32L, 60L, 60L), waits.toList())
        assertEquals(List(8) { it * 100_000 }, requests.map { it.start })
        assertEquals(listOf(null) + List(7) { ETAG }, requests.map { it.headers["If-Range"] })
    }

    @Test
    fun `an archive that always breaks at the same place does not go on forever`() = test {
        val archive = gzip(bytes(300_000))
        // Even if the server sends a tag, only files can continue.
        answer = { send(archive, count = 100_000).build() }
        app.awaitState(app.download(path("docs"), TransferKind.DOWNLOAD_TAR_GZ), TransferState.WAITING_FOR_NETWORK)
        // Only the first attempt has made progress.
        assertEquals(listOf(2L, 4L, 8L, 16L, 32L), waits.toList())
        assertEquals(List(6) { null }, requests.map { it.headers["Range"] })
        assertEquals(emptyList<File>(), app.downloads.published)
    }

    @Test
    fun `other errors are final, and Retry continues`() = test {
        val content = bytes(200_000)
        for ((code, error) in mapOf(404 to ServerError.NotFound, 401 to ServerError.PasswordRequired)) {
            val name = "$code.bin"
            val id = downloadPart(content, 100_000, name)
            wait = {}
            waits.clear()
            answer = { MockResponse(code = code) }
            app.engine.retry(id)
            val failed = app.awaitEnd(id)
            assertEquals(TransferState.FAILED to error.message, failed.state to failed.message)
            assertEquals(emptyList<Long>(), waits.toList())
            assertEquals(100_000L, unfinished(name).length())

            answer = { send(content, it.start).build() }
            app.engine.retry(id)
            assertEquals(TransferState.COMPLETED to null, app.awaitEnd(id).run { state to message })
            assertEquals(100_000, requests.last().start)
            assertArrayEquals(content, published(name).readBytes())
        }
    }

    @Test
    fun `transfers that fail at once are never stuck`() = test {
        // There is no such server, so this does not even need the network.
        val ids = List(50) { app.download(path("$it.bin"), serverId = "deleted") }
        for (id in ids) assertEquals(TransferState.FAILED, app.awaitEnd(id).state)
        assertEquals(ids, app.engine.items.first().map { it.id })
        assertEquals(0, requests.size)
    }

    @Test
    fun `the reason is shown if Android refuses to create the file`() = test {
        answer = { send(bytes(10)).build() }
        app.downloads.refusal = "Failed to build unique file"
        val id = app.download(path("a.bin"))
        val item = app.awaitEnd(id)
        assertEquals(TransferState.FAILED, item.state)
        assertTrue("${item.message}", "Failed to build unique file" in item.message.orEmpty())
        assertEquals(emptyList<Long>(), waits.toList())

        app.downloads.refusal = null
        app.engine.retry(id)
        assertEquals(TransferState.COMPLETED to null, app.awaitEnd(id).run { state to message })
    }

    @Test
    fun `a full phone ends the transfer and gets its space back`() = test {
        answer = { send(bytes(100_000)).build() }
        app.downloads.onWrite = { throw IOException("No space left on device") }
        val item = app.awaitEnd(app.download(path("a.bin")))
        assertEquals(TransferState.FAILED to ServerError.CannotStore.message, item.state to item.message)
        assertEquals(emptyList<File>(), app.downloads.published + app.downloads.unfinished)
        assertEquals(emptyList<Long>(), waits.toList())
    }

    @Test
    fun `a defect in the app does not leave a transfer without an end`() = test {
        answer = { send(bytes(100_000)).build() }
        app.downloads.onWrite = { error("A defect") }
        assertEquals(TransferState.FAILED, app.awaitEnd(app.download(path("a.bin"))).state)
    }

    // Cancelling

    @Test
    fun `cancelling stops the request within a second and deletes the file`() = test {
        val content = bytes(2_000_000)
        answer = { send(content).slowly() }
        val id = app.download(path("a.bin"))
        awaitProgress(id)
        assertEquals(1, app.clients.activeConnections)
        withTimeout(1_000) { app.engine.cancel(id) }
        assertEquals(0, app.clients.activeConnections)
        assertEquals(TransferState.CANCELLED, app.awaitEnd(id).state)
        assertEquals(emptyList<File>(), app.downloads.published + app.downloads.unfinished)
        app.engine.progress.first { id !in it }

        answer = { send(content, it.start).build() }
        app.engine.retry(id)
        assertEquals(TransferState.COMPLETED to null, app.awaitEnd(id).run { state to message })
        assertEquals("Nothing is left to continue from", 0, requests.last().start)
        assertArrayEquals(content, published("a.bin").readBytes())
    }

    @Test
    fun `transfers can be cancelled while they wait`() = test {
        val gate = CountDownLatch(1)
        answer = {
            gate.await(10, TimeUnit.SECONDS)
            send(bytes(10)).build()
        }
        val running = List(3) { app.download(path("$it.bin")) }
        while (requests.size < 3) delay(10)
        val queued = app.download(path("queued.bin"))
        withTimeout(1_000) { app.engine.cancel(queued) }
        gate.countDown()
        for (id in running) assertEquals(TransferState.COMPLETED, app.awaitEnd(id).state)
        assertEquals(TransferState.CANCELLED, app.awaitEnd(queued).state)
        assertEquals(3, requests.size)

        val retrying = downloadPart(bytes(200_000), 100_000)
        withTimeout(1_000) { app.engine.cancel(retrying) }
        assertEquals(TransferState.CANCELLED, app.awaitEnd(retrying).state)
        assertEquals(emptyList<File>(), app.downloads.unfinished)
    }

    @Test
    fun `a completed file is never deleted or downloaded again`() = test {
        answer = { send(bytes(10)).build() }
        val id = app.download(path("a.bin"))
        val item = app.awaitEnd(id)
        app.engine.cancel(id)
        app.engine.retry(id)
        app.engine.continueUnfinished()
        assertEquals(item, app.queue.find(id))
        assertEquals(1, app.downloads.published.size)
        assertEquals(1, requests.size)
    }

    @Test
    fun `everything that is active can be cancelled at once`() = test {
        val waiting = waitForNetwork("waiting.bin")
        val content = bytes(2_000_000)
        answer = { send(content).slowly() }
        val active = List(4) { app.download(path("$it.bin")) }
        awaitProgress(active.first())

        withTimeout(1_000) { app.engine.cancelActive() }
        assertEquals(List(4) { TransferState.CANCELLED }, active.map { app.queue.find(it)?.state })
        assertEquals(TransferState.WAITING_FOR_NETWORK, app.queue.find(waiting)?.state)
        assertEquals(emptyList<File>(), app.downloads.published + app.downloads.unfinished)
        assertFalse(app.engine.hasWork.first())
    }

    @Test
    fun `clearing forgets what has ended, and keeps only completed files`() = test {
        val content = bytes(300_000)
        answer = { send(content).build() }
        val completed = app.download(path("completed.bin")).also { app.awaitEnd(it) }
        // Its first part stays on the phone, so that Retry can continue.
        answer = { if (it.start == 0) send(content, count = 100_000).build() else MockResponse(code = 404) }
        val failed = app.download(path("failed.bin")).also { app.awaitState(it, TransferState.FAILED) }
        assertEquals("failed.bin", app.downloads.unfinished.single().name)
        val waiting = waitForNetwork("waiting.bin")
        assertEquals(app.queue.find(completed)?.uri, app.engine.downloadedFile(completed))
        assertNull(app.engine.downloadedFile(failed))

        app.engine.clearEnded()
        assertEquals(listOf(waiting), app.engine.items.first().map { it.id })
        assertEquals(listOf("completed.bin"), app.downloads.published.map { it.name })
        assertEquals(emptyList<File>(), app.downloads.unfinished)

        app.engine.cancelUnfinished()
        assertEquals(TransferState.CANCELLED, app.queue.find(waiting)?.state)
    }

    // Working in the background

    /** Returns the ID of a download that has given up on the network. */
    private suspend fun waitForNetwork(name: String): String {
        answer = { disconnect() }
        return app.download(path(name)).also { app.awaitState(it, TransferState.WAITING_FOR_NETWORK) }
    }

    @Test
    fun `there is work until the last transfer ends or waits`() = test {
        assertFalse(app.engine.hasWork.first())
        waitForNetwork("waiting.bin")
        assertFalse(app.engine.hasWork.first())

        val gate = CountDownLatch(1)
        answer = {
            gate.await(10, TimeUnit.SECONDS)
            send(bytes(10)).build()
        }
        val ids = List(4) { app.download(path("$it.bin")) }
        assertTrue(app.engine.hasWork.first())
        gate.countDown()
        for (id in ids) app.awaitEnd(id)
        app.engine.hasWork.first { !it }

        // A few seconds until the next attempt are still work.
        downloadPart(bytes(200_000), 100_000)
        assertTrue(app.engine.hasWork.first())
    }

    @Test
    fun `transfers that Android stops in the background wait and continue`() = test {
        val waiting = waitForNetwork("waiting.bin")
        val content = bytes(300_000)
        answer = { send(content).slowly() }
        val active = List(4) { app.download(path("$it.bin")) }
        awaitProgress(active.first())

        withTimeout(1_000) { app.engine.pauseInBackground().join() }
        for (id in active) {
            val item = app.queue.find(id)
            assertEquals(TransferState.PAUSED to TransferEngine.BACKGROUND_MESSAGE, item?.run { state to message })
        }
        assertEquals(TransferState.WAITING_FOR_NETWORK, app.queue.find(waiting)?.state)
        assertFalse(app.engine.hasWork.first())
        assertEquals(0, app.clients.activeConnections)

        val before = requests.size
        val position = unfinished("0.bin").length().toInt()
        assertNotEquals(0, position)
        app.engine.networkAvailable()
        app.awaitState(waiting, TransferState.COMPLETED)
        assertEquals("Only the one that waits for the network goes on", before + 1, requests.size)

        answer = { send(content, it.start).build() }
        app.engine.continueUnfinished()
        for (id in active) assertEquals(TransferState.COMPLETED to null, app.awaitEnd(id).run { state to message })
        assertEquals(position, requests.drop(before).single { it.target.startsWith("/0.bin") }.start)
        assertArrayEquals(content, published("0.bin").readBytes())
    }

    /** Android's time limit for the background ends only the service (`A-12`). The recovery job still runs. */
    @Test
    fun `what Android has stopped goes on in the recovery job if it can resume`() = test {
        val content = bytes(300_000)
        answer = { send(content).slowly() }
        val id = app.download(path("a.bin"))
        awaitProgress(id)
        app.engine.pauseInBackground().join()
        assertEquals(TransferState.PAUSED, app.queue.find(id)?.state)

        answer = { send(content, it.start).build() }
        assertFalse(app.engine.recover())
        assertEquals(TransferState.COMPLETED to null, app.awaitEnd(id).run { state to message })
        assertNotEquals(0, requests.last().start)
    }

    // Restarting the app

    @Test
    fun `a restart keeps the queue, and transfers continue where they were`() = test {
        val content = bytes(300_000)
        answer = { send(content).build() }
        val completed = app.download(path("completed.bin")).also { app.awaitEnd(it) }
        val interrupted = downloadPart(content, 100_000)
        answer = { send(content).slowly() }
        val running = app.download(path("running.bin"))
        awaitProgress(running)
        val before = requests.size

        restart()
        val restored = app.engine.items.first()
        assertEquals(listOf(completed, interrupted, running), restored.map { it.id })
        assertEquals(
            listOf(TransferState.COMPLETED, TransferState.PAUSED, TransferState.PAUSED), restored.map { it.state },
        )
        assertTrue("$restored", restored.drop(1).none { it.message.isNullOrBlank() })
        assertEquals(2, app.engine.countUnfinished("a"))

        // Whoever has started the app decides what goes on (`A-11`).
        app.engine.networkAvailable()
        delay(300)
        assertEquals(before, requests.size)

        val positions = listOf("a.bin", "running.bin").associateWith { unfinished(it).length().toInt() }
        assertNotEquals(0, positions["running.bin"])
        answer = { send(content, it.start).build() }
        app.engine.continueUnfinished()
        for (id in listOf(interrupted, running)) {
            assertEquals(TransferState.COMPLETED to null, app.awaitEnd(id).run { state to message })
        }
        val resumed = requests.drop(before)
        assertEquals(positions, resumed.associate { it.url.pathSegments.last() to it.start })
        for (name in positions.keys) assertArrayEquals(content, published(name).readBytes())
    }

    @Test
    fun `without the user, only what can resume or is small goes on after a restart`() = test {
        val content = bytes(300_000)
        val interrupted = downloadPart(content, 100_000)
        answer = { send(content).slowly() }
        val archive = app.download(path("docs"), TransferKind.DOWNLOAD_ZIP)
        awaitProgress(archive)
        assertTrue(app.engine.needsRecovery.first())

        restart()
        val before = requests.size
        answer = { send(content, it.start).build() }
        assertTrue("The archive waits for a tap", app.engine.recover())
        assertEquals(TransferState.COMPLETED to null, app.awaitEnd(interrupted).run { state to message })
        val waiting = TransferState.PAUSED to TransferEngine.TAP_MESSAGE
        assertEquals(waiting, app.queue.find(archive)?.run { state to message })
        assertEquals(100_000, requests.drop(before).single().start)
        assertFalse("The user is told only once", app.engine.recover())
        assertTrue(app.engine.needsRecovery.first())

        app.engine.cancel(archive)
        assertFalse(app.engine.needsRecovery.first())
    }

    @Test
    fun `a file that was published just before the app was killed is complete`() = test {
        answer = { send(bytes(10)).build() }
        val id = app.download(path("a.bin"))
        app.awaitEnd(id)
        app.queue.update(id) { it.copy(state = TransferState.RUNNING) }

        restart()
        app.awaitState(id, TransferState.PAUSED)
        app.engine.continueUnfinished()
        assertEquals(TransferState.COMPLETED to null, app.awaitEnd(id).run { state to message })
        assertEquals(1, app.downloads.published.size)
        assertEquals(1, requests.size)
    }

    // Resuming (`INV-20`)

    @Test
    fun `an unfinished file that Android has removed starts again`() = test {
        val content = bytes(200_000)
        val id = downloadPart(content, 100_000)
        check(unfinished("a.bin").delete())
        answer = { send(content, it.start).build() }
        app.engine.retry(id)
        assertEquals(TransferState.COMPLETED to null, app.awaitEnd(id).run { state to message })
        assertEquals(listOf(0, 0), requests.map { it.start })
        assertArrayEquals(content, published("a.bin").readBytes())
    }

    /**
     * Interrupts a download of [old] after 100,000 bytes, and answers the attempt to continue it with [second]. From
     * then on, the server has [new]. Checks that the result is exactly [new], and returns how many requests that took.
     */
    private suspend fun continueWith(
        second: MockResponse,
        new: ByteArray,
        old: ByteArray = bytes(200_000),
        etag: String = ETAG,
    ): Int {
        val id = downloadPart(old, 100_000, etag = etag)
        val answers = ArrayDeque(listOf(second))
        answer = { answers.removeFirstOrNull() ?: send(new, it.start, etag = NEW_ETAG).build() }
        app.engine.retry(id)
        val item = app.awaitEnd(id)
        assertEquals(TransferState.COMPLETED to null, item.state to item.message)
        assertArrayEquals(new, published("a.bin").readBytes())
        assertEquals(new.size.toLong(), item.size)
        assertEquals(emptyList<File>(), app.downloads.unfinished)
        // A rest that does not fit is asked for only once.
        for (request in requests.drop(2)) assertEquals(0, request.start)
        return requests.size
    }

    @Test
    fun `a new version replaces what was there`() = test {
        val new = bytes(200_000, seed = 2)
        assertEquals("The answer already is the whole file", 2, continueWith(send(new, etag = NEW_ETAG).build(), new))
        assertEquals(100_000, requests[1].start)
        assertEquals(ETAG, requests[1].headers["If-Range"])
    }

    @Test
    fun `the rest of another version is refused`() = test {
        // Upstream miniserve does this (`N-7`).
        val new = bytes(200_000, seed = 2)
        assertEquals(3, continueWith(send(new, start = 100_000, etag = NEW_ETAG).build(), new))
    }

    @Test
    fun `a rest from another position is refused`() = test {
        val content = bytes(200_000)
        assertEquals(3, continueWith(send(content, start = 99_999).build(), content))
    }

    @Test
    fun `a rest without a position is refused`() = test {
        val content = bytes(200_000)
        assertEquals(3, continueWith(send(content, start = 100_000, range = null).build(), content))
    }

    @Test
    fun `a file that has become shorter starts again`() = test {
        assertEquals(3, continueWith(nothingAfter(50_000, NEW_ETAG), bytes(50_000, seed = 2)))
    }

    @Test
    fun `a file that was complete already needs no more bytes`() = test {
        // The first answer had announced one more byte, so that the app did not know.
        val content = bytes(100_001)
        assertEquals(2, continueWith(nothingAfter(100_000, ETAG), content.copyOf(100_000), old = content))
        assertEquals(100_000, requests[1].start)
    }

    @Test
    fun `a file without a reliable tag starts again`() = test {
        val content = bytes(200_000)
        assertEquals(2, continueWith(send(content).build(), content, etag = "W/\"1\""))
        assertNull(requests[1].headers["Range"])
    }

    // Progress

    @Test
    fun `progress is shown at most every 100 milliseconds`() = test {
        val time = TestTimeSource()
        restart(time)
        val content = bytes(400_000)
        answer = { send(content).slowly() }
        val id = app.download(path("a.bin"))
        val first = awaitProgress(id)
        assertEquals(400_000L, first.totalBytes)
        // The file goes on arriving, but the clock stands still.
        delay(500)
        assertEquals(first, app.engine.progress.value[id])

        time += 100.milliseconds
        val second = app.engine.progress.first { it[id] != first }.getValue(id)
        assertTrue("$first $second", second.bytes > first.bytes)
        assertEquals(TransferState.COMPLETED, app.awaitEnd(id).state)
    }

    @Test
    fun `the speed does not count what was there before`() = test {
        val content = bytes(1_300_000)
        val id = downloadPart(content, 1_000_000)
        val time = TestTimeSource()
        restart(time)
        answer = { send(content, it.start).slowly() }
        app.engine.continueUnfinished()
        val first = awaitProgress(id)
        assertTrue("$first", first.bytes >= 1_000_000)
        time += 1.seconds
        val second = app.engine.progress.first { it[id] != first }.getValue(id)
        assertTrue("$second", second.bytesPerSecond in 1L..300_000L)
        assertTrue("$first", first.bytesPerSecond <= 300_000)
    }

    // Deleting a server, and storage problems

    @Test
    fun `everything unfinished goes with its server`() = test {
        app.addServer(server.address(), id = "b")
        val content = bytes(200_000)
        answer = { send(content).build() }
        for (id in listOf("a", "b")) app.awaitEnd(app.download(path("done-$id.bin"), serverId = id))
        for (id in listOf("a", "b")) downloadPart(content, 100_000, "part-$id.bin", id)
        answer = { send(content).slowly() }
        awaitProgress(app.download(path("running-a.bin")))
        assertEquals(2 to 1, app.engine.countUnfinished("a") to app.engine.countUnfinished("b"))

        withTimeout(1_000) { app.engine.deleteForServer("a") }
        assertEquals(0 to 1, app.engine.countUnfinished("a") to app.engine.countUnfinished("b"))
        assertEquals(listOf("done-b.bin", "part-b.bin"), app.engine.items.first().map { it.name })
        assertEquals(listOf("done-a.bin", "done-b.bin"), app.downloads.published.map { it.name })
        assertEquals(listOf("part-b.bin"), app.downloads.unfinished.map { it.name })

        restart()
        assertEquals(listOf("done-b.bin", "part-b.bin"), app.engine.items.first().map { it.name })
    }

    /** From now on, reading and writing the queue's file fail. */
    private fun breakQueueFile(): File = folder.root.resolve(TransferQueue.PATH).also {
        check(it.delete() && it.mkdir() && it.resolve("x").createNewFile())
    }

    @Test
    fun `a queue that cannot be written loses nothing while the app runs`() = test {
        val content = bytes(200_000)
        answer = { send(content).slowly() }
        val running = app.download(path("running.bin"))
        awaitProgress(running)
        val broken = breakQueueFile()
        // This one could never tell which version it holds, so it does not begin.
        val failed = app.download(path("failed.bin"))
        val item = app.awaitEnd(failed)
        assertEquals(TransferState.FAILED to ServerError.CannotStore.message, item.state to item.message)
        assertEquals(TransferState.COMPLETED to null, app.awaitEnd(running).run { state to message })
        assertEquals(emptyList<File>(), app.downloads.unfinished)

        check(broken.deleteRecursively())
        app.engine.retry(failed)
        assertEquals(TransferState.COMPLETED to null, app.awaitEnd(failed).run { state to message })
        restart()
        assertEquals(
            listOf(running to TransferState.COMPLETED, failed to TransferState.COMPLETED),
            app.engine.items.first().map { it.id to it.state },
        )
    }

    private companion object {
        const val ETAG = "\"1\""
        const val NEW_ETAG = "\"2\""
    }
}
