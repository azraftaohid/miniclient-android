package me.azraftaohid.miniclient.protocol

import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.Scheme
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException
import mockwebserver3.MockWebServer
import okhttp3.Request
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which HTTPS connections are used (`INV-4`). */
class ApprovedCertificateTest {

    private val servers = mutableListOf<MockWebServer>()
    private val file = RemotePath(listOf("a.txt"))

    private val authority = HeldCertificate.Builder().certificateAuthority(1).commonName("Authority").build()
    private val selfSigned = HeldCertificate.Builder().commonName("nas").addSubjectAlternativeName("localhost").build()

    @After
    fun stop() = servers.forEach { it.close() }

    private fun serve(certificate: HeldCertificate, vararg intermediates: HeldCertificate): MockWebServer =
        httpsServer(certificate, *intermediates).also {
            servers += it
            it.enqueue(file("hello"))
        }

    private fun api(
        server: MockWebServer,
        approved: HeldCertificate? = null,
        clients: HttpClients = HttpClients(trusting(authority)),
    ) = MiniserveApi(clients, ServerAccess(server.address(), "me", "secret", approved?.approved()))

    private fun errorOf(api: MiniserveApi): ServerException =
        assertThrows(ServerException::class.java) { runBlocking { api.readFile(file, 100) } }

    private fun assertConnects(api: MiniserveApi) =
        assertEquals("hello", runBlocking { api.readFile(file, 100) }.bytes.decodeToString())

    private fun issued(vararg hosts: String) = HeldCertificate.Builder().signedBy(authority).commonName("issued")
        .apply { hosts.forEach(::addSubjectAlternativeName) }
        .build()

