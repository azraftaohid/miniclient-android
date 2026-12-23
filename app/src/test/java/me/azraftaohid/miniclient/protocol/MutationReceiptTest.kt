package me.azraftaohid.miniclient.protocol

import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.ServerError
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Only miniserve's own answer counts as success (`INV-14`, `PROT-03`). */
class MutationReceiptTest {

    private val server = MockWebServer()
    private val folder = RemotePath(listOf("a b"))

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.close()

    private fun api() = MiniserveApi(HttpClients(), ServerAccess(server.address("pre"), "me", "secret"))

    private fun upload(): ChangeResult =
        runBlocking { api().upload(folder, UploadFile.of("a.txt", "text".toByteArray())) }

    /** Answers changes with [change], and everything else with a login page. */
    private fun answerChanges(change: (RecordedRequest) -> MockResponse) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                if (request.method == "POST") change(request) else loginPage
        }
    }

    private val loginPage =
        MockResponse.Builder().setHeader("Content-Type", "text/html").body("<html>Log in</html>").build()

    private fun seeOther(location: String?) =
        MockResponse.Builder().code(303).apply { location?.let { setHeader("Location", it) } }.build()

    @Test
    fun `303 with the same Referer is a receipt`() {
        answerChanges { seeOther(it.headers["Referer"]) }
        assertEquals(ChangeResult.CONFIRMED, upload())
        runBlocking { api().delete(folder) }
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `any other redirect or page is not a receipt and is not followed`() {
        val answers = listOf<(String) -> MockResponse>(
            { seeOther(null) },
            { seeOther("/") },
            { seeOther("/login") },
            { seeOther(it.dropLast(1)) },
            { seeOther(it + "0") },
            { redirect(it, 301) },
            { redirect(it, 302) },
            { redirect("/login", 302) },
            { redirect(it, 307) },
            { redirect(it, 308) },
            { loginPage },
            { MockResponse(code = 204) },
            { MockResponse.Builder().code(200).setHeader("Location", it).build() },
        )
        answers.forEachIndexed { index, answer ->
            answerChanges { answer(it.headers["Referer"].orEmpty()) }
            assertEquals("Answer $index", ChangeResult.UNCONFIRMED, upload())
        }
        assertEquals(answers.size, server.requestCount)
    }

    @Test
    fun `an unconfirmed delete or new folder is an error if the folder cannot be read`() {
        answerChanges { redirect("/login") }
        assertEquals(ServerError.NotMiniserve, serverErrorOf { api().delete(folder) })
        assertEquals(ServerError.NotMiniserve, serverErrorOf { api().createFolder(RemotePath.ROOT, "x") })
    }

    @Test
    fun `an error status is an error`() {
        answerChanges { MockResponse(code = 401) }
        assertEquals(ServerError.WrongPassword, serverErrorOf { upload() })
        answerChanges { MockResponse(code = 409) }
        assertEquals(ServerError.NameTaken("a.txt"), serverErrorOf { upload() })
        answerChanges {
            MockResponse.Builder().code(403).setHeader("Content-Type", "text/plain").body("Not allowed").build()
        }
        assertEquals(ServerError.Http(403, "Not allowed"), serverErrorOf { upload() })
        assertEquals(ServerError.Http(403, "Not allowed"), serverErrorOf { api().delete(folder) })
    }

    @Test
    fun `every change has a new receipt without a path or password`() {
        answerChanges { seeOther(it.headers["Referer"]) }
        repeat(2) { upload() }
        val referers = List(2) { requireNotNull(server.takeRequest().headers["Referer"]) }
        assertNotEquals(referers[0], referers[1])
        for (referer in referers) {
            assertTrue(referer, Regex("http://[^/@]+/\\?receipt=[0-9a-f]{32}").matches(referer))
        }
    }

    @Test
    fun `the root cannot be deleted`() {
        val error = runCatching { runBlocking { api().delete(RemotePath.ROOT) } }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertEquals(0, server.requestCount)
    }
}
