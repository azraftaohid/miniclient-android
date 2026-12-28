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
        assertFalse(approved.isCertificateAuthority)
        assertTrue(authority.approved().isCertificateAuthority)
        for (broken in listOf(ByteArray(0), byteArrayOf(1, 2, 3), approved.encoded.copyOf(100))) {
            assertThrows(CertificateException::class.java) { ApprovedCertificate(broken) }
        }
    }

    // Custom / user CA trust

    private fun issuedBy(
        ca: HeldCertificate,
        vararg hosts: String,
        commonName: String = "issued",
    ) = HeldCertificate.Builder().signedBy(ca).commonName(commonName)
        .apply { hosts.forEach(::addSubjectAlternativeName) }
        .build()

    @Test
    fun `a certificate signed by a custom CA connects directly and via intermediate without approval`() {
        val rootCa = HeldCertificate.Builder().certificateAuthority(1).commonName("Homelab Root").build()
        val intermediateCa = HeldCertificate.Builder().certificateAuthority(0).signedBy(rootCa)
            .commonName("Homelab Intermediate").build()
        val directLeaf = issuedBy(rootCa, "localhost", "127.0.0.1")
        val chainedLeaf = issuedBy(intermediateCa, "localhost", "127.0.0.1")

        val clients = HttpClients(trusting(authority))
        clients.updateAdditionalAuthorities(listOf(rootCa.certificate))

        val directApi = api(serve(directLeaf), clients = clients)
        assertConnects(directApi)
        assertFalse(directApi.usedApprovedCertificate)

        val chainedApi = api(serve(chainedLeaf, intermediateCa), clients = clients)
        assertConnects(chainedApi)
        assertFalse(chainedApi.usedApprovedCertificate)
    }

    @Test
    fun `rotating a leaf certificate under the same custom CA succeeds without ChangedCertificate`() {
        val customCa = HeldCertificate.Builder().certificateAuthority(0).commonName("Private CA").build()
        val leaf1 = issuedBy(customCa, "localhost", "127.0.0.1", commonName = "nas-1")
        val leaf2 = issuedBy(customCa, "localhost", "127.0.0.1", commonName = "nas-2")

        val clients = HttpClients(trusting(authority))
        clients.updateAdditionalAuthorities(listOf(customCa.certificate))

        val api1 = api(serve(leaf1), approved = leaf1, clients = clients)
        assertConnects(api1)
        assertFalse(api1.usedApprovedCertificate)

        val api2 = api(serve(leaf2), approved = leaf1, clients = clients)
        assertConnects(api2)
        assertFalse(api2.usedApprovedCertificate)
    }

    @Test
    fun `a certificate signed by a custom CA for the wrong host name fails with WrongHostCertificate`() {
        val customCa = HeldCertificate.Builder().certificateAuthority(0).commonName("Private CA").build()
        val wrongHost = issuedBy(customCa, "other.example.org")
        val server = serve(wrongHost)
        val clients = HttpClients(trusting(authority))
        clients.updateAdditionalAuthorities(listOf(customCa.certificate))

        val failure = errorOf(api(server, clients = clients))

        assertEquals(ServerError.WrongHostCertificate(server.hostName, wrongHost.approved().details), failure.error)
        assertEquals(wrongHost.approved(), failure.rejectedCertificate)
        assertEquals(0, server.requestCount)

        // Approving that exact leaf still allows it via TOFU fallback.
        val approvedApi = api(server, approved = wrongHost, clients = clients)
        assertConnects(approvedApi)
        assertTrue(approvedApi.usedApprovedCertificate)
    }

    @Test
    fun `an expired leaf or expired custom CA is rejected`() {
        val validCa = HeldCertificate.Builder().certificateAuthority(0).commonName("Valid CA").build()
        val expiredLeaf = HeldCertificate.Builder().signedBy(validCa)
            .addSubjectAlternativeName("localhost").addSubjectAlternativeName("127.0.0.1")
            .validityInterval(0, TimeUnit.DAYS.toMillis(1)).build()
        val clients1 = HttpClients(trusting(authority))
        clients1.updateAdditionalAuthorities(listOf(validCa.certificate))
        assertTrue(errorOf(api(serve(expiredLeaf), clients = clients1)).error is ServerError.UntrustedCertificate)

        val expiredCa = HeldCertificate.Builder().certificateAuthority(0).commonName("Expired CA")
            .validityInterval(0, TimeUnit.DAYS.toMillis(1)).build()
        val leafUnderExpiredCa = issuedBy(expiredCa, "localhost", "127.0.0.1")
        val clients2 = HttpClients(trusting(authority))
        clients2.updateAdditionalAuthorities(listOf(expiredCa.certificate))
        assertTrue(errorOf(api(serve(leafUnderExpiredCa), clients = clients2)).error is ServerError.UntrustedCertificate)
    }

    @Test
    fun `removing a custom CA evicts clients and pooled connections and rejects subsequent requests`() {
        val customCa = HeldCertificate.Builder().certificateAuthority(0).commonName("Temp CA").build()
        val leaf = issuedBy(customCa, "localhost", "127.0.0.1")
        val server = serve(leaf).apply { enqueue(file("second")) }
        val clients = HttpClients(trusting(authority))
        clients.updateAdditionalAuthorities(listOf(customCa.certificate))

        val firstApi = api(server, clients = clients)
        assertConnects(firstApi)
        assertEquals(1, server.requestCount)

        // Removing the custom CA must evict cached clients and clear pooled connections.
        clients.updateAdditionalAuthorities(emptyList())
        assertEquals(0, clients.external.connectionPool.connectionCount())

        // Both a new MiniserveApi and the previously acquired one must now reject the server.
        assertTrue(errorOf(api(server, clients = clients)).error is ServerError.UntrustedCertificate)
        assertTrue(errorOf(firstApi).error is ServerError.UntrustedCertificate)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `external client ignores custom and user CAs`() {
        val customCa = HeldCertificate.Builder().certificateAuthority(0).commonName("Private CA").build()
        val leaf = issuedBy(customCa, "localhost", "127.0.0.1", "::1")
        val server = serve(leaf)
        val clients = HttpClients()
        clients.updateAdditionalAuthorities(listOf(customCa.certificate))

        // Saved-server client trusts customCa.
        assertConnects(api(server, clients = clients))

        // Dial the single bound loopback IP so dual-stack "localhost" (::1 + 127.0.0.1) does not fail first with ConnectException.
        val boundHost = requireNotNull(InetAddress.getByName(server.hostName).hostAddress)
        val directUrl = server.url("/a.txt").newBuilder().host(boundHost).build()

        // External client (for Markdown images, etc.) trusts platform CAs ONLY.
        assertThrows(SSLHandshakeException::class.java) {
            clients.external.newCall(Request.Builder().url(directUrl).build()).execute().close()
        }
        assertEquals(
            ServerError.ConnectionLost,
            serverErrorOf { clients.readExternalImage(directUrl.toString(), 100) },
        )
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `lazy initial additional CA loader runs before first TLS handshake and handles empty list`() {
        val customCa = HeldCertificate.Builder().certificateAuthority(0).commonName("Lazy CA").build()
        val leaf = issuedBy(customCa, "localhost", "127.0.0.1")

        var loads = 0
        val clients = HttpClients(trusting(authority)) {
            loads++
            listOf(customCa.certificate)
        }
        assertEquals(0, loads)
        assertConnects(api(serve(leaf), clients = clients))
        assertEquals(1, loads)

        // Empty CA list must not crash TrustManagerFactory.init.
        val emptyClients = HttpClients(trusting(authority)) { emptyList() }
        assertTrue(errorOf(api(serve(leaf), clients = emptyClients)).error is ServerError.UntrustedCertificate)
    }

    // CA certificate parsing (DER & PEM bundles)

    private fun parseErrorOf(bytes: ByteArray): CertificateAuthority.ParseError =
        assertThrows(CertificateAuthority.ParseException::class.java) { CertificateAuthority.parse(bytes) }.reason

    @Test
    fun `DER, single PEM, and multi-certificate PEM CA bundles parse cleanly`() {
        val ca1 = HeldCertificate.Builder().certificateAuthority(1).commonName("Root One").build()
        val ca2 = HeldCertificate.Builder().certificateAuthority(0).commonName("Root Two").build()

        val fromDer = CertificateAuthority.parse(ca1.certificate.encoded)
        assertEquals(1, fromDer.size)
        assertArrayEquals(ca1.certificate.encoded, fromDer.single().encoded)
        assertTrue(fromDer.single().isCertificateAuthority)
        assertTrue(fromDer.single().details.isCertificateAuthority)
        assertEquals("Root One", fromDer.single().details.name)

        val fromPem = CertificateAuthority.parse(ca1.certificatePem().toByteArray())
        assertEquals(fromDer, fromPem)

        val bundleText = "# Bundle comment\r\n${ca1.certificatePem()}\r\n# Second CA\r\n${ca2.certificatePem()}"
        val fromBundle = CertificateAuthority.parse(bundleText.toByteArray())
        assertEquals(listOf(CertificateAuthority(ca1.certificate.encoded), CertificateAuthority(ca2.certificate.encoded)), fromBundle)
        assertEquals(listOf("Root One", "Root Two"), fromBundle.map { it.details.name })
    }

    @Test
    fun `invalid, oversized, private key, and non-CA inputs are rejected`() {
        val ca = HeldCertificate.Builder().certificateAuthority(0).commonName("Good CA").build()
        val leaf = HeldCertificate.Builder().commonName("Leaf Only").build()

        // Empty / whitespace
        assertEquals(CertificateAuthority.ParseError.EMPTY, parseErrorOf(ByteArray(0)))
        assertEquals(CertificateAuthority.ParseError.EMPTY, parseErrorOf("  \r\n\t ".toByteArray()))

        // Oversized (> 64 KiB)
        val oversized = ByteArray(CertificateAuthority.MAX_IMPORT_BYTES + 1) { 'A'.code.toByte() }
        assertEquals(CertificateAuthority.ParseError.TOO_LARGE, parseErrorOf(oversized))

        // Private keys (PEM standalone, PEM bundled with a CA, and DER PKCS#8)
        assertEquals(
            CertificateAuthority.ParseError.PRIVATE_KEY,
            parseErrorOf(ca.privateKeyPkcs8Pem().toByteArray()),
        )
        assertEquals(
            CertificateAuthority.ParseError.PRIVATE_KEY,
            parseErrorOf((ca.certificatePem() + "\n" + ca.privateKeyPkcs8Pem()).toByteArray()),
        )
        assertEquals(
            CertificateAuthority.ParseError.PRIVATE_KEY,
            parseErrorOf(ca.keyPair.private.encoded),
        )

        // Non-CA leaf certs (DER, PEM, and mixed in a bundle with a valid CA)
        assertEquals(CertificateAuthority.ParseError.NOT_A_CA, parseErrorOf(leaf.certificate.encoded))
        assertEquals(CertificateAuthority.ParseError.NOT_A_CA, parseErrorOf(leaf.certificatePem().toByteArray()))
        assertEquals(
            CertificateAuthority.ParseError.NOT_A_CA,
            parseErrorOf((ca.certificatePem() + "\n" + leaf.certificatePem()).toByteArray()),
        )

        // Garbage, truncated DER, trailing bytes, malformed PEM
        assertEquals(CertificateAuthority.ParseError.INVALID, parseErrorOf("not a certificate".toByteArray()))
        assertEquals(CertificateAuthority.ParseError.INVALID, parseErrorOf(byteArrayOf(1, 2, 3, 4)))
        assertEquals(CertificateAuthority.ParseError.INVALID, parseErrorOf(ca.certificate.encoded.copyOf(100)))
        assertEquals(
            CertificateAuthority.ParseError.INVALID,
            parseErrorOf(ca.certificate.encoded + byteArrayOf(0x01, 0x02)),
        )
        assertEquals(
            CertificateAuthority.ParseError.INVALID,
            parseErrorOf("-----BEGIN CERTIFICATE-----\nAAAA".toByteArray()),
        )
        assertEquals(
            CertificateAuthority.ParseError.INVALID,
            parseErrorOf("-----BEGIN PUBLIC KEY-----\nAAAA\n-----END PUBLIC KEY-----\n".toByteArray()),
        )
        assertEquals(
            CertificateAuthority.ParseError.INVALID,
            parseErrorOf("-----BEGIN CERTIFICATE-----\nnot!base64!\n-----END CERTIFICATE-----\n".toByteArray()),
        )
    }
}
