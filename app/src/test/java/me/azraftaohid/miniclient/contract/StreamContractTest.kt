package me.azraftaohid.miniclient.contract

import java.io.IOException
import kotlin.random.Random
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException
import me.azraftaohid.miniclient.protocol.FileStream
import me.azraftaohid.miniclient.protocol.HttpClients
import me.azraftaohid.miniclient.protocol.MiniserveApi
import me.azraftaohid.miniclient.protocol.approved
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** What a media player asks of miniserve (`R-25`). */
@RunWith(Parameterized::class)
class StreamContractTest(private val version: MiniserveVersion) {

    @get:Rule
    val folder = TemporaryFolder()

    @get:Rule
    val keys = TemporaryFolder()

    private fun FileStream.request(range: String? = null): Response {
        val request = Request.Builder().url(url).header("Accept-Encoding", "identity")
        if (range != null) request.header("Range", range)
        return calls.newCall(request.build()).execute()
    }

    private fun FileStream.error(): ServerError =
        (assertThrows(IOException::class.java) { request().close() } as ServerException).error

    @Test
    fun `any part can be read with a password and an approved certificate`() {
        val content = Random(1).nextBytes(100_000)
        folder.root.resolve("a film.mp4").writeBytes(content)
        val certificate = serverCertificate().commonName("nas").build()
        MiniserveProcess.start(version, folder.root, "--auth", "me:secret", *certificate.writeTo(keys.root)).use { server ->
            val access = server.access(user = "me", password = "secret")
            val file = pathOf("a film.mp4")
            val stream = MiniserveApi(HttpClients(), access.copy(approvedCertificate = certificate.approved())).streamFile(file)
            assertEquals("${server.baseUrl}/a%20film.mp4?download=true", stream.url)

            stream.request().use { assertArrayEquals(content, it.body.bytes()) }
            stream.request("bytes=90000-").use {
                assertEquals(206 to "bytes 90000-99999/100000", it.code to it.header("Content-Range"))
                assertArrayEquals(content.copyOfRange(90_000, 100_000), it.body.bytes())
            }
            stream.request("bytes=100000-").use { assertEquals(416, it.code) }

            val unapproved = MiniserveApi(HttpClients(), access).streamFile(file)
            assertEquals(ServerError.UntrustedCertificate(certificate.approved().details), unapproved.error())
            val wrong = access.copy(password = "wrong", approvedCertificate = certificate.approved())
            assertEquals(ServerError.WrongPassword, MiniserveApi(HttpClients(), wrong).streamFile(file).error())
        }
    }

    @Test
    fun `only the file itself is accepted`() {
        folder.root.write("films/a.mp4")
        MiniserveProcess.start(version, folder.root).use { server ->
            assertFalse(server.api().streamFile(pathOf("films", "a.mp4")).request().use { it.header("Content-Disposition") } == null)
            assertEquals(ServerError.NotFound, server.api().streamFile(pathOf("b.mp4")).error())
            assertEquals("A folder's page", ServerError.NotAFile, server.api().streamFile(pathOf("films")).error())
        }
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun versions() = MiniserveVersion.entries
    }
}
