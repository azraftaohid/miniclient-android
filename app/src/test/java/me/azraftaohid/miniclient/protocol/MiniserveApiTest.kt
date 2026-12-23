package me.azraftaohid.miniclient.protocol

import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.Scheme
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.Sorting
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** Answers that miniserve itself does not give. The contract tests cover the others. */
class MiniserveApiTest {

    private val server = MockWebServer()

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.close()

    private fun api(user: String = "") = MiniserveApi(HttpClients(), ServerAccess(server.address("pre"), user))

    private fun page(code: Int, type: String?, body: String): MockResponse =
        MockResponse.Builder().code(code).body(body).apply { type?.let { setHeader("Content-Type", it) } }.build()

    private val path = RemotePath(listOf("a b", "c+d.txt"))

    @Test
    fun `requests are built from the root and the path`() = runBlocking {
        server.enqueue(file("text"))
        api().readFile(path, 100)
        val read = server.takeRequest()
        assertEquals("/pre/a%20b/c%2Bd.txt?raw=true", read.target)
        assertEquals("identity", read.headers["Accept-Encoding"])

        server.enqueue(file("text"))
        api().openFolder(path, Sorting())
        assertEquals("/pre/a%20b/c%2Bd.txt/?sort=name&order=desc", server.takeRequest().target)
    }

    @Test
    fun `pages that are not from miniserve are recognized`() {
        server.enqueue(page(200, "text/html", "<html><h1>Router</h1><table></table></html>"))
        assertEquals(ServerError.NotMiniserve, serverErrorOf { api().openAddress() })
        server.enqueue(page(200, "application/json", "{}"))
        assertEquals(ServerError.NotMiniserve, serverErrorOf { api().openAddress() })
        server.enqueue(page(200, null, ""))
        assertEquals(ServerError.NotMiniserve, serverErrorOf { api().openAddress() })
    }

    @Test
    fun `a login page is not a file`() {
        server.enqueue(page(200, "text/html", "<html>Log in</html>"))
        assertEquals(ServerError.NotAFile, serverErrorOf { api().readFile(path, 100) })
    }

    @Test
    fun `part of a file is not the file`() {
        server.enqueue(file("te").newBuilder().code(206).build())
        assertEquals(ServerError.NotAFile, serverErrorOf { api().readFile(path, 100) })
    }

    @Test
    fun `error answers become short messages`() {
        server.enqueue(page(502, "text/html", "<html><script>x</script>Bad gateway</html>"))
        assertEquals(ServerError.Http(502, null), serverErrorOf { api().openAddress() })
        server.enqueue(page(403, "text/plain", "Not allowed"))
        assertEquals(ServerError.Http(403, "Not allowed"), serverErrorOf { api().openAddress() })
        server.enqueue(page(404, "text/plain", "x"))
        assertEquals(ServerError.NotFound, serverErrorOf { api().openAddress() })
        server.enqueue(page(401, "text/plain", "x"))
        assertEquals(ServerError.PasswordRequired, serverErrorOf { api().openAddress() })
        server.enqueue(page(401, "text/plain", "x"))
        assertEquals(ServerError.WrongPassword, serverErrorOf { api("me").openAddress() })
    }

    @Test
    fun `connection problems are told apart`() {
        fun errorAt(address: ServerAddress) =
            serverErrorOf { MiniserveApi(HttpClients(), ServerAccess(address)).openAddress() }

        val freePort = ServerSocket(0).use { it.localPort }
        assertEquals(ServerError.Unreachable("127.0.0.1"), errorAt(ServerAddress(Scheme.HTTP, "127.0.0.1", freePort)))
        assertEquals(
            ServerError.UnknownHost("no-such-host.invalid"),
            errorAt(ServerAddress(Scheme.HTTP, "no-such-host.invalid", 80)),
        )
        // Answers HTTPS with plain HTTP. MockWebServer would sometimes not answer at all.
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { plain ->
            thread {
                plain.accept().use { socket ->
                    socket.getInputStream().read()
                    socket.getOutputStream().write("HTTP/1.1 400 Bad Request\r\n\r\n".toByteArray())
                    socket.shutdownOutput()
                    socket.getInputStream().readBytes()
                }
            }
            val address = ServerAddress(Scheme.HTTPS, "127.0.0.1", plain.localPort)
            assertEquals(ServerError.SecureConnectionFailed, errorAt(address))
        }
    }

    @Test
    fun `the size of a folder is asked for without the prefix`() = runBlocking {
        server.enqueue(MockResponse(body = "1.5 KiB"))
        assertEquals("1.5 KiB", api().folderSize("/pre/api", RemotePath(listOf("a b"))))
        val request = server.takeRequest()
        assertEquals("/pre/api", request.target)
        assertEquals("""{"DirSize":"/a%20b"}""", request.body?.utf8())
    }

    @Test
    fun `servers that do not calculate sizes give none`() = runBlocking {
        server.enqueue(MockResponse(body = "-"))
        assertNull(api().folderSize("/api", RemotePath.ROOT))
        server.enqueue(MockResponse(code = 400, body = "Invalid path"))
        assertNull(api().folderSize("/api", RemotePath.ROOT))
    }

    @Test
    fun `file names are read from the header`() {
        val expected = mapOf(
            "inline; filename=\"a.txt\"" to "a.txt",
            "attachment; filename=\"q\\\"x\\\\y  z.txt\"" to "q\"x\\y  z.txt",
            "inline; filename=\"日本.txt\"; filename*=UTF-8''%E6%97%A5%E6%9C%AC.txt" to "日本.txt",
            "inline; filename=\"?.txt\"; filename*=utf-8''a%2Bb.txt" to "a+b.txt",
            "attachment; filename=plain.zip" to "plain.zip",
            "attachment; filename=\"a; filename*=UTF-8''b\"" to "a; filename*=UTF-8''b",
            "attachment; filename=\"../../evil\"" to null,
            "attachment; filename=\"\"" to null,
            "attachment" to null,
            "" to null,
        )
        assertEquals(expected, expected.keys.associateWith(::fileNameFrom))
    }
}
