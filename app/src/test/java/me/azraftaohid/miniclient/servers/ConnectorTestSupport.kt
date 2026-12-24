package me.azraftaohid.miniclient.servers

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import kotlin.concurrent.thread
import me.azraftaohid.miniclient.core.TypedAddress
import mockwebserver3.MockResponse
import org.junit.Assert.assertTrue

internal fun attempt(address: String, user: String = "", password: String = ""): ConnectionAttempt =
    ConnectionAttempt.of(requireNotNull(TypedAddress.parseOrNull(address)), user, password)

/** Returns the outcome if it has the expected type. */
internal inline fun <reified T : ConnectionResult> ConnectionResult.expect(): T {
    assertTrue("Expected ${T::class.simpleName}, but got $this", this is T)
    return this as T
}

internal fun folderHtml(title: String = "Files") =
    """<h1 class="title"><bdi>$title</bdi></h1><table><tr><th class="name">Name</th></tr></table>"""

internal fun folderPage(title: String = "Files"): MockResponse = MockResponse.Builder()
    .setHeader("Content-Type", "text/html; charset=utf-8")
    .body(folderHtml(title))
    .build()

internal val passwordNeeded = MockResponse(code = 401)

/** An address on the internet. */
internal val publicIp: InetAddress = InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8))

/**
 * Speaks only HTTP, and answers every request with [body]. A client that tries HTTPS is disconnected, as
 * miniserve does. `MockWebServer` sometimes leaves such a client waiting instead.
 */
internal class PlainHttpServer(private val body: String) : AutoCloseable {
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val typedAddress = "127.0.0.1:${socket.localPort}"

    init {
        thread(isDaemon = true) {
            while (true) {
                val client = try { socket.accept() } catch (_: SocketException) { break }
                try {
                    client.use(::answer)
                } catch (_: IOException) {
                    // The client went away.
                }
            }
        }
    }

    private fun answer(client: Socket) {
        val request = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        if (request.readLine()?.startsWith("GET ") != true) return
        generateSequence(request::readLine).takeWhile { it.isNotEmpty() }.count()
        client.getOutputStream().write(
            ("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nConnection: close\r\n" +
                "Content-Length: ${body.length}\r\n\r\n$body").toByteArray(),
        )
    }

    override fun close() = socket.close()
}
