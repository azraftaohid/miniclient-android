package me.azraftaohid.miniclient.servers

import java.net.ServerSocket
import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.core.Scheme
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.protocol.HttpClients
import me.azraftaohid.miniclient.protocol.address
import me.azraftaohid.miniclient.protocol.approved
import me.azraftaohid.miniclient.protocol.httpsServer
import me.azraftaohid.miniclient.protocol.redirect
import me.azraftaohid.miniclient.protocol.trusting
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Credentials
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** Every outcome of checking an address (`R-2`). The contract test runs the same steps against miniserve. */
class ServerConnectorTest {

    private val authority = HeldCertificate.Builder().certificateAuthority(0).build()
    private val certificate = HeldCertificate.Builder().commonName("nas").build()
    private val secret = Credentials.basic("me", "secret")

    private val http = MockWebServer()
    private val other = MockWebServer()
    private lateinit var https: MockWebServer

    @Before
    fun start() {
        http.start()
        other.start()
        https = httpsServer(certificate)
    }

    @After
    fun stop() {
        http.close()
        other.close()
        https.close()
    }

    private val connector = ServerConnector(HttpClients(trusting(authority)))

    private fun connect(attempt: ConnectionAttempt) = runBlocking { connector.connect(attempt) }

    private fun failureOf(attempt: ConnectionAttempt) = connect(attempt).expect<ConnectionResult.Failed>().error

    private fun MockWebServer.typed(scheme: String = "") = "$scheme${hostName}:$port"

    private fun MockWebServer.takePasswords(): List<String?> =
        List(requestCount) { takeRequest().headers["Authorization"] }

    // The password

    @Test
    fun `the first request has no password, although one was typed`() {
        http.enqueue(passwordNeeded)
        http.enqueue(folderPage("Shared"))

        val server = connect(attempt(http.typed("http://"), "me", "secret")).expect<VerifiedServer>()

        assertEquals("me" to "secret", server.user to server.password)
        assertEquals(ServerContent.Folder("Shared"), server.content)
        assertEquals(listOf(null, secret), http.takePasswords())
    }

    @Test
    fun `a password that is not needed is not sent`() {
        http.enqueue(folderPage())
        val server = connect(attempt(http.typed("http://"), "me", "secret")).expect<VerifiedServer>()
        assertEquals("secret", server.password)
        assertEquals(listOf(null), http.takePasswords())
    }

    @Test
    fun `a missing or wrong password is asked for`() {
        http.enqueue(passwordNeeded)
        val missing = connect(attempt(http.typed("http://"))).expect<ConnectionResult.EnterPassword>()
        assertFalse(missing.wasRefused)

        http.enqueue(passwordNeeded)
        http.enqueue(passwordNeeded)
        val wrong = connect(missing.answer("me", "wrong")).expect<ConnectionResult.EnterPassword>()
        assertEquals(true, wrong.wasRefused)

        // Every attempt starts without the password again.
        http.enqueue(passwordNeeded)
        http.enqueue(folderPage())
        connect(wrong.answer("me", "secret")).expect<VerifiedServer>()
        assertEquals(listOf(null, null, Credentials.basic("me", "wrong"), null, secret), http.takePasswords())
    }

    @Test
    fun `credentials in the address are moved out of it`() {
        http.enqueue(passwordNeeded)
        http.enqueue(folderPage())
        val server = connect(attempt("http://me:secret@${http.typed()}/", "old", "old")).expect<VerifiedServer>()
        assertEquals("me" to "secret", server.user to server.password)
        assertFalse("secret" in server.address.url)
        assertEquals(listOf(null, secret), http.takePasswords())
    }

    @Test
    fun `passwords are not printed`() {
        val attempt = attempt(http.typed("http://"), "me", "secret")
        http.enqueue(passwordNeeded)
        http.enqueue(passwordNeeded)
        val question = connect(attempt)
        http.enqueue(folderPage())
        val server = connect(attempt)
        for (value in listOf(attempt, question, server)) assertFalse("secret" in value.toString())
    }

    // Certificates

    @Test
    fun `without a scheme, a self-signed server leads to the certificate question`() {
        val question = connect(attempt(https.typed(), "me", "secret")).expect<ConnectionResult.ApproveCertificate>()
        assertEquals(ServerError.UntrustedCertificate(certificate.approved().details), question.problem)
        assertEquals(0, https.requestCount)

        https.enqueue(passwordNeeded)
        https.enqueue(folderPage())
        val server = connect(question.ifApproved).expect<VerifiedServer>()
        assertEquals(Scheme.HTTPS, server.address.scheme)
        assertEquals(certificate.approved(), server.approvedCertificate)
        assertEquals(listOf(null, secret), https.takePasswords())
    }

    @Test
    fun `once a certificate was seen, blocking HTTPS does not lead to HTTP`() {
        val question = connect(attempt(https.typed(), "me", "secret")).expect<ConnectionResult.ApproveCertificate>()
        assertNull(question.ifApproved.httpFallback)
        https.close()
        assertEquals(ServerError.Unreachable(https.hostName), failureOf(question.ifApproved))
    }

