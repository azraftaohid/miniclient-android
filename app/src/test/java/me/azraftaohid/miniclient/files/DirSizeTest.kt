package me.azraftaohid.miniclient.files

import androidx.lifecycle.viewModelScope
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.protocol.address
import me.azraftaohid.miniclient.ui.browse.BrowseSetup
import me.azraftaohid.miniclient.ui.browse.await
import me.azraftaohid.miniclient.ui.browse.awaitLoaded
import me.azraftaohid.miniclient.ui.browse.page
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** One question per connection tells whether there are folder sizes (`B-15`, `PROT-07`). */
@OptIn(ExperimentalCoroutinesApi::class)
class DirSizeTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val server = MockWebServer()
    private val asked = Collections.synchronizedList(mutableListOf<String>())
    private var answer: () -> MockResponse = { MockResponse(body = "-") }
    private lateinit var app: BrowseSetup

    private fun path(vararg names: String) = RemotePath(names.toList())

    @Before
    fun start() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method != "POST") {
                    val isRoot = request.url.encodedPath == "/pre/"
                    return page("a/", "b/", "c.txt", root = if (isRoot) null else "/pre/", sizeApi = API)
                }
                assertEquals(API, request.url.encodedPath)
                asked += requireNotNull(request.body).utf8()
                return answer()
            }
        }
        server.start()
        app = BrowseSetup(folder.root)
        app.save(server.address("/pre"))
    }

    @After
    fun stop() {
        app.close()
        server.close()
        Dispatchers.resetMain()
    }

    private fun sizes(vararg folders: RemotePath) =
        runBlocking { app.files.resolveFolderSizes("a", API, folders.toList()).toList() }.toMap()

    @Test
    fun `a server without sizes is asked once while the user moves around`() {
        for (path in listOf(null, path("a"), path("b"), path("a", "b"))) app.open(path).run {
            awaitLoaded()
            refresh()
            awaitLoaded()
        }
        assertEquals(emptyMap<RemotePath, String>(), sizes(path("a"), path("b")))
        assertEquals("The path has no route prefix", listOf("""{"DirSize":"/a"}"""), asked)

        // The server may have been started again with other options.
        app.files.startConnection("a")
        sizes(path("b"))
        assertEquals(2, asked.size)
    }

    @Test
    fun `an error counts as no sizes too`() {
        answer = { MockResponse(code = 400) }
        repeat(3) { assertEquals(emptyMap<RemotePath, String>(), sizes(path("a"), path("b"))) }
        assertEquals(1, asked.size)
    }

    @Test
    fun `folders that ask at the same time share the first question`() {
        answer = { MockResponse.Builder().body("-").headersDelay(300, TimeUnit.MILLISECONDS).build() }
        val screens = listOf(app.open(), app.open(path("a")), app.open(path("b")))
        screens.forEach { it.awaitLoaded() }
        sizes(path("a"))
        assertEquals(1, asked.size)
    }

    @Test
    fun `leaving a folder during the first question does not cause another one`() {
        answer = { MockResponse.Builder().body("-").headersDelay(300, TimeUnit.MILLISECONDS).build() }
        val first = app.open()
        first.awaitLoaded()
        while (asked.isEmpty()) Thread.sleep(5)
        first.viewModelScope.cancel()
        assertEquals(emptyMap<RemotePath, String>(), sizes(path("a")))
        assertEquals(1, asked.size)
    }

    @Test
    fun `sizes are shown for folders`() {
        answer = { MockResponse(body = "1.5 KiB") }
        val state = app.open().await { it.folderSizes.size == 2 }
        assertEquals(mapOf("a" to "1.5 KiB", "b" to "1.5 KiB"), state.folderSizes)
        assertEquals(setOf("""{"DirSize":"/a"}""", """{"DirSize":"/b"}"""), asked.toSet())
    }

    @Test
    fun `only a few folders are asked for at the same time`() {
        val running = AtomicInteger()
        val most = AtomicInteger()
        answer = {
            most.accumulateAndGet(running.incrementAndGet(), ::maxOf)
            Thread.sleep(50)
            running.decrementAndGet()
            MockResponse(body = "1 B")
        }
        val folders = List(20) { path("d$it") }
        assertEquals(folders.toSet(), sizes(*folders.toTypedArray()).keys)
        assertTrue("$most", most.get() in 2..4)
    }

    private companion object {
        const val API = "/pre/__miniserve_internal/api"
    }
}
