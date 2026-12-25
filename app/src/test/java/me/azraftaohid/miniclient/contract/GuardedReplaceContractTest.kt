package me.azraftaohid.miniclient.contract

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.editing.Entry
import me.azraftaohid.miniclient.editing.Moment
import me.azraftaohid.miniclient.editing.Point
import me.azraftaohid.miniclient.editing.RANDOM_NAME
import me.azraftaohid.miniclient.editing.ReplaceTrial
import me.azraftaohid.miniclient.editing.SaveResult
import me.azraftaohid.miniclient.editing.SaveSetup
import me.azraftaohid.miniclient.editing.WatchedServer
import me.azraftaohid.miniclient.editing.folderInMemory
import me.azraftaohid.miniclient.editing.forEveryGap
import me.azraftaohid.miniclient.editing.forEveryPoint
import me.azraftaohid.miniclient.editing.quickWebServer
import me.azraftaohid.miniclient.editing.versionOf
import me.azraftaohid.miniclient.protocol.address
import me.azraftaohid.miniclient.protocol.approved
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Stands between the app and a real miniserve, and passes on every request that a test does not stop.
 *
 * @param folder the served folder on the disk, or one in it, which the test watches
 */
internal class MiniserveProxy(private val server: MiniserveProcess, private val folder: File) : WatchedServer() {
    /** Sends every request exactly once, on a connection of its own. */
    private val client = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .build()

    override fun contents(): Map<String, String> =
        folder.listFiles().orEmpty().filter { it.isFile }.associate { it.name to it.readText() }

    override fun change(name: String, content: String?) {
        val file = folder.resolve(name)
        if (content != null) file.writeText(content) else file.delete()
    }

    override fun changeToFolder(name: String) {
        change(name, null)
        folder.resolve(name).mkdir()
    }

    override fun hasFolder(name: String): Boolean = folder.resolve(name).isDirectory

    override fun changeToLink(name: String, to: String) {
        change(name, null)
        Files.createSymbolicLink(folder.toPath().resolve(name), Path.of(to))
    }

    override fun act(request: RecordedRequest): MockResponse {
        val forwarded = Request.Builder()
            .url(server.baseUrl + request.target)
            .headers(request.headers)
            .method(request.method, request.body?.toRequestBody())
            .build()
        return client.newCall(forwarded).execute().use { response ->
            val headers = response.headers.newBuilder().removeAll("Transfer-Encoding").removeAll("Connection").build()
            MockResponse.Builder()
                .code(response.code)
                .headers(headers)
                .body(Buffer().write(response.body.bytes()))
                .build()
        }
    }
}

/** Guarded replaces on one real server, each with a phone and a folder of its own. */
private class RealTrials(private val server: MiniserveProcess, private val served: File, private val phones: File) {
    private var count = 0

    suspend fun trial(entry: Entry, name: String, block: suspend ReplaceTrial.(File) -> Boolean): Boolean {
        val run = "run-${++count}"
        val folder = served.resolve(run).apply { mkdir() }
        val proxy = MiniserveProxy(server, folder)
        return quickWebServer(proxy).use { web ->
            web.start()
            ReplaceTrial(proxy, web.address(), pathOf(run), phones.resolve(run).apply { mkdir() }, name).use { trial ->
                try {
                    trial.open(entry)
                    trial.block(folder).also { assertEquals(emptyList<String>(), trial.problems) }
                } catch (e: CancellationException) {
                    // The test takes too long.
                    throw e
                } catch (e: Throwable) {
                    throw AssertionError("$entry, $name, ${e.message}\n    $trial", e)
                }
            }
        }
    }
}

/** What the app asks for if nothing goes wrong. */
private suspend fun RealTrials.requestsOf(entry: Entry): List<String> {
    var requests = emptyList<String>()
    trial(entry, "notes.md") {
        replace()
        requests = log
        true
    }
    return requests
}

/**
 * Starts one server that allows everything, and runs [block] with it.
 *
 * @param marksLinks the option `-l`, which is off by default
 */