    @Test
    fun `an unknown certificate is refused before any request`() {
        val server = serve(selfSigned)
        val api = api(server)
        assertFalse(api.hasSeenCertificate)

        val failure = errorOf(api)

        assertEquals(ServerError.UntrustedCertificate(selfSigned.approved().details), failure.error)
        assertEquals(selfSigned.approved(), failure.rejectedCertificate)
        assertTrue(api.hasSeenCertificate)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `the system's own authorities are used by default`() {
        val server = serve(selfSigned)
        assertTrue(errorOf(api(server, clients = HttpClients())).error is ServerError.UntrustedCertificate)
    }

    @Test
    fun `the approved certificate is accepted, whatever its host name and dates`() {
        val expired = HeldCertificate.Builder().commonName("old").addSubjectAlternativeName("other.example")
            .validityInterval(0, TimeUnit.DAYS.toMillis(1)).build()
        assertConnects(api(serve(selfSigned), approved = selfSigned))
        assertConnects(api(serve(expired), approved = expired))
    }

    @Test
    fun `another certificate is a change, even with the same name and key`() {
        val renewed = HeldCertificate.Builder().commonName("nas").addSubjectAlternativeName("localhost")
            .keyPair(selfSigned.keyPair).serialNumber(2).build()
        val server = serve(renewed)

        val failure = errorOf(api(server, approved = selfSigned))

        assertEquals(ServerError.ChangedCertificate(renewed.approved().details), failure.error)
        assertEquals(renewed.approved(), failure.rejectedCertificate)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `approving an authority does not approve what it issued`() {
        val server = serve(issued("localhost"), authority)
        val api = api(server, approved = authority, clients = HttpClients(trusting(selfSigned)))
        assertTrue(errorOf(api).error is ServerError.ChangedCertificate)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `a trusted certificate needs no approval`() {
        assertConnects(api(serve(issued("localhost"))))
        // For example, a server that got a real certificate.
        assertConnects(api(serve(issued("localhost")), approved = selfSigned))
    }

    @Test
    fun `a trusted certificate for another host can be approved`() {
        val certificate = issued("nas.example.org")
        val server = serve(certificate)

        val failure = errorOf(api(server))

        assertEquals(ServerError.WrongHostCertificate(server.hostName, certificate.approved().details), failure.error)
        assertEquals(certificate.approved(), failure.rejectedCertificate)
        assertEquals(0, server.requestCount)
        assertConnects(api(server, approved = certificate))
    }

    @Test
    fun `a trusted certificate for another host is a change if another one was approved`() {
        val server = serve(issued("attacker.example"))
        assertTrue(errorOf(api(server, approved = selfSigned)).error is ServerError.ChangedCertificate)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `the approval does not count for another host`() {
        val both = HeldCertificate.Builder().addSubjectAlternativeName("localhost")
            .addSubjectAlternativeName("127.0.0.1").build()
        val server = serve(both)
        val client = HttpClients(trusting(authority)).clientFor(ServerAccess(server.address(), approvedCertificate = both.approved()))
        val otherName = if (server.hostName == "127.0.0.1") "localhost" else "127.0.0.1"
        val url = server.url("/").newBuilder().host(otherName).build()

        val failure = assertThrows(IOException::class.java) {
            client.newCall(Request.Builder().url(url).build()).execute().close()
        }

        assertTrue(failure.findRejectedCertificate()?.error is ServerError.UntrustedCertificate)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `an answer in plain HTTP is not a certificate`() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { plain ->
            thread {
                plain.accept().use { socket ->
                    socket.getInputStream().read()
                    socket.getOutputStream().write("HTTP/1.1 400 Bad Request\r\n\r\n".toByteArray())
                    socket.shutdownOutput()
                    socket.getInputStream().readBytes()
                }
            }
            val api = MiniserveApi(HttpClients(), ServerAccess(ServerAddress(Scheme.HTTPS, "127.0.0.1", plain.localPort)))
            val failure = errorOf(api)
            assertEquals(ServerError.SecureConnectionFailed, failure.error)
            assertNull(failure.rejectedCertificate)
            assertFalse(api.hasSeenCertificate)
        }
    }

    @Test
    fun `a refused certificate is found behind an address that does not answer`() {
        val problem = ServerError.UntrustedCertificate(selfSigned.approved().details)
        val rejection = RejectedCertificateException(selfSigned.certificate, problem)
        // OkHttp throws the failure of the first IP address, and adds the others to it.
        val failure = ConnectException("::1 refused")
        failure.addSuppressed(SSLHandshakeException("refused").apply { initCause(rejection) })
        assertSame(rejection, failure.findRejectedCertificate())
        assertSame(rejection, IOException(failure).findRejectedCertificate())

        val circular = IOException("a")
        circular.initCause(IOException("b", circular))
        assertNull(circular.findRejectedCertificate())
    }

    @Test
    fun `separate clients do not share what they know`() {
        val clients = HttpClients(trusting(authority))
        val access = ServerAccess(serve(selfSigned).address())
        errorOf(MiniserveApi(clients.separate(), access))
        assertFalse(clients.hasSeenCertificate(access))
    }

    @Test
    fun `the details describe the certificate`() {
        val certificate = HeldCertificate.Builder().signedBy(authority).commonName("Smith, \"Jo\" + Co")
            .validityInterval(1_700_000_000_000, 1_800_000_000_000).build()
        val details = certificate.approved().details
        assertEquals("Smith, \"Jo\" + Co", details.name)
        assertEquals("Authority", details.issuer)
        assertEquals(1_700_000_000, details.validFrom.epochSecond)
        assertEquals(1_800_000_000, details.validUntil.epochSecond)

        assertEquals(32, details.sha256.split(':').size)
        val digest = MessageDigest.getInstance("SHA-256").digest(certificate.certificate.encoded)
        assertEquals(digest.toHex(), details.sha256.replace(":", "").lowercase())
    }

    @Test
    fun `only the exact bytes are equal, and other data is refused`() {
        val approved = selfSigned.approved()
        assertEquals(approved, ApprovedCertificate(approved.encoded))
        assertEquals(approved.hashCode(), ApprovedCertificate(approved.encoded).hashCode())
        assertArrayEquals(selfSigned.certificate.encoded, approved.encoded)
        assertNotEquals(approved, authority.approved())
        for (broken in listOf(ByteArray(0), byteArrayOf(1, 2, 3), approved.encoded.copyOf(100))) {
            assertThrows(CertificateException::class.java) { ApprovedCertificate(broken) }
        }
    }
}