    @Test
    fun `a changed certificate is asked about again`() {
        val old = HeldCertificate.Builder().commonName("nas").build()
        val attempt = attempt(https.typed("https://"), "me", "secret").copy(approvedCertificate = old.approved())
        val question = connect(attempt).expect<ConnectionResult.ApproveCertificate>()
        assertEquals(ServerError.ChangedCertificate(certificate.approved().details), question.problem)
        assertEquals(certificate.approved(), question.ifApproved.approvedCertificate)
        assertEquals(0, https.requestCount)
    }

    @Test
    fun `a trusted certificate for another host name is asked about, also without a scheme`() {
        val wrong = HeldCertificate.Builder().signedBy(authority).addSubjectAlternativeName("nas.example.org").build()
        httpsServer(wrong).use { server ->
            val question = connect(attempt(server.typed())).expect<ConnectionResult.ApproveCertificate>()
            assertEquals(ServerError.WrongHostCertificate(server.hostName, wrong.approved().details), question.problem)
            server.enqueue(folderPage())
            connect(question.ifApproved).expect<VerifiedServer>()
        }
    }

    // Redirects

    @Test
    fun `HTTP to HTTPS updates the address before the password is sent`() {
        http.enqueue(redirect("https://${https.typed()}/"))
        val attempt = attempt(http.typed("http://"), "me", "secret").copy(approvedCertificate = certificate.approved())
        https.enqueue(passwordNeeded)
        https.enqueue(folderPage())

        val server = connect(attempt).expect<VerifiedServer>()

        assertEquals("https://${https.typed()}/", server.address.url)
        assertEquals(listOf(null), http.takePasswords())
        assertEquals(listOf(null, secret), https.takePasswords())
    }

    @Test
    fun `a redirect to HTTPS leads to the certificate question for the new address`() {
        http.enqueue(redirect("https://${https.typed()}/"))
        val question = connect(attempt(http.typed("http://"))).expect<ConnectionResult.ApproveCertificate>()
        assertEquals("https://${https.typed()}/", question.ifApproved.address.url)
    }

    @Test
    fun `a redirect after the password starts again without it`() {
        http.enqueue(passwordNeeded)
        http.enqueue(redirect("https://${https.typed()}/"))
        https.enqueue(folderPage())
        val attempt = attempt(http.typed("http://"), "me", "secret").copy(approvedCertificate = certificate.approved())
        connect(attempt).expect<VerifiedServer>()
        assertEquals(listOf(null), https.takePasswords())
    }

    @Test
    fun `HTTPS to HTTP is refused`() {
        https.enqueue(redirect("http://${http.typed()}/"))
        val attempt = attempt(https.typed(), "me", "secret").copy(approvedCertificate = certificate.approved())
        assertEquals(ServerError.RedirectsToHttp, failureOf(attempt))
        assertEquals(0, http.requestCount)
    }

    @Test
    fun `another host is reported and receives nothing`() {
        val target = "http://${other.typed()}/login"
        http.enqueue(redirect(target))
        assertEquals(
            ServerError.RedirectsElsewhere(target),
            failureOf(attempt(http.typed("http://"), "me", "secret")),
        )
        assertEquals(0, other.requestCount)
    }

    // Answers

    @Test
    fun `a server that is not running is unreachable`() {
        val port = ServerSocket(0).use { it.localPort }
        for (scheme in listOf("", "http://", "https://")) {
            assertEquals(
                ServerError.Unreachable("127.0.0.1"),
                failureOf(attempt("${scheme}127.0.0.1:$port")),
            )
        }
    }

    @Test
    fun `other pages and errors are reported`() {
        http.enqueue(MockResponse.Builder().setHeader("Content-Type", "text/html").body("<h1>Router</h1>").build())
        assertEquals(ServerError.NotMiniserve, failureOf(attempt(http.typed("http://"))))
        http.enqueue(MockResponse(code = 404))
        assertEquals(ServerError.NotFound, failureOf(attempt(http.typed("http://"))))
    }

    @Test
    fun `a failure names the address that answered`() {
        PlainHttpServer("<h1>Router</h1>").use { server ->
            val failed = connect(attempt(server.typedAddress)).expect<ConnectionResult.Failed>()
            assertEquals(ServerError.NotMiniserve, failed.error)
            assertEquals("http://${server.typedAddress}/", failed.address.url)
        }
    }

    // Saved servers

    private fun saved(server: MockWebServer, user: String = "me") = ServerProfile(
        id = "a", name = "NAS", address = server.address(), user = user, createdAt = 0,
    )

    private fun reconnect(server: ServerProfile, password: String = "secret") =
        runBlocking { connector.reconnect(server, password) }

    @Test
    fun `a saved server gets the password with the first request`() {
        http.enqueue(folderPage())
        reconnect(saved(http)).expect<VerifiedServer>()
        assertEquals(listOf(secret), http.takePasswords())
    }

