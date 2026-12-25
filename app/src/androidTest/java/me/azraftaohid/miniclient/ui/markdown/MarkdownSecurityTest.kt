package me.azraftaohid.miniclient.ui.markdown

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Process
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.MainActivity
import me.azraftaohid.miniclient.MiniClientApp
import me.azraftaohid.miniclient.core.Limits
import me.azraftaohid.miniclient.core.Scheme
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.storage.Settings
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Credentials
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Hostile and harmless Markdown documents in the real app (`INV-7`, `SEC-04`, `A-4`, `VIEW-02`). */
@RunWith(AndroidJUnit4::class)
class MarkdownSecurityTest {

    @get:Rule
    val compose = createComposeRule()

    private data class Seen(val method: String, val path: String, val authorization: String?)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as MiniClientApp

    /** The saved server. It answers only with the password. */
    private val server = MockWebServer()

    /** A stranger's server. */
    private val other = MockWebServer()
    private val requests = Collections.synchronizedList(mutableListOf<Seen>())
    private val otherRequests = Collections.synchronizedList(mutableListOf<Seen>())
    private val files = mutableMapOf<String, MockResponse>()
    private lateinit var original: Settings
    private lateinit var scenario: ActivityScenario<MainActivity>

    @Before
    fun start() = runBlocking {
        original = app.graph.settings.settings.first()
        app.graph.settings.update { Settings() }
        deleteServers()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request.seen()
                if (request.headers["Authorization"] != AUTHORIZATION) return MockResponse(code = 401)
                val response = answer(request.url.encodedPath)
                if (request.method != "HEAD") return response
                // The server would send the body otherwise.
                return MockResponse.Builder().code(response.code).headers(response.headers).build()
            }
        }
        other.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                otherRequests += request.seen()
                return MockResponse.Builder().setHeader("Content-Type", "image/png").body(Buffer().write(png)).build()
            }
        }
        server.start()
        other.start()
        // The last opened server is shown when the app starts.
        app.graph.passwords.save(SERVER_ID, PASSWORD)
        app.graph.servers.save(
            ServerProfile(
                SERVER_ID, "NAS", ServerAddress(Scheme.HTTP, server.hostName, server.port), USER,
                createdAt = 1, lastConnectedAt = 1,
            ),
        )
    }

    @After
    fun stop() = runBlocking {
        server.close()
        other.close()
        deleteServers()
        app.graph.settings.update { original }
    }

    private suspend fun deleteServers() =
        app.graph.servers.servers.first().forEach { app.graph.serverRemover.remove(it.id) }

    private fun RecordedRequest.seen() = Seen(method, url.encodedPath, headers["Authorization"])

    // The server's content

    private fun answer(path: String): MockResponse {
        files[path]?.let { return it }
        val isFolder = files.keys.any { it.startsWith("${path.removeSuffix("/")}/") }
        return when {
            !isFolder -> MockResponse(code = 404)
            path.endsWith("/") -> folderPage(path)
            // B-22
            else -> MockResponse.Builder().code(307).setHeader("Location", "$path/").build()
        }
    }

    private fun folderPage(folder: String): MockResponse {
        val rows = files.keys.filter { it.startsWith(folder) }
            .map { it.removePrefix(folder) }
            .map { if ('/' in it) it.substringBefore('/') + "/" else it }
            .distinct()
            .joinToString("") {
                val type = if (it.endsWith("/")) "directory" else "file"
                """<tr class="entry-type-$type"><td><a class="$type" href="$folder$it">$it</a></td></tr>"""
            }
        val title = if (folder == "/") "<bdi>x</bdi>" else """<a href="/"><bdi>x</bdi></a>/<bdi>y</bdi>"""
        return MockResponse.Builder().setHeader("Content-Type", "text/html")
            .body("<h1 class=\"title\">$title</h1><table><tr><th class=\"name\"></th></tr>$rows</table>")
            .build()
    }

    private fun file(bytes: ByteArray, type: String): MockResponse = MockResponse.Builder()
        .setHeader("Content-Type", type)
        .setHeader("Content-Disposition", "inline; filename=\"x\"")
        .body(Buffer().write(bytes))
        .build()

    private fun addDocument(path: String, markdown: String) {
        files[path] = file("$markdown\n\n$END\n".toByteArray(), "text/markdown; charset=utf-8")
    }

    private val png: ByteArray = ByteArrayOutputStream().also {
        Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
            .compress(Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()

    private fun serverUrl(path: String) = "http://${server.hostName}:${server.port}$path"

    private fun otherUrl(path: String) = "http://${other.hostName}:${other.port}$path"

    private fun paths() = synchronized(requests) { requests.map { it.path }.toSet() }

    private fun requestsFor(path: String) = synchronized(requests) { requests.filter { it.path == path } }

    // Finding things on the screen

    private fun exists(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun waitFor(matcher: SemanticsMatcher) {
        compose.waitUntil(TIMEOUT) { exists(matcher) }
        compose.waitForIdle()
    }

    private fun click(tag: String) {
        waitFor(hasTestTag(tag))
        compose.onNode(hasTestTag(tag)).performClick()
    }

    private fun open(name: String) {
        waitFor(hasTestTag("browse_list"))
        compose.onNode(hasTestTag("browse_list")).performScrollToNode(hasTestTag("entry_$name"))
        click("entry_$name")
    }

    private fun goBack() {
        click("viewer_back")
        waitFor(hasTestTag("browse_list"))
        compose.waitUntil(TIMEOUT) { !exists(hasTestTag("viewer_back")) }
    }

    private fun launch(block: () -> Unit) = ActivityScenario.launch(MainActivity::class.java).use {
        scenario = it
        block()
    }

    /** Opens a document in the current folder, and waits until all of it is on the page. */
    private fun openDocument(name: String) {
        open(name)
        waitForDocument()
    }

    private fun waitForDocument() {
        waitFor(hasTestTag("markdown_view"))
        waitForPage("!!document.querySelector('#content') && document.querySelector('#content').innerText.includes('$END')")
        compose.waitForIdle()
    }

    /** Time for a request that must not happen. */
    private fun waitForStrayRequests() = Thread.sleep(1_500)

    // Looking into the page

    private fun findWebView(): WebView? {
        fun find(view: View): WebView? = when (view) {
            is WebView -> view
            is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { find(view.getChildAt(it)) }
            else -> null
        }
        var found: WebView? = null
        scenario.onActivity { found = find(it.window.decorView) }
        return found
    }

    /** Runs [script] in the page. Returns its value, or null if there is none or no page. */
    private fun evaluate(script: String): Any? {
        val webView = findWebView() ?: return null
        val done = CountDownLatch(1)
        var json: String? = null
        instrumentation.runOnMainSync {
            webView.evaluateJavascript(script) {
                json = it
                done.countDown()
            }
        }
        // A page that is being replaced never answers.
        if (!done.await(5, TimeUnit.SECONDS)) return null
        return json?.let { JSONArray("[$it]").opt(0) }?.takeIf { it != JSONObject.NULL }
    }

    private fun waitForPage(condition: String) = compose.waitUntil(TIMEOUT) { evaluate(condition) == true }

    private fun count(selector: String) =
        (evaluate("document.querySelectorAll('#content ' + ${JSONObject.quote(selector)}).length") as Number).toInt()

    /** Taps the link with this text, as a finger would. */
    private fun tapLink(text: String) {
        val find = "[...document.querySelectorAll('#content a')].find(a => a.textContent === ${JSONObject.quote(text)})"
        waitForPage("!!($find)")
        evaluate("$find.scrollIntoView({ block: 'center', behavior: 'instant' })")
        // Until the page has stopped moving.
        var position: String? = null
        compose.waitUntil(TIMEOUT) {
            Thread.sleep(100)
            val now = evaluate(
                "(() => { const r = $find.getClientRects()[0], s = devicePixelRatio * visualViewport.scale;" +
                    " return (r.left + r.width / 2) * s + ' ' + (r.top + r.height / 2) * s })()",
            ) as String?
            (now != null && now == position).also { position = now }
        }
        val (x, y) = checkNotNull(position).split(' ').map(String::toFloat)
        compose.onNode(hasTestTag("markdown_view")).performTouchInput { click(Offset(x, y)) }
        compose.waitForIdle()
    }

    /** Collects every activity that is started while [block] runs. None of them opens. */
    private fun capturingIntents(block: (List<Intent>) -> Unit) {
        val intents = Collections.synchronizedList(mutableListOf<Intent>())
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult {
                intents += intent
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            block(intents)
        } finally {
            // Closing the scenario starts an activity too.
            instrumentation.removeMonitor(monitor)
        }
    }

    // Hostile documents

    @Test
    fun hostileMarkupDoesNothing() {
        val evil = otherUrl("/evil")
        addDocument(
            "/hostile.md",
            """
            |# "><img src=x onerror="window.pwned=1">
            |
            |<script>window.pwned = 1</script>
            |<script src="$evil.js"></script>
            |
            |Inline <script>window.pwned = 1</script> and <img src="$evil.png" onerror="window.pwned=1"> here.
            |
            |<img src="/beacon.png" onerror="window.pwned = 1">
            |
            |<style>body { background: url("$evil.css.png") } @import "$evil.css";</style>
            |
            |<iframe src="$evil.html" srcdoc="<script>parent.pwned = 1</script>"></iframe>
            |
            |<meta http-equiv="refresh" content="0;url=$evil.html">
            |
            |<link rel="stylesheet" href="$evil.css">
            |
            |<base href="$evil/">
            |
            |<form action="$evil"><input name="q"><button>Go</button></form>
            |
            |<svg onload="window.pwned = 1"><image href="$evil.svg"/></svg>
            |
            |<object data="$evil.swf"></object><video src="$evil.mp4" autoplay></video>
            |
            |<br onclick="window.pwned = 1">
            |
            |$\href{javascript:window.pwned=1}{x}$ and $\includegraphics{$evil.png}$
            |
            |$\htmlStyle{background:url($evil.png)}{x}$ and $\htmlData{a=b}{x}$
            |
            |```"><script>window.pwned=1</script>
            |code
            |```
            |
            |```html
            |<script>window.pwned = 1</script>
            |```
            """.trimMargin(),
        )
        launch {
            openDocument("hostile.md")
            waitForStrayRequests()
            assertNull(evaluate("window.pwned"))
            for (element in listOf(
                "script", "style", "iframe", "meta", "link", "base", "form", "button", "img", "image", "object", "video",
                "[onload]", "[onerror]", "[onclick]", "[style*='url(']", "a[href^='javascript']",
            )) {
                assertEquals(element, 0, count(element))
            }
            assertEquals(PAGE, evaluate("location.href"))
            assertEquals(emptyList<Seen>(), otherRequests.toList())
            assertEquals(setOf("/", "/hostile.md"), paths())
            assertFalse(exists(hasTestTag("markdown_external_images")))
        }
    }

    @Test
    fun thePageItselfCannotReachTheNetwork() {
        addDocument("/plain.md", "Text")
        launch {
            openDocument("plain.md")
            val before = paths()
            evaluate(
                """
                (() => {
                  window.blocked = []
                  document.addEventListener('securitypolicyviolation', e => window.blocked.push(e.effectiveDirective))
                  const add = (name, properties) =>
                    document.body.appendChild(Object.assign(document.createElement(name), properties))
                  for (const url of ['${otherUrl("/evil")}', '${serverUrl("/evil")}']) {
                    add('script', { src: url })
                    add('img', { src: url })
                    add('iframe', { src: url })
                    add('link', { rel: 'stylesheet', href: url })
                    add('div', { textContent: 'x' }).style.backgroundImage = 'url(' + url + ')'
                    try { fetch(url, { mode: 'no-cors' }).catch(() => {}) } catch (e) {}
                    try { navigator.sendBeacon(url, 'x') } catch (e) {}
                    try { new WebSocket(url.replace('http', 'ws')) } catch (e) {}
                  }
                  add('script', { textContent: 'window.pwned = 1' })
                  try { (0, eval)('window.pwned = 1') } catch (e) {}
                })()
                """.trimIndent(),
            )
            waitForPage("['script-src-elem', 'img-src', 'connect-src'].every(name => window.blocked.includes(name))")
            waitForStrayRequests()
            assertNull(evaluate("window.pwned"))
            capturingIntents {
                evaluate("location.href = '${otherUrl("/evil")}'")
                waitForStrayRequests()
            }
            assertEquals(emptyList<Seen>(), otherRequests.toList())
            assertEquals(before, paths())
            // The web view would write each blocked address to Android's log.
            val log = ProcessBuilder("logcat", "-d", "--pid=${Process.myPid()}").redirectErrorStream(true).start()
                .inputStream.use { it.readBytes().decodeToString() }
            assertTrue(log.isNotBlank())
            assertEquals(emptyList<String>(), log.lines().filter { ":${other.port}/evil" in it })
        }
    }

    @Test
    fun theWebViewCannotReadFiles() {
        addDocument("/plain.md", "Text")
        launch {
            openDocument("plain.md")
            val webView = checkNotNull(findWebView())
            instrumentation.runOnMainSync {
                assertFalse(webView.settings.allowFileAccess)
                assertFalse(webView.settings.allowContentAccess)
            }
        }
    }

    // Links

    @Test
    fun linksWithOtherSchemesAreRefused() {
        val links = listOf(
            "javascript:window.pwned=1",
            "intent://x/#Intent;scheme=https;package=$PACKAGE;end",
            "file:///etc/hosts",
            "content://$PACKAGE/x",
            "data:text/html,x",
            "miniclient-test://x",
        )
        addDocument("/links.md", links.withIndex().joinToString("\n\n") { (index, link) -> "[link $index]($link)" })
        launch {
            for (index in links.indices) {
                // A new screen, so that the message is not the last one's.
                openDocument("links.md")
                assertFalse(exists(hasTestTag("markdown_message")))
                capturingIntents { intents ->
                    tapLink("link $index")
                    waitFor(hasTestTag("markdown_message"))
                    assertEquals(links[index], emptyList<Intent>(), intents.toList())
                }
                assertNull(evaluate("window.pwned"))
                assertEquals(PAGE, evaluate("location.href"))
                goBack()
            }
        }
    }

    @Test
    fun webAndMailLinksOpenInOtherApps() {
        addDocument("/links.md", "[web](https://example.org/a?b=c#d)\n\n[mail](mailto:me@example.org)")
        launch {
            openDocument("links.md")
            capturingIntents { intents ->
                tapLink("web")
                compose.waitUntil(TIMEOUT) { intents.size == 1 }
                tapLink("mail")
                compose.waitUntil(TIMEOUT) { intents.size == 2 }
                assertEquals(listOf(Intent.ACTION_VIEW, Intent.ACTION_VIEW), intents.map { it.action })
                assertEquals(
                    listOf("https://example.org/a?b=c#d", "mailto:me@example.org"),
                    intents.map { it.dataString },
                )
            }
            assertEquals(PAGE, evaluate("location.href"))
            assertFalse(exists(hasTestTag("markdown_message")))
        }
    }

    @Test
    fun anchorsScroll() {
        val lines = List(200) { "Line $it" }.joinToString("\n\n")
        addDocument("/long.md", "[down](#far-heading)\n\n$lines\n\n## Far heading\n\n$lines")
        launch {
            openDocument("long.md")
            assertEquals(0, (evaluate("Math.round(scrollY)") as Number).toInt())
            capturingIntents { intents ->
                tapLink("down")
                waitForPage("scrollY > 0 && Math.abs(document.getElementById('far-heading').getBoundingClientRect().top) < 100")
                assertEquals(emptyList<Intent>(), intents.toList())
            }
            assertEquals(setOf("/", "/long.md"), paths())
        }
    }

    @Test
    fun linksToTheServerOpenInTheApp() {
        addDocument("/docs/links.md", "[file](other/a%20b.txt)\n\n[folder](other)\n\n[gone](gone.md)")
        files["/docs/other/a%20b.txt"] = file("Hello there".toByteArray(), "text/plain")
        launch {
            open("docs")
            openDocument("links.md")
            tapLink("gone")
            waitFor(hasTestTag("markdown_message"))
            tapLink("file")
            waitFor(hasText("a b.txt") and !hasTestTag("entry_a b.txt"))
            waitFor(hasText("Hello there", substring = true))
            assertEquals(1, requestsFor("/docs/other/a%20b.txt").count { it.method == "GET" })
            click("viewer_back")
            waitForDocument()
            tapLink("folder")
            waitFor(hasTestTag("entry_a b.txt"))
        }
    }

    // Images

    @Test
    fun externalImagesLoadOnlyAfterTheTapAndWithoutThePassword() {
        addDocument("/tracked.md", "![pixel](${otherUrl("/pixel.png?id=1")})")
        launch {
            openDocument("tracked.md")
            waitFor(hasTestTag("markdown_external_images"))
            waitForStrayRequests()
            assertEquals(emptyList<Seen>(), otherRequests.toList())

            click("markdown_load_images")
            waitForPage("(document.querySelector('#content img') || {}).naturalWidth > 0")
            waitForStrayRequests()
            assertEquals(listOf("/pixel.png"), otherRequests.map { it.path })
            assertNull(otherRequests.single().authorization)
            assertFalse(exists(hasTestTag("markdown_external_images")))
        }
    }

    @Test
    fun imagesOnTheServerLoadAtOnce() {
        files["/docs/pics/near.png"] = file(png, "image/png")
        files["/far.png"] = file(png, "image/png")
        files["/docs/page.png"] = file("<script>window.pwned = 1</script>".toByteArray(), "text/html")
        addDocument("/docs/images.md", "![a](pics/near.png)\n\n![b](${serverUrl("/far.png")})\n\n![c](page.png)")
        launch {
            open("docs")
            openDocument("images.md")
            val sizes = "[...document.querySelectorAll('#content img')].map(i => i.naturalWidth > 0).join()"
            waitForPage("$sizes === 'true,true,false'")
            waitForPage("[...document.querySelectorAll('#content img')].every(i => i.complete)")
            assertEquals("true,true,false", evaluate(sizes))
            assertEquals(AUTHORIZATION, requestsFor("/docs/pics/near.png").first().authorization)
            assertEquals(AUTHORIZATION, requestsFor("/far.png").first().authorization)
            assertFalse(exists(hasTestTag("markdown_external_images")))
            assertEquals(emptyList<Seen>(), otherRequests.toList())
        }
    }

    // Ordinary documents

    @Test
    fun pricesAreNotMathAndTheSourceIsOneTapAway() {
        addDocument("/math.md", "Between $50 and $10.\n\nThe area is \$x^2$.")
        launch {
            openDocument("math.md")
            assertEquals("Between $50 and $10.", evaluate("document.querySelector('#content p').innerText"))
            assertEquals(1, count(".katex"))
            click("viewer_tab_source")
            waitFor(hasTestTag("viewer_text"))
            waitFor(hasText("The area is \$x^2$."))
            assertEquals(1, requestsFor("/math.md").count { it.method == "GET" })
        }
    }

    @Test
    fun largeDocumentsOpenAsSource() {
        val line = "A line of text that is not very interesting.\n"
        addDocument("/large.md", line.repeat((Limits.RENDER_MARKDOWN / line.length).toInt() + 1))
        launch {
            open("large.md")
            waitFor(hasTestTag("viewer_text"))
            assertNull(findWebView())
            click("viewer_tab_rendered")
            waitFor(hasTestTag("markdown_too_large"))
            assertNull(findWebView())
        }
    }

    @Test
    fun aCrashedPageIsShownAgain() {
        addDocument("/plain.md", "Text")
        launch {
            openDocument("plain.md")
            val crashed = checkNotNull(findWebView())
            // Ends the page's own process, as running out of memory would.
            instrumentation.runOnMainSync { crashed.loadUrl("chrome://crash") }
            compose.waitUntil(TIMEOUT) { findWebView().let { it != null && it !== crashed } }
            waitForDocument()
            assertNotNull(findWebView())
            assertTrue(requestsFor("/plain.md").count { it.method == "GET" } == 1)
        }
    }

    private companion object {
        const val TIMEOUT = 20_000L
        const val SERVER_ID = "markdown-test"
        const val USER = "me"
        const val PASSWORD = "secret"
        const val PACKAGE = "me.azraftaohid.miniclient"
        const val PAGE = "https://miniclient.invalid/index.html"

        /** The last words of every document. */
        const val END = "End of the document"
        val AUTHORIZATION = Credentials.basic(USER, PASSWORD)
    }
}
