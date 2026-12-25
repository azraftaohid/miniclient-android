package me.azraftaohid.miniclient.contract

import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import me.azraftaohid.miniclient.editing.runInTime
import me.azraftaohid.miniclient.editing.sha256Of
import me.azraftaohid.miniclient.storage.newKey
import me.azraftaohid.miniclient.transfers.TransferSetup
import me.azraftaohid.miniclient.transfers.TransferState
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Continuing a download after the app was killed (`B-10`, `N-7`, `INV-20`). */
@RunWith(Parameterized::class)
class ResumeContractTest(private val version: MiniserveVersion) {

    @get:Rule
    val folder = TemporaryFolder()

    private val served by lazy { folder.newFolder("served") }
    private val appFolder by lazy { folder.newFolder("app") }
    private val key = newKey()
    private var app: TransferSetup? = null

    @After
    fun stop() {
        app?.close()
    }

    private fun newApp() = TransferSetup(appFolder, key = key).also { app = it }

    private suspend fun TransferSetup.restart(): TransferSetup {
        close()
        awaitClosed()
        return newApp()
    }

    private fun serve(block: suspend CoroutineScope.(MiniserveProcess) -> Unit) =
        MiniserveProcess.start(version, served).use { server -> runInTime { block(server) } }

    private fun bytes(size: Int, seed: Int): ByteArray = Random(seed).nextBytes(size)

    /** Downloads `big.bin`, and kills the app in the middle. Returns the transfer's ID and the restarted app. */
    private suspend fun interruptDownload(server: MiniserveProcess): Pair<String, TransferSetup> {
        val killed = newApp()
        killed.addServer(server.access().address)
        var pieces = 0
        killed.downloads.onWrite = {
            pieces++
            if (pieces == 50) killed.close()
            // Otherwise the file could be complete before the connection has closed.
            if (pieces > 50) Thread.sleep(5)
        }
        val id = killed.download(pathOf("big.bin"))
        killed.awaitClosed()
        val restarted = newApp()
        restarted.awaitState(id, TransferState.PAUSED)
        assertEquals(emptyList<File>(), restarted.downloads.published)
        val received = restarted.downloads.unfinished.single().length()
        assertTrue("$received", received in 1L until SIZE)
        return id to restarted
    }

    /** Lets the transfer finish, and returns how many bytes the phone has stored for that. */
    private suspend fun TransferSetup.finish(id: String): Long {
        val stored = AtomicLong()
        downloads.onWrite = { stored.addAndGet(it.toLong()) }
        engine.continueUnfinished()
        val item = awaitEnd(id)
        assertEquals(TransferState.COMPLETED to null, item.state to item.message)
        assertEquals(SIZE.toLong(), item.size)
        assertEquals(emptyList<File>(), downloads.unfinished)
        val original = served.resolve("big.bin").readBytes()
        assertEquals(sha256Of(original), sha256Of(downloads.published.single().readBytes()))
        return stored.get()
    }

    @Test
    fun `an interrupted download continues where it was`() {
        served.resolve("big.bin").writeBytes(bytes(SIZE, seed = 1))
        serve { server ->
            val (id, app) = interruptDownload(server)
            val received = app.downloads.unfinished.single().length()
            assertEquals(SIZE - received, app.finish(id))
        }
    }

    @Test
    fun `a file that changed in between is downloaded again from the start`() {
        val file = served.resolve("big.bin").apply { writeBytes(bytes(SIZE, seed = 1)) }
        serve { server ->
            val (id, app) = interruptDownload(server)
            file.writeBytes(bytes(SIZE, seed = 2))
            assertEquals(SIZE.toLong(), app.finish(id))
        }
    }

    @Test
    fun `a file that was replaced by an older one is downloaded again from the start`() {
        val file = served.resolve("big.bin").apply { writeBytes(bytes(SIZE, seed = 1)) }
        serve { server ->
            val (id, app) = interruptDownload(server)
            // The same size and time, but another file.
            val time = file.lastModified()
            val other = served.write("other.bin", "").apply { writeBytes(bytes(SIZE, seed = 2)) }
            check(other.setLastModified(time) && other.renameTo(file))
            assertEquals(SIZE.toLong(), app.finish(id))
        }
    }

    @Test
    fun `a complete file that was not published yet needs no download`() {
        served.resolve("big.bin").writeBytes(bytes(SIZE, seed = 1))
        serve { server ->
            val killed = newApp()
            killed.addServer(server.access().address)
            val id = killed.download(pathOf("big.bin"))
            killed.downloads.unpublish(requireNotNull(killed.awaitState(id, TransferState.COMPLETED).uri))
            killed.queue.update(id) { it.copy(state = TransferState.RUNNING) }

            val app = killed.restart()
            app.awaitState(id, TransferState.PAUSED)
            assertEquals(SIZE.toLong(), app.downloads.unfinished.single().length())
            assertEquals(0, app.finish(id))
        }
    }

    /** What the servers really answer. Without these facts, the tests above could pass for another reason. */
    @Test
    fun `only the fork compares the tag, but both send the current one`() {
        val file = served.resolve("a.bin").apply { writeBytes(bytes(1_000, seed = 1)) }
        serve { server ->
            val (_, whole) = get(server)
            val old = requireNotNull(whole["ETag"])
            assertTrue(old, old.startsWith('"'))

            val (code, rest) = get(server, "Range" to "bytes=400-", "If-Range" to old)
            assertEquals(206 to "bytes 400-999/1000", code to rest["Content-Range"])
            assertEquals(old, rest["ETag"])

            // What the app gets if it already has the whole file.
            val (noMore, nothing) = get(server, "Range" to "bytes=1000-", "If-Range" to old)
            assertEquals(416 to "bytes */1000", noMore to nothing["Content-Range"])
            assertEquals(old, nothing["ETag"])

            file.writeBytes(bytes(1_000, seed = 2))
            val (afterChange, changed) = get(server, "Range" to "bytes=400-", "If-Range" to old)
            assertEquals(if (version == MiniserveVersion.FORK) 200 else 206, afterChange)
            assertNotEquals(old, changed["ETag"])
        }
    }

    private fun get(server: MiniserveProcess, vararg headers: Pair<String, String>): Pair<Int, Headers> {
        val request = Request.Builder().url("${server.baseUrl}/a.bin?download=true")
        headers.forEach { (name, value) -> request.header(name, value) }
        return OkHttpClient().newCall(request.build()).execute().use { it.code to it.headers }
    }

    companion object {
        private const val SIZE = 30_000_000

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun versions() = MiniserveVersion.entries
    }
}
