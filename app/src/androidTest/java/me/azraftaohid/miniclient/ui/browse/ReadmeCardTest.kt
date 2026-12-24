package me.azraftaohid.miniclient.ui.browse

import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.MainActivity
import me.azraftaohid.miniclient.MiniClientApp
import me.azraftaohid.miniclient.core.Scheme
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.storage.Settings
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
import org.junit.runner.RunWith

/** The README under the list of files, in the real app (`R-9`, `A-10`, `VIEW-02`). */
@RunWith(AndroidJUnit4::class)
class ReadmeCardTest {

    @get:Rule
    val compose = createComposeRule()

    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as MiniClientApp
    private val server = MockWebServer()
    private val requests = Collections.synchronizedList(mutableListOf<String>())
    private val files = mutableMapOf<String, String>()
    private var readme = "README.md"
    private lateinit var original: Settings
    private lateinit var scenario: ActivityScenario<MainActivity>

    @Before
    fun start() = runBlocking {
        original = app.graph.settings.settings.first()
        app.graph.settings.update { Settings() }
        deleteServers()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.url.encodedPath
                requests += "${request.method} $path"
                val response = answer(path)
                if (request.method != "HEAD") return response
                // The server would send the body otherwise.
                return MockResponse.Builder().code(response.code).headers(response.headers).build()
            }
        }
        server.start()
        app.graph.servers.save(
            ServerProfile(
                "readme-test", "NAS", ServerAddress(Scheme.HTTP, server.hostName, server.port),
                createdAt = 1, lastConnectedAt = 1,
            ),
        )
    }

    @After
    fun stop() = runBlocking {
        server.close()
        deleteServers()
        app.graph.settings.update { original }
    }

    private suspend fun deleteServers() =
        app.graph.servers.servers.first().forEach { app.graph.serverRemover.remove(it.id) }

    private fun answer(path: String): MockResponse {
        files[path]?.let {
            return MockResponse.Builder().setHeader("Content-Type", "text/plain")
                .setHeader("Content-Disposition", "inline; filename=\"x\"").body(it).build()
        }
        if (files.keys.none { it.startsWith("${path.removeSuffix("/")}/") }) return MockResponse(code = 404)
        // B-22
        if (!path.endsWith("/")) return MockResponse.Builder().code(307).setHeader("Location", "$path/").build()
        val names = files.keys.filter { it.startsWith(path) }.map { it.removePrefix(path) }
            .map { if ('/' in it) it.substringBefore('/') + "/" else it }.distinct()
        val rows = names.joinToString("") { name ->
            val kind = if (name.endsWith("/")) "directory" else "file"
            """<tr class="entry-type-$kind"><td><a class="$kind" href="$path$name">$name</a></td></tr>"""
        }
        val below = if (readme !in names) "" else {
            """<div id="readme"><h3 id="readme-filename">$readme</h3><div id="readme-contents">wrong</div></div>"""
        }
        return MockResponse.Builder().setHeader("Content-Type", "text/html").body(
            "<h1 class=\"title\">${if (path == "/") "<bdi>x</bdi>" else "<a href=\"/\"><bdi>x</bdi></a>"}</h1>" +
                "<table><tr><th class=\"name\"></th></tr>$rows</table>$below",
        ).build()
    }

    // The screen

    private fun exists(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun waitFor(matcher: SemanticsMatcher) {
        compose.waitUntil(TIMEOUT) { exists(matcher) }
        compose.waitForIdle()
    }

    private fun click(tag: String) {
        waitFor(hasTestTag(tag))
        compose.onNode(hasTestTag(tag)).performClick()
    }

    private fun launch(check: () -> Unit) {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario.use {
            waitFor(hasTestTag("browse_list"))
            compose.waitUntil(TIMEOUT) { "GET /$readme" in requests }
            compose.waitForIdle()
            showCard()
            check()
        }
    }

    private fun showCard() {
        compose.onNode(hasTestTag("browse_list")).performScrollToNode(hasTestTag("readme_card"))
        waitFor(hasTestTag("readme_card"))
    }

    private fun View.webViews(): List<WebView> = when (this) {
        is WebView -> listOf(this)
        is ViewGroup -> (0 until childCount).flatMap { getChildAt(it).webViews() }
        else -> emptyList()
    }

    private fun webView(): WebView? {
        var found: WebView? = null
        scenario.onActivity { found = it.window.decorView.webViews().singleOrNull() }
        return found
    }

    private fun evaluate(script: String): String {
        val answered = CountDownLatch(1)
        var result = ""
        scenario.onActivity { activity ->
            activity.window.decorView.webViews().single().evaluateJavascript(script) {
                result = it
                answered.countDown()
            }
        }
        assertTrue("No answer to $script", answered.await(TIMEOUT, TimeUnit.MILLISECONDS))
        return result
    }

    private fun waitForPage() =
        compose.waitUntil(TIMEOUT) { webView() != null && evaluate("!!document.querySelector('#content h1')") == "true" }

    private fun tapLink(text: String) {
        evaluate("[...document.querySelectorAll('a')].find(a => a.textContent === '$text').click()")
    }

    private fun count(request: String) = requests.count { it == request }

    // The tests

    private val long = "# Title\n\n[file](docs/a.txt) [folder](docs) [jump](#the-end)\n\n" +
        (1..80).joinToString("\n\n") { "Paragraph $it" } + "\n\n## The end\n"

    @Test
    fun typingInTheFilterNeitherReadsNorRendersTheReadmeAgain() {
        repeat(30) { files["/file$it.txt"] = "x" }
        files["/README.md"] = long
        launch {
            waitForPage()
            val before = webView()
            evaluate("window.marker = 'same page'; 0")
            evaluate("document.querySelector('#content').dataset.marker = 'same'; document.querySelector('h1').id = 'marked'; 0")
            click("filter_toggle")
            for (filter in listOf("f", "file1", "file12", "nothing", "", "README")) {
                compose.onNode(hasTestTag("filter_field")).performTextReplacement(filter)
                compose.waitForIdle()
                assertEquals("With \"$filter\"", before, webView())
                assertEquals("\"same page\"", evaluate("window.marker"))
                assertEquals("Not rendered again", "\"marked\"", evaluate("document.querySelector('h1').id"))
            }
            assertEquals(1, count("GET /README.md"))
            assertEquals(1, count("GET /"))
        }
    }

    @Test
    fun theCardIsCutOffAndOpensTheWholeReadme() {
        files["/README.md"] = long
        launch {
            waitForPage()
            waitFor(hasTestTag("readme_fade"))
            assertTrue(compose.onNode(hasTestTag("readme_card")).getUnclippedBoundsInRoot().height < 500.dp)
            click("readme_open")
            waitFor(hasTestTag("viewer_tab_rendered"))
            waitFor(hasText("README.md"))
        }
    }

    @Test
    fun aShortReadmeTakesOnlyTheSpaceItNeeds() {
        files["/README.md"] = "# Title\n"
        launch {
            waitForPage()
            compose.waitUntil(TIMEOUT) {
                compose.onNode(hasTestTag("readme_card")).getUnclippedBoundsInRoot().height in 90.dp..250.dp
            }
            assertTrue(!exists(hasTestTag("readme_fade")))
        }
    }

    @Test
    fun aFileLinkOpensTheViewer() {
        files["/README.md"] = long
        files["/docs/a.txt"] = "content of a"
        launch {
            waitForPage()
            tapLink("file")
            waitFor(hasTestTag("viewer_text"))
            waitFor(hasText("content of a"))
            assertEquals(1, count("GET /docs/a.txt"))
        }
    }

    @Test
    fun aFolderLinkOpensTheFolder() {
        files["/README.md"] = long
        files["/docs/a.txt"] = "content of a"
        launch {
            waitForPage()
            tapLink("folder")
            waitFor(hasTestTag("entry_a.txt"))
            assertEquals(1, count("GET /docs/"))
        }
    }

    @Test
    fun anAnchorScrollsInsideTheCard() {
        files["/README.md"] = long
        launch {
            waitForPage()
            waitFor(hasTestTag("readme_fade"))
            tapLink("jump")
            compose.waitUntil(TIMEOUT) { evaluate("window.scrollY > 100") == "true" }
        }
    }

    @Test
    fun draggingOverTheCardScrollsTheList() {
        repeat(30) { files["/file$it.txt"] = "x" }
        files["/README.md"] = long
        launch {
            waitForPage()
            val before = compose.onNode(hasTestTag("readme_card")).getUnclippedBoundsInRoot().top
            compose.onNode(hasTestTag("browse_list")).performTouchInput {
                down(center)
                repeat(10) { moveBy(Offset(0f, 30f)) }
                up()
            }
            compose.waitForIdle()
            val after = compose.onNode(hasTestTag("readme_card")).getUnclippedBoundsInRoot().top
            assertTrue("$before to $after", after > before + 50.dp)
        }
    }

    @Test
    fun aPlainReadmeIsShownAsText() {
        readme = "README"
        files["/README"] = "<b>not bold</b> <script>alert(1)</script>\n" + "line\n".repeat(200)
        launch {
            waitFor(hasTestTag("readme_text"))
            compose.onNode(hasTestTag("readme_text")).assertTextContains("<b>not bold</b> <script>", substring = true)
            waitFor(hasTestTag("readme_fade"))
            assertEquals(null, webView())
            click("readme_open")
            waitFor(hasTestTag("viewer_text"))
        }
    }

    private companion object {
        const val TIMEOUT = 20_000L
    }
}
