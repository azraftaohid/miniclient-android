package me.azraftaohid.miniclient.contract

import java.io.RandomAccessFile
import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.core.Scheme
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.protocol.HttpClients
import me.azraftaohid.miniclient.protocol.approved
import me.azraftaohid.miniclient.servers.ConnectionAttempt
import me.azraftaohid.miniclient.servers.ConnectionResult
import me.azraftaohid.miniclient.servers.ServerConnector
import me.azraftaohid.miniclient.servers.ServerContent
import me.azraftaohid.miniclient.servers.VerifiedServer
import me.azraftaohid.miniclient.servers.attempt
import me.azraftaohid.miniclient.servers.expect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Connecting to miniserve as a user would, with an address that was typed (Blueprint sections 3.5 and 5.3). */
@RunWith(Parameterized::class)
class ServerConnectorContractTest(private val version: MiniserveVersion) {

    @get:Rule
    val folder = TemporaryFolder()

    @get:Rule
    val keys = TemporaryFolder()

    private val connector = ServerConnector(HttpClients())

    private fun connect(attempt: ConnectionAttempt) = runBlocking { connector.connect(attempt) }

    private val MiniserveProcess.withoutScheme get() = baseUrl.substringAfter("://")

    private fun contentOf(server: MiniserveProcess, path: String = ""): ServerContent =
        connect(attempt("${server.withoutScheme}/$path")).expect<VerifiedServer>().content

    @Test
    fun `without a scheme, a plain server connects over HTTP`() {
        MiniserveProcess.start(version, folder.root, "-a", "me:secret", "--title", "Shared").use { server ->
            val question = connect(attempt(server.withoutScheme)).expect<ConnectionResult.EnterPassword>()
            val verified = connect(question.answer("me", "secret")).expect<VerifiedServer>()
            assertEquals(Scheme.HTTP, verified.address.scheme)
            assertEquals(ServerContent.Folder("Shared"), verified.content)
        }
    }

    @Test
    fun `without a scheme, a self-signed server is asked about and stays with HTTPS`() {
        val certificate = serverCertificate().commonName("nas").build()
        val options = certificate.writeTo(keys.root)
        MiniserveProcess.start(version, folder.root, *options, "-a", "me:secret").use { server ->
            val question = connect(attempt(server.withoutScheme, "me", "secret"))
                .expect<ConnectionResult.ApproveCertificate>()
            assertEquals(ServerError.UntrustedCertificate(certificate.approved().details), question.problem)
            val verified = connect(question.ifApproved).expect<VerifiedServer>()
            assertEquals(server.baseUrl + "/", verified.address.url)
            assertEquals(certificate.approved(), verified.approvedCertificate)
        }
    }

    @Test
    fun `a shared file keeps its own name and type, and is not downloaded`() {
        val file = folder.root.resolve("My film.mkv")
        // A gap takes no space on the disk. With setLength, Java would fill it.
        RandomAccessFile(file, "rw").use {
            it.seek(8L * 1024 * 1024 * 1024)
            it.write(0)
        }
        MiniserveProcess.start(version, file).use { server ->
            val start = System.nanoTime()
            assertEquals(ServerContent.SingleFile("My film.mkv", "video/x-matroska"), contentOf(server))
            val seconds = (System.nanoTime() - start) / 1_000_000_000
            assertTrue("Took $seconds seconds", seconds < 5)
        }
    }

    @Test
    fun `a file shown by a viewer is still a file`() {
        val file = folder.root.write("notes.md", "# Title\n")
        val viewers = if (version == MiniserveVersion.FORK) arrayOf("--viewers") else emptyArray()
        MiniserveProcess.start(version, file, *viewers).use { server ->
            val content = contentOf(server) as ServerContent.SingleFile
            assertEquals("notes.md", content.name)
            // Not the HTML type of the viewer's page. The versions differ in the subtype.
            val type = content.contentType.orEmpty().substringBefore(';')
            assertTrue(type, type == "text/markdown" || type == "text/plain")
        }
    }

    @Test
    fun `folders and websites are told apart`() {
        folder.root.write("index.html", "<h1>Site</h1>")
        folder.root.write("sub/a.txt")
        MiniserveProcess.start(version, folder.root, "--index", "index.html").use { server ->
            assertEquals(ServerContent.Website, contentOf(server))
            assertTrue(contentOf(server, "sub") is ServerContent.Folder)
        }
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun versions() = MiniserveVersion.entries
    }
}