private fun inTrials(
    version: MiniserveVersion,
    duplicates: String,
    folder: TemporaryFolder,
    phones: TemporaryFolder,
    marksLinks: Boolean = true,
    block: suspend RealTrials.() -> Unit,
) {
    val served = folder.newFolder("served")
    val options = listOfNotNull("-u", "-R", "-H", "--on-duplicate-files", duplicates, "-l".takeIf { marksLinks })
    MiniserveProcess.start(version, served, *options.toTypedArray()).use { server ->
        runBlocking { withTimeout(120_000) { RealTrials(server, served, phones.root).block() } }
    }
}

/**
 * Kills the app before and after every request of a guarded replace, with real servers and real files. [ReplaceTrial]
 * checks `INV-12` and `INV-13` in the folder on the disk before and after each request, and not only at the kill.
 */
@RunWith(Parameterized::class)
class GuardedReplaceContractTest(private val version: MiniserveVersion, private val duplicates: String) {

    @get:Rule
    val folder = TemporaryFolder()

    @get:Rule
    val phones = folderInMemory()

    /** Only one of the settings leaves a renamed copy after a normal save (`B-6`). */
    private val entries = if (duplicates == "rename") Entry.entries else listOf(Entry.TEMPORARY_NAME)

    @Test
    fun `a kill at any request loses nothing, and a recovery finishes the replace`() =
        inTrials(version, duplicates, folder, phones) {
            for (entry in entries) for (name in listOf("notes.md", "Makefile", ".gitignore")) forEveryPoint { point ->
                trial(entry, name) {
                    val isKilled = killAt(point) { replace() }
                    if (isKilled) {
                        val result = recover()
                        assertTrue("$point: $result", result is SaveResult.Saved && result.leftovers.isEmpty())
                    }
                    assertFinished()
                    isKilled
                }
            }
        }

    @Test
    fun `a change by somebody else before step 3 stops the replace, and stays`() =
        inTrials(version, duplicates, folder, phones) {
            for (entry in entries) {
                val requests = requestsOf(entry)
                // After this one, the app deletes the file as soon as it can.
                val lastLook = requests.indexOf("delete notes.md") - 1
                assertEquals("read notes.md", requests[lastLook])
                for (request in 0..lastLook) for (moment in Moment.entries) {
                    if (request == lastLook && moment == Moment.AFTER) continue
                    trial(entry, "notes.md") {
                        val attempt = strikeAt(Point(request, moment), { replace() }) {
                            meddle("theirs")
                            null
                        }
                        assertEquals(SaveResult.RemoteChanged(target, versionOf("theirs")), attempt?.result)
                        assertStopped("theirs")
                        true
                    }
                }
            }
        }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}, {1}")
        fun settings() = MiniserveVersion.entries.flatMap { version ->
            listOf("error", "overwrite", "rename").map { arrayOf<Any>(version, it) }
        }
    }
}

/** Links, folders and names that are special to the real servers and their file system (`B-16`, `B-22`). */
@RunWith(Parameterized::class)
class GuardedReplaceLinksContractTest(private val version: MiniserveVersion) {

    @get:Rule
    val folder = TemporaryFolder()

    @get:Rule
    val phones = folderInMemory()

    /** For example, a nightly job that saves space and replaces one of two equal files by a link to the other. */
    @Test
    fun `a link between the file and its copy does not cost both`() =
        inTrials(version, "error", folder, phones) { linkAfterEveryKill() }

    /** Without the option `-l`, nothing on the page tells that a file is a link (`B-16`). */
    @Test
    fun `a link that the server does not mark does not cost both files either`() =
        inTrials(version, "error", folder, phones, marksLinks = false) { linkAfterEveryKill() }

    private suspend fun RealTrials.linkAfterEveryKill() {
        for (isCopyTheLink in listOf(true, false)) forEveryPoint { point ->
            trial(Entry.TEMPORARY_NAME, "notes.md") {
                if (!killAt(point) { replace() }) {
                    assertFinished()
                    return@trial false
                }
                linkEqualFiles(isCopyTheLink)
                agreeUntilSaved(recover())
                assertEquals("$point, the copy is the link: $isCopyTheLink", "new", files()[name])
                true
            }
        }
    }

