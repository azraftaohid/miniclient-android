package me.azraftaohid.miniclient.ui.viewer

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import me.azraftaohid.miniclient.core.Limits
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.protocol.HttpClients
import me.azraftaohid.miniclient.protocol.address
import me.azraftaohid.miniclient.protocol.file
import me.azraftaohid.miniclient.ui.browse.BrowseSetup
import me.azraftaohid.miniclient.ui.browse.page
import me.azraftaohid.miniclient.ui.browse.pageWithRows
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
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

    /** Keeps the ViewModel like an activity that is rotated. */
    private val store = ViewModelStore()

    @Before
    fun start() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request.url.encodedPath
                return answer(request)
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
                ViewerViewModel("a", RemotePath(path.toList()), app.files, app.servers, app.settings)
            }
        }
        return ViewModelProvider.create(store, factory)[ViewerViewModel::class]
    }

    private fun ViewerViewModel.await(condition: (ViewerState) -> Boolean): ViewerState = runBlocking {
        withTimeout(20_000) { state.first(condition) }
    }

    private fun ViewerViewModel.awaitText(): TextContent = checkNotNull(await { it.content != null }.content)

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
        assertEquals(ServerError.NotText, open().awaitError())
        store.clear()
        // Valid UTF-8, but not text.
        answer = { file(byteArrayOf(0x61, 0, 0x62)) }
        assertEquals(ServerError.NotText, open().awaitError())
        store.clear()
        answer = { file(ByteArray(Limits.VIEW_TEXT.toInt() + 1) { 0x61 }) }
        assertEquals(ServerError.TooLarge(Limits.VIEW_TEXT), open().awaitError())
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
            val tokens = if (isColored) viewModel.await { !it.content?.tokens.isNullOrEmpty() } else viewModel.state.value
            assertEquals(isColored, checkNotNull(tokens.content).tokens.isNotEmpty())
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

    private fun ViewerViewModel.awaitLink(): Sharing? {
        share()
        return await { it.sharing !is Sharing.Searching }.sharing.also { finishSharing() }
    }

    @Test
    fun `the shared link is the one in the folder's page, and has no password`() {
        app.save(server.address(), user = "me", password = "secret")
        val row = """<tr class="entry-type-file"><td><a class="file" href="https://me:secret@cdn.example/x/a.txt">a.txt</a></td></tr>"""
        answer = { if (it.url.encodedPath.endsWith("/")) pageWithRows(row, root = "/") else file("x") }
        val viewModel = open()
        viewModel.awaitText()
        assertEquals("Opening a file needs no folder", listOf("/docs/a.txt"), requests)
        assertEquals(Sharing.Ready("https://cdn.example/x/a.txt"), viewModel.awaitLink())
        assertEquals(listOf("/docs/a.txt", "/docs/"), requests)
        assertNull(viewModel.state.value.sharing)
    }

    @Test
    fun `a file that no page lists is shared by its own address`() {
        app.save(server.address(), user = "me", password = "secret")
        val own = "${server.address().url}docs/a%20b.txt"
        answer = { if (it.url.encodedPath.endsWith("/")) page("other.txt", root = "/") else file("x") }
        val viewModel = open("docs", "a b.txt")
        assertEquals(Sharing.Ready(own), viewModel.awaitLink())
        answer = { MockResponse(code = 404) }
        assertEquals(Sharing.Ready(own), viewModel.awaitLink())
        answer = { MockResponse(code = 500) }
        assertEquals(Sharing.Failed(ServerError.Http(500, null)), viewModel.awaitLink())
    }

    @Test
    fun `the only file of a server is shared by the server's address`() {
        app.save(server.address("/files/a.txt"))
        answer = { file("x") }
        assertEquals(Sharing.Ready(server.address("/files/a.txt").url), open(path = emptyArray()).awaitLink())
        assertTrue("$requests", requests.none { it.endsWith("/") })
    }
}
