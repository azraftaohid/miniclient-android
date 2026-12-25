package me.azraftaohid.miniclient.ui.viewer

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.media3.common.PlaybackException
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import me.azraftaohid.miniclient.core.Limits
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.files.PreviewFolder
import me.azraftaohid.miniclient.protocol.HttpClients
import me.azraftaohid.miniclient.protocol.address
import me.azraftaohid.miniclient.protocol.file
import me.azraftaohid.miniclient.storage.allFiles
import me.azraftaohid.miniclient.ui.browse.BrowseSetup
import me.azraftaohid.miniclient.ui.browse.page
import me.azraftaohid.miniclient.ui.browse.pageWithRows
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okio.Buffer
import okio.BufferedSink
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class ViewerViewModelTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val server = MockWebServer()
    private val clients = HttpClients()
    private val requests = Collections.synchronizedList(mutableListOf<String>())
    private var answer: (RecordedRequest) -> MockResponse = { file("hello\n") }
    private lateinit var app: BrowseSetup
    private val player = FakePlayer()

    private val previewRoot by lazy { folder.root.resolve("preview") }
    private val previews by lazy { PreviewFolder(previewRoot) }

    /** Keeps the ViewModel like an activity that is rotated. */
    private val store = ViewModelStore()

    @Before
    fun start() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request.url.encodedPath
                val response = answer(request)
                if (request.method != "HEAD") return response
                // The server would send the body otherwise.
                return MockResponse.Builder().code(response.code).headers(response.headers).build()
            }
        }
        server.start()
        app = BrowseSetup(folder.root, clients)
        app.save(server.address())
    }

    @After
    fun stop() {
        store.clear()
        app.close()
        server.close()
        Dispatchers.resetMain()
    }

    private fun open(vararg path: String = arrayOf("docs", "a.txt")): ViewerViewModel {
        val factory = viewModelFactory {
            initializer {
                ViewerViewModel("a", RemotePath(path.toList()), app.files, previews, app.servers, app.settings, app.drafts, app.transfers, { _, _ -> player.player }) { null }
            }
        }
        return ViewModelProvider.create(store, factory)[ViewerViewModel::class]
    }

    private fun ViewerViewModel.await(condition: (ViewerState) -> Boolean): ViewerState = runBlocking {
        withTimeout(20_000) { state.first(condition) }
    }

    private fun ViewerViewModel.awaitText(): TextContent = await { it.content != null }.content as TextContent

    private fun ViewerViewModel.awaitOther(): OtherContent = await { it.content is OtherContent }.content as OtherContent

    private fun ViewerViewModel.awaitError(): ServerError = checkNotNull(await { it.failure != null }.failure).error

    private fun ViewerViewModel.awaitMatches(query: String): FindState {
        openFind()
        find(query)
        return checkNotNull(await { it.find?.query == query && it.find.matches != null }.find)
    }

    private fun file(bytes: ByteArray, name: String = "a.txt"): MockResponse = MockResponse.Builder()
        .setHeader("Content-Disposition", "inline; filename=\"$name\"")
        .body(Buffer().write(bytes))
        .build()

    // One request

    @Test
    fun `a slow file is requested once, also after a rotation`() {
        answer = { file("hello\n").newBuilder().headersDelay(500, TimeUnit.MILLISECONDS).build() }
        val viewModel = open()
        assertTrue(viewModel.state.value.isLoading)
        assertSame("The rotation keeps the ViewModel", viewModel, open())
        assertEquals("hello\n", viewModel.awaitText().rows.text)
        assertSame(viewModel, open())
        assertFalse(viewModel.state.value.isLoading)
        assertEquals(listOf("/docs/a.txt"), requests)
    }

    @Test
    fun `opening the file again reads it again`() {
        val first = open()
        first.awaitText()
        store.clear()
        val second = open()
        assertNotSame(first, second)
        second.awaitText()
        assertEquals(2, requests.size)
    }

    @Test
    fun `leaving stops the request within one second`() {
        val slow = file("x".repeat(100_000)).newBuilder()
        for (response in listOf(
            slow.clone().throttleBody(1_000, 1, TimeUnit.SECONDS).build(),
            slow.clone().headersDelay(30, TimeUnit.SECONDS).build(),
        )) {
            answer = { response }
            val before = requests.size
            open()
            awaitTrue(10_000) { requests.size > before && running() == 1 }
            Thread.sleep(200)
            assertEquals(1, running())
            store.clear()
            awaitTrue(1_000) { running() == 0 }
        }
    }

    /** The number of requests that use the network. All clients share this. */
    private fun running() = clients.external.dispatcher.runningCallsCount()

    private fun awaitTrue(timeoutMillis: Long, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        while (!condition()) {
            assertTrue("Not within $timeoutMillis ms", System.nanoTime() < deadline)
            Thread.sleep(5)
        }
    }

    @Test
    fun `a failure can be tried again`() {
        answer = { MockResponse(code = 500) }
        val viewModel = open()
        assertEquals(ServerError.Http(500, null), viewModel.awaitError())
        answer = { file("hello") }
        viewModel.load()
        assertEquals("hello", viewModel.awaitText().rows.text)
        assertNull(viewModel.state.value.failure)
    }

    @Test
    fun `a file of a deleted server says so`() {
        runBlocking { app.servers.delete("a") }
        val state = open().await { !it.isLoading }
        assertTrue(state.isClosed)
        assertNull(state.failure)
    }

    // What counts as text

    @Test
    fun `text that is not UTF-8 can be viewed but not edited`() {
        answer = { file(byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte(), 0x0A, 0xFC.toByte())) }
        val content = open().awaitText()
        assertEquals("café\nü", content.rows.text)
        assertFalse(content.isEditable)
    }

    @Test
    fun `UTF-8 text can be edited`() {
        answer = { file("café\r\nü".toByteArray()) }
        val content = open().awaitText()
        assertEquals("café\nü", content.rows.text)
        assertTrue(content.isEditable)
    }

    @Test
    fun `binary and oversized files are refused`() {
        answer = { file(byteArrayOf(0x61, 0, 0xFF.toByte())) }
        assertEquals(ServerError.NotText.message, open().awaitOther().reason)
        store.clear()
        // Valid UTF-8, but not text.
        answer = { file(byteArrayOf(0x61, 0, 0x62)) }
        assertEquals(ServerError.NotText.message, open().awaitOther().reason)
        store.clear()
        answer = { file(ByteArray(Limits.VIEW_TEXT.toInt() + 1) { 0x61 }) }
        assertEquals(ServerError.TooLarge(Limits.VIEW_TEXT).message, open().awaitOther().reason)
    }

    @Test
    fun `an image over the limit is refused before it is read`() {
        answer = { file("x").newBuilder().setHeader("Content-Length", Limits.LOAD_IMAGE + 1).build() }
        assertEquals(ServerError.TooLarge(Limits.LOAD_IMAGE).message, open("photo.JPG").awaitOther().reason)
        // Without a length, it is stopped at the limit.
        store.clear()
        answer = { endless("image/jpeg") }
        assertEquals(ServerError.TooLarge(Limits.LOAD_IMAGE).message, open("photo.jpg").awaitOther().reason)
        assertEquals("One request each", 2, requests.size)
        assertFalse("Images never reach the disk", previewRoot.exists())
    }

    // Previews of PDFs

    /** Never ends, and does not say how large it is. */
    private fun endless(type: String): MockResponse = MockResponse.Builder()
        .setHeader("Content-Disposition", "inline; filename=\"a\"")
        .setHeader("Content-Type", type)
        .body(object : MockResponseBody {
            override val contentLength = -1L
            override fun writeTo(sink: BufferedSink) {
                val part = ByteArray(1024 * 1024)
                while (true) sink.write(part)
            }
        })
        .build()

    private fun pdf(content: String = "%PDF-1.4"): MockResponse =
        file(content.toByteArray(), "a.pdf").newBuilder().setHeader("Content-Type", "application/pdf").build()

    private fun previewFiles() = previewRoot.allFiles()

    @Test
    fun `a PDF shows its progress, and cancelling deletes what has arrived`() {
        answer = {
            pdf("x".repeat(500_000)).newBuilder().throttleBody(100_000, 200, TimeUnit.MILLISECONDS).build()
        }
        val viewModel = open("a.pdf")
        val progress = checkNotNull(viewModel.await { (it.progress?.received ?: 0) > 0 }.progress)
        assertEquals(500_000L, progress.total)
        val partial = previewFiles().single()
        assertTrue("$partial", partial.parentFile?.name == "a" && partial.extension == "pdf")

        viewModel.cancelPreview()
        assertEquals(PreviewOffer.PREVIEW, viewModel.awaitOther().offer)
        assertNull(viewModel.state.value.progress)
        awaitTrue(1_000) { running() == 0 && !previewRoot.resolve("a").exists() }

        // The JVM cannot draw PDFs, so every file counts as damaged here. MediaViewTest shows real ones.
        answer = { pdf() }
        viewModel.acceptOffer()
        val content = viewModel.await { (it.content as? OtherContent)?.offer == null && !it.isLoading }.content
        assertEquals("application/pdf", (content as OtherContent).mimeType)
        assertTrue("${content.reason}", "damaged" in content.reason.orEmpty())
        awaitTrue(1_000) { previewRoot.list().orEmpty().isEmpty() }
    }

    @Test
    fun `leaving while a PDF is loading deletes it and stops the request`() {
        answer = {
            pdf("x".repeat(500_000)).newBuilder().throttleBody(1_000, 1, TimeUnit.SECONDS).build()
        }
        open("a.pdf").await { (it.progress?.received ?: 0) > 0 }
        assertEquals(1, previewFiles().size)
        store.clear()
        awaitTrue(1_000) { running() == 0 && previewRoot.list().orEmpty().isEmpty() }
    }

    @Test
    fun `a failed PDF leaves nothing behind`() {
        answer = {
            if (it.method == "HEAD") pdf()
            else pdf("x".repeat(500_000)).newBuilder().onResponseBody(SocketEffect.ShutdownConnection).build()
        }
        val viewModel = open("a.pdf")
        assertEquals(ServerError.ConnectionLost, viewModel.awaitError())
        awaitTrue(1_000) { previewRoot.list().orEmpty().isEmpty() }
    }

    @Test
    fun `a PDF over 100 MiB is not requested before the user agrees`() {
        val size = Limits.PDF_WITHOUT_ASKING + 1
        val methods = Collections.synchronizedList(mutableListOf<String>())
        answer = {
            methods += it.method
            if (it.method == "HEAD") pdf("").newBuilder().setHeader("Content-Length", size).build() else pdf()
        }
        val viewModel = open("a.pdf")
        val question = viewModel.awaitOther()
        assertEquals(PreviewOffer.PREVIEW_LARGE_PDF to size, question.offer to question.size)
        assertEquals(listOf("HEAD"), methods)
        viewModel.acceptOffer()
        viewModel.await { (it.content as? OtherContent)?.offer == null && !it.isLoading }
        assertEquals(listOf("HEAD", "HEAD", "GET"), methods)
    }

    @Test
    fun `a PDF of unknown size stops at 100 MiB and asks`() {
        answer = { endless("application/pdf") }
        val question = open("a.pdf").awaitOther()
        assertEquals(PreviewOffer.PREVIEW_LARGE_PDF to null, question.offer to question.size)
        awaitTrue(1_000) { previewRoot.list().orEmpty().isEmpty() }
    }

    // Single files and other types

    @Test
    fun `the only file of a server is shown under its real name`() {
        app.save(server.address("/share"))
        answer = { file("fn main() {}".toByteArray(), "main.rs") }
        val viewModel = open(path = emptyArray())
        assertEquals("rust", viewModel.awaitText().language)
        assertEquals("main.rs", viewModel.state.value.name)
        assertEquals("One question about the name, one request for the content", listOf("/share", "/share"), requests)
    }

    @Test
    fun `other types are described but not loaded`() {
        val methods = Collections.synchronizedList(mutableListOf<String>())
        answer = {
            methods += it.method
            MockResponse.Builder().setHeader("Content-Disposition", "attachment; filename=\"x\"")
                .setHeader("Content-Type", "application/x-thing").setHeader("Content-Length", 1536).build()
        }
        assertEquals(OtherContent("application/x-thing", 1536), open("data.bin").awaitOther())
        store.clear()
        assertEquals(OtherContent("application/zip", 1536), open("a.zip").awaitOther())
        assertEquals(listOf("HEAD", "HEAD"), methods)
    }

    // Audio and video

    private fun openMedia(): ViewerViewModel {
        answer = { file("x") }
        val viewModel = open("docs", "song.mp3")
        val content = viewModel.await { it.content != null }.content as MediaContent
        assertSame(player.player, content.player)
        assertEquals("audio/mpeg", content.mimeType)
        assertEquals(0, player.releases)
        return viewModel
    }

    @Test
    fun `the player asks for the content itself`() {
        openMedia()
        assertEquals(listOf("/docs/song.mp3"), requests)
    }

    @Test
    fun `leaving releases the player at once`() {
        answer = { file("x") }
        // One thread for everything, as on a phone. With the others, the ViewModel can still be busy while it is closed.
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { main ->
            Dispatchers.setMain(main)
            runBlocking(main) {
                repeat(50) { count ->
                    open("docs", "song.mp3").state.first { it.content != null }
                    store.clear()
                    yield()
                    assertEquals(count + 1, player.releases)
                }
            }
        }
    }

    @Test
    fun `reading the file again releases the old player`() {
        val viewModel = openMedia()
        viewModel.load()
        awaitTrue(5_000) { player.releases == 1 }
        viewModel.await { it.content is MediaContent }
        assertEquals(1, player.releases)
    }

    @Test
    fun `deleting the server releases the player`() {
        val viewModel = openMedia()
        runBlocking { app.servers.delete("a") }
        assertNull(viewModel.await { it.isClosed }.content)
        assertEquals(1, player.releases)
    }

    @Test
    fun `a damaged file is described, but a lost connection keeps the player`() {
        val viewModel = openMedia()
        player.fail(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        assertTrue(viewModel.state.value.content is MediaContent)
        player.fail(PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED)
        assertTrue(checkNotNull(viewModel.awaitOther().reason).startsWith("This file is damaged"))
        assertEquals(1, player.releases)
    }

    @Test
    fun `the content type decides if the name says nothing`() {
        answer = { file("plain") }
        assertEquals("plain", open("no extension").awaitText().rows.text)
    }

    // Finding text

    @Test
    fun `find ignores case, counts, and goes around in both directions`() {
        answer = { file("Error one\nno\nerror ERROR\n") }
        val viewModel = open()
        viewModel.awaitText()
        val found = viewModel.awaitMatches("eRRor")
        assertArrayEquals(intArrayOf(0, 13, 19), found.matches)
        assertEquals("1 / 3", found.countText())
        assertEquals(1, found.jumps)

        fun current() = checkNotNull(viewModel.state.value.find)
        viewModel.findNext()
        assertEquals("2 / 3", current().countText())
        viewModel.findPrevious()
        viewModel.findPrevious()
        assertEquals("3 / 3", current().countText())
        viewModel.findNext()
        assertEquals("1 / 3", current().countText())
        assertEquals(5, current().jumps)

        val nothing = viewModel.awaitMatches("missing")
        assertEquals("0 matches", nothing.countText())
        assertEquals("There is nothing to jump to", 5, nothing.jumps)
        viewModel.findNext()
        assertEquals("0 matches", current().countText())
        assertEquals("", viewModel.awaitMatches("").countText())
        viewModel.closeFind()
        assertNull(viewModel.state.value.find)
    }

    @Test
    fun `find works in small, long and the largest texts`() {
        for (size in listOf(100_000, 200_000, Limits.VIEW_TEXT.toInt())) {
            // One match in every line of 50 characters, and one at the very end.
            val line = "val needle = 12 // ".padEnd(49, '.') + "\n"
            val text = line.repeat(size / 50).dropLast(6).padEnd(size - 6, ' ') + "NEEDLE"
            answer = { file(text.toByteArray(), "a.kt") }
            val viewModel = open("a.kt")
            assertEquals(size, viewModel.awaitText().rows.text.length)
            val count = size / 50 + 1
            assertEquals("1 / $count", viewModel.awaitMatches("needle").countText())
            viewModel.findPrevious()
            val last = checkNotNull(viewModel.state.value.find)
            assertEquals("$count / $count", last.countText())
            assertEquals(size - 6, checkNotNull(last.matches)[last.current])

            val isColored = size <= SyntaxHighlighter.MAX_LENGTH
            val tokens = if (isColored) viewModel.await { !(it.content as? TextContent)?.tokens.isNullOrEmpty() } else viewModel.state.value
            assertEquals(isColored, (tokens.content as TextContent).tokens.isNotEmpty())
            store.clear()
        }
    }

    // Settings and sharing

    @Test
    fun `wrapping starts as in the settings and does not change them`() {
        runBlocking { app.settings.update { it.copy(wordWrap = true, lineNumbers = false) } }
        val viewModel = open()
        assertFalse(viewModel.await { it.wordWrap != null }.lineNumbers)
        assertEquals(true, viewModel.state.value.wordWrap)
        viewModel.toggleWordWrap()
        runBlocking { app.settings.update { it.copy(lineNumbers = true) } }
        assertEquals(false, viewModel.await { it.lineNumbers }.wordWrap)
        assertTrue(runBlocking { app.settings.settings.first() }.wordWrap)
    }

    private fun ViewerViewModel.awaitLink(): Any? {
        requestLink(LinkTarget.SHARE)
        val request = checkNotNull(await { it.link?.isRunning == false }.link)
        finishLink()
        return request.link ?: request.error
    }

    @Test
    fun `the shared link is the one in the folder's page, and has no password`() {
        app.save(server.address(), user = "me", password = "secret")
        val row = """<tr class="entry-type-file"><td><a class="file" href="https://me:secret@cdn.example/x/a.txt">a.txt</a></td></tr>"""
        answer = { if (it.url.encodedPath.endsWith("/")) pageWithRows(row, root = "/") else file("x") }
        val viewModel = open()
        viewModel.awaitText()
        assertEquals("Opening a file needs no folder", listOf("/docs/a.txt"), requests)
        assertEquals("https://cdn.example/x/a.txt", viewModel.awaitLink())
        assertEquals(listOf("/docs/a.txt", "/docs/"), requests)
        assertNull(viewModel.state.value.link)
    }

    @Test
    fun `a file that no page lists is shared by its own address`() {
        app.save(server.address(), user = "me", password = "secret")
        val own = "${server.address().url}docs/a%20b.txt"
        answer = { if (it.url.encodedPath.endsWith("/")) page("other.txt", root = "/") else file("x") }
        val viewModel = open("docs", "a b.txt")
        assertEquals(own, viewModel.awaitLink())
        answer = { MockResponse(code = 404) }
        assertEquals(own, viewModel.awaitLink())
        answer = { MockResponse(code = 500) }
        assertEquals(ServerError.Http(500, null), viewModel.awaitLink())
    }

    @Test
    fun `the only file of a server is shared by the server's address`() {
        app.save(server.address("/files/a.txt"))
        answer = { file("x") }
        assertEquals(server.address("/files/a.txt").url, open(path = emptyArray()).awaitLink())
        assertTrue("$requests", requests.none { it.endsWith("/") })
    }
}
