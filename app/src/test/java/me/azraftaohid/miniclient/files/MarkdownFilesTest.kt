package me.azraftaohid.miniclient.files

import java.util.Collections
import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.core.Limits
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.protocol.address
import me.azraftaohid.miniclient.protocol.approved
import me.azraftaohid.miniclient.protocol.httpsServer
import me.azraftaohid.miniclient.protocol.redirect
import me.azraftaohid.miniclient.protocol.serverErrorOf
import me.azraftaohid.miniclient.ui.browse.BrowseSetup
import me.azraftaohid.miniclient.ui.browse.page
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Credentials
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Links and images in Markdown: what leads to the server, and who gets the password (`B-22`, `A-4`, `INV-2`). */
class MarkdownFilesTest {

    @get:Rule
    val folder = TemporaryFolder()

    private data class Seen(val method: String, val path: String, val authorization: String?)

    /** Answers with [answers], by path, and remembers every request. */
    private class Site : AutoCloseable {
        val server = MockWebServer()
        val seen: MutableList<Seen> = Collections.synchronizedList(mutableListOf())
        val answers = mutableMapOf<String, MockResponse>()

        init {
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.url.encodedPath
                    seen += Seen(request.method, path, request.headers["Authorization"])
                    val answer = answers[path] ?: return MockResponse(code = 404)
                    if (request.method != "HEAD") return answer
                    return MockResponse.Builder().code(answer.code).headers(answer.headers).build()
                }
            }
            server.start()
        }

        fun url(path: String) = server.url(path).toString()

        fun paths() = synchronized(seen) { seen.map { it.path } }

        override fun close() = server.close()
    }

    private val site = Site()
    private val other = Site()
    private lateinit var app: BrowseSetup

    /** The saved address is a folder below the route prefix. */
    @Before
    fun start() {
        site.answers["/pre/docs/"] = page("a.md", root = "/pre/")
        app = BrowseSetup(folder.root)
        app.save(site.server.address("/pre/docs"), user = "me", password = PASSWORD)
    }

    @After
    fun stop() {
        app.close()
        site.close()
        other.close()
    }

    private fun path(vararg names: String) = RemotePath(names.toList())

    private fun image(type: String = "image/png", isFile: Boolean = true): MockResponse = MockResponse.Builder()
        .setHeader("Content-Type", type)
        .apply { if (isFile) setHeader("Content-Disposition", "inline; filename=\"x\"") }
        .body("pixels")
        .build()

    private fun tooLarge(isFile: Boolean) =
        image(isFile = isFile).newBuilder().setHeader("Content-Length", Limits.LOAD_IMAGE + 1).build()

    private fun resolve(url: String) = runBlocking { app.files.resolveLink("a", url) }

    private fun readLinked(url: String) = runBlocking { app.files.readLinkedImage("a", url) }

    private fun readExternal(url: String) = runBlocking { app.files.readExternalImage(url) }

    // Addresses

    @Test
    fun `a document's URL has the route prefix but no password`() {
        val url = runBlocking { app.files.documentUrl("a", path("docs", "my notes#1.md")) }
        assertEquals(site.url("/pre/docs/my%20notes%231.md"), url)
    }

    // Links

    @Test
    fun `a link is a folder if the server adds a slash`() {
        site.answers["/pre/docs"] = redirect("/pre/docs/", code = 307)
        site.answers["/pre/docs/my%20notes.txt"] = image("text/plain")
        assertEquals(RemoteLink.Folder(path("docs")), resolve(site.url("/pre/docs")))
        assertEquals(RemoteLink.File(path("docs", "my notes.txt")), resolve(site.url("/pre/docs/my%20notes.txt")))
        assertEquals(RemoteLink.File(path("docs", "my notes.txt")), resolve(site.url("/pre/docs/my%20notes.txt#part")))
    }

    @Test
    fun `a link that leads nowhere fails`() {
        assertEquals(ServerError.NotFound, serverErrorOf { app.files.resolveLink("a", site.url("/pre/gone.md")) })
    }

    @Test
    fun `links that leave the server are not requested`() {
        val outside = listOf(
            other.url("/pre/docs/a.md"),
            site.url("/elsewhere/a.md"),
            site.url("/prefix/a.md"),
            "https://example.org/a.md",
        )
        for (url in outside) assertEquals(RemoteLink.External(url), resolve(url))
        assertEquals(emptyList<String>(), other.paths())
        assertEquals("Only the root was looked up", emptyList<String>(), site.paths().filter { it != "/pre/docs/" })
    }

    // Images on the server

    @Test
    fun `images below the root are loaded with the password`() {
        site.answers["/pre/pics/a.png"] = image()
        val result = checkNotNull(readLinked(site.url("/pre/pics/a.png")))
        assertArrayEquals("pixels".toByteArray(), result.bytes)
        assertEquals("image/png", result.mimeType)
        val request = synchronized(site.seen) { site.seen.single { it.path == "/pre/pics/a.png" } }
        assertEquals(Credentials.basic("me", PASSWORD), request.authorization)
    }

    @Test
    fun `images elsewhere are not requested as the server's own`() {
        other.answers["/pre/pics/a.png"] = image()
        site.answers["/elsewhere/a.png"] = image()
        val outside = listOf(
            other.url("/pre/pics/a.png"),
            site.url("/elsewhere/a.png"),
            "${site.url("/pre")}/../elsewhere/a.png",
            "https://example.org/a.png",
        )
        for (url in outside) {
            assertNull(url, readLinked(url))
        }
        assertEquals(emptyList<String>(), other.paths())
        assertEquals(emptyList<String>(), site.paths().filter { it != "/pre/docs/" })
    }

    @Test
    fun `an image on the server must be a file of an image type within the limit`() {
        site.answers["/pre/page.png"] = image("text/html")
        site.answers["/pre/login.png"] = image(isFile = false)
        site.answers["/pre/huge.png"] = tooLarge(isFile = true)
        fun errorOf(path: String) = serverErrorOf { app.files.readLinkedImage("a", site.url(path)) }
        assertEquals(ServerError.NotAnImage, errorOf("/pre/page.png"))
        assertEquals(ServerError.NotAFile, errorOf("/pre/login.png"))
        assertEquals(ServerError.TooLarge(Limits.LOAD_IMAGE), errorOf("/pre/huge.png"))
        assertEquals(ServerError.NotFound, errorOf("/pre/gone.png"))
    }

    @Test
    fun `an image on the server cannot lead to another one`() {
        site.answers["/pre/a.png"] = redirect(other.url("/a.png"))
        other.answers["/a.png"] = image()
        serverErrorOf { app.files.readLinkedImage("a", site.url("/pre/a.png")) }
        assertEquals(emptyList<String>(), other.paths())
    }

    // Images on other sites

    @Test
    fun `external images never get the password, not even on the server itself`() {
        other.answers["/a.png"] = image(isFile = false)
        other.answers["/b.png"] = redirect(site.url("/pre/b.png"))
        site.answers["/pre/b.png"] = image()
        assertArrayEquals("pixels".toByteArray(), readExternal(other.url("/a.png")).bytes)
        assertNotNull(readExternal(other.url("/b.png")))
        val requests = other.seen.toList() + site.seen.toList()
        assertEquals(listOf("/a.png", "/b.png", "/pre/b.png"), requests.map { it.path })
        assertEquals(listOf(null, null, null), requests.map { it.authorization })
    }

    @Test
    fun `external images are redirected at most five times`() {
        repeat(6) { other.answers["/$it"] = redirect("/${it + 1}") }
        other.answers["/6"] = image(isFile = false)
        assertEquals("image/png", readExternal(other.url("/1")).mimeType)
        assertEquals(ServerError.TooManyRedirects, serverErrorOf { app.files.readExternalImage(other.url("/0")) })
    }

    @Test
    fun `an external image must be of an image type within the limit`() {
        other.answers["/page"] = image("text/html", isFile = false)
        other.answers["/huge"] = tooLarge(isFile = false)
        assertEquals(ServerError.NotAnImage, serverErrorOf { app.files.readExternalImage(other.url("/page")) })
        assertEquals(
            ServerError.TooLarge(Limits.LOAD_IMAGE),
            serverErrorOf { app.files.readExternalImage(other.url("/huge")) },
        )
    }

    @Test
    fun `a certificate approved for the server does not count for external images`() {
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        httpsServer(certificate).use { secure ->
            app.save(secure.address("/pre"), approved = certificate.approved())
            serverErrorOf { app.files.readExternalImage(secure.url("/a.png").toString()) }
            assertEquals(0, secure.requestCount)
        }
    }

    private companion object {
        const val PASSWORD = "secret"
    }
}