    /** Android can freeze the app after step 4, and such a job runs before it goes on. */
    @Test
    fun `a link that is made during step 5 does not cost both files`() =
        inTrials(version, "error", folder, phones, marksLinks = false) {
            val requests = requestsOf(Entry.TEMPORARY_NAME)
            val lastLook = requests.lastIndexOf("read notes.md")
            assertEquals("list", requests[lastLook + 1])
            for (request in listOf(lastLook, lastLook + 1)) for (isCopyTheLink in listOf(true, false)) {
                trial(Entry.TEMPORARY_NAME, "notes.md") {
                    val attempt = strikeAt(Point(request, Moment.AFTER), { replace() }) {
                        linkEqualFiles(isCopyTheLink)
                        null
                    }
                    assertTrue("${attempt?.result}", attempt?.result is SaveResult.Saved)
                    assertEquals("After $request, the copy is the link: $isCopyTheLink", "new", files()[name])
                    true
                }
            }
        }

    /** The app finds links in the list. To upload the copy can take long after that, so it has to look again. */
    @Test
    fun `a file that was moved away and left a link is not deleted`() = inTrials(version, "error", folder, phones) {
        forEveryGap { point ->
            trial(Entry.TEMPORARY_NAME, "notes.md") {
                strikeAt(point, { replace() }) {
                    moveFileAndLink()
                    null
                } != null
            }
        }
    }

    @Test
    fun `a folder in the place of the file still leaves a way to save the text`() =
        inTrials(version, "error", folder, phones) {
            forEveryPoint { point ->
                trial(Entry.TEMPORARY_NAME, "notes.md") { folder ->
                    if (!killAt(point) { replace() }) {
                        assertFinished()
                        return@trial false
                    }
                    meddleWithFolder()
                    folder.resolve("$name/inside.txt").writeText("inside")
                    val saved = agreeUntilSaved(attempt { recover() }.result)
                    assertEquals("new", files()[saved.draft.path.name])
                    assertEquals("inside", folder.resolve("$name/inside.txt").readText())
                    true
                }
            }
        }

    /** Common file systems allow 255 bytes. The extension of the second name is too long for the name of its copy. */
    @Test
    fun `a file with the longest possible name is replaced`() = inTrials(version, "error", folder, phones) {
        val copies = mapOf(
            "x".repeat(252) + ".md" to Regex("$RANDOM_NAME\\.md"),
            "a." + "b".repeat(253) to Regex(RANDOM_NAME),
        )
        for ((name, copyPattern) in copies) trial(Entry.TEMPORARY_NAME, name) {
            assertEquals(255, name.toByteArray().size)
            var copy: String? = null
            // The first request asks for the list, when the draft knows the name already.
            val attempt = strikeAt(Point(0, Moment.BEFORE), { replace() }) {
                copy = copyName
                null
            }
            assertTrue("$copy", copyPattern.matches(copy.orEmpty()))
            val result = attempt?.result
            assertTrue("$result ${attempt?.error}", result is SaveResult.Saved && result.leftovers.isEmpty())
            assertTrue("$log", "upload copy" in log && "delete copy" in log)
            assertFinished()
            assertEquals("The app names no leftover", emptySet<String>(), leftovers)
            true
        }
    }

    /** Then upstream speaks HTTP/2, where all requests share one connection. The fork stays with HTTP/1.1. */
    @Test
    fun `a replace works over HTTPS too`() {
        val certificate = serverCertificate().commonName("nas").build()
        val served = folder.newFolder("served").apply { write("notes.md", "old") }
        val options = certificate.writeTo(folder.newFolder("keys")) + arrayOf("-u", "-R")
        MiniserveProcess.start(version, served, *options).use { server ->
            SaveSetup(phones.root).use { app ->
                runBlocking {
                    app.addServer(server.access().address, certificate.approved())
                    val draft = app.edit(pathOf("notes.md"))
                    val question = app.saver.save(draft.id, "new") as SaveResult.NeedsGuardedReplace
                    val saved = app.saver.replace(draft.id, "new", question) as SaveResult.Saved
                    assertEquals(emptyList<RemotePath>(), saved.leftovers)
                }
            }
        }
        assertEquals(mapOf("notes.md" to "new"), served.listFiles().orEmpty().associate { it.name to it.readText() })
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun versions() = MiniserveVersion.entries
    }
}