    @Test
    fun `a saved public address without HTTPS is not asked about again`() {
        val publicConnector = ServerConnector(HttpClients()) { listOf(publicIp) }
        val server = saved(http).copy(address = http.address().copy(host = "localhost"))
        http.enqueue(folderPage())
        runBlocking { publicConnector.reconnect(server, "secret") }.expect<VerifiedServer>()

        // Not even after the password was wrong.
        http.enqueue(passwordNeeded)
        val question = runBlocking { publicConnector.reconnect(server, "old") }.expect<ConnectionResult.EnterPassword>()
        http.enqueue(folderPage())
        runBlocking { publicConnector.connect(question.answer("me", "secret")) }.expect<VerifiedServer>()
    }

    @Test
    fun `a saved server that now uses HTTPS does not get the password there`() {
        http.enqueue(redirect("https://${https.typed()}/"))
        val failed = reconnect(saved(http)).expect<ConnectionResult.Failed>()
        assertEquals(ServerError.NowUsesHttps(https.address()), failed.error)
        assertEquals(0, https.requestCount)
    }

    @Test
    fun `a changed certificate of a saved server is asked about before the password is sent`() {
        val old = HeldCertificate.Builder().commonName("nas").build()
        val question = reconnect(saved(https).copy(approvedCertificate = old.approved()))
            .expect<ConnectionResult.ApproveCertificate>()
        assertEquals(ServerError.ChangedCertificate(certificate.approved().details), question.problem)
        assertEquals(0, https.requestCount)
    }

    @Test
    fun `a stale leaf pin is cleared when the system CA validates the server`() {
        val trusted = HeldCertificate.Builder().signedBy(authority)
            .addSubjectAlternativeName("localhost").addSubjectAlternativeName("127.0.0.1").build()
        val stalePin = HeldCertificate.Builder().commonName("old").build().approved()
        httpsServer(trusted).use { server ->
            // On connect: stale pin is dropped.
            server.enqueue(folderPage())
            val connected = connect(attempt(server.typed("https://")).copy(approvedCertificate = stalePin))
                .expect<VerifiedServer>()
            assertNull(connected.approvedCertificate)

            // On reconnect (rotated cert): stale pin is dropped.
            server.enqueue(folderPage())
            val reconnected = reconnect(saved(server).copy(approvedCertificate = stalePin)).expect<VerifiedServer>()
            assertNull(reconnected.approvedCertificate)

            // On reconnect (same leaf previously pinned, now trusted by CA): pin is dropped too.
            server.enqueue(folderPage())
            val sameLeaf = reconnect(saved(server).copy(approvedCertificate = trusted.approved()))
                .expect<VerifiedServer>()
            assertNull(sameLeaf.approvedCertificate)
        }
    }

    @Test
    fun `a stale leaf pin is cleared when a custom CA validates the server`() {
        val customCa = HeldCertificate.Builder().certificateAuthority(0).commonName("Homelab CA").build()
        val leaf = HeldCertificate.Builder().signedBy(customCa)
            .addSubjectAlternativeName("localhost").addSubjectAlternativeName("127.0.0.1").build()
        val stalePin = HeldCertificate.Builder().commonName("old").build().approved()
        val clients = HttpClients(trusting(authority))
        clients.updateAdditionalAuthorities(listOf(customCa.certificate))
        val customConnector = ServerConnector(clients)

        httpsServer(leaf).use { server ->
            server.enqueue(folderPage())
            val connected = runBlocking {
                customConnector.connect(attempt(server.typed("https://")).copy(approvedCertificate = stalePin))
            }.expect<VerifiedServer>()
            assertNull(connected.approvedCertificate)

            server.enqueue(folderPage())
            val reconnected = runBlocking {
                customConnector.reconnect(saved(server).copy(approvedCertificate = stalePin), "secret")
            }.expect<VerifiedServer>()
            assertNull(reconnected.approvedCertificate)
        }
    }

    @Test
    fun `a leaf pin is kept when a custom-CA certificate has the wrong host name`() {
        val customCa = HeldCertificate.Builder().certificateAuthority(0).commonName("Homelab CA").build()
        val wrongHost = HeldCertificate.Builder().signedBy(customCa)
            .addSubjectAlternativeName("other.example.org").build()
        val clients = HttpClients(trusting(authority))
        clients.updateAdditionalAuthorities(listOf(customCa.certificate))
        val customConnector = ServerConnector(clients)

        httpsServer(wrongHost).use { server ->
            val question = runBlocking {
                customConnector.connect(attempt(server.typed("https://")))
            }.expect<ConnectionResult.ApproveCertificate>()
            assertEquals(ServerError.WrongHostCertificate(server.hostName, wrongHost.approved().details), question.problem)

            server.enqueue(folderPage())
            val verified = runBlocking { customConnector.connect(question.ifApproved) }.expect<VerifiedServer>()
            assertEquals(wrongHost.approved(), verified.approvedCertificate)
        }
    }
}
