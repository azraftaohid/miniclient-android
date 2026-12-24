package me.azraftaohid.miniclient.servers

import java.net.ServerSocket
import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.core.Scheme
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.protocol.HttpClients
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
        assertEquals(
            ConnectionResult.Failed(ServerError.Unreachable(https.hostName)),
            connect(question.ifApproved),
        )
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
        assertEquals(ConnectionResult.Failed(ServerError.RedirectsToHttp), connect(attempt))
        assertEquals(0, http.requestCount)
    }

    @Test
    fun `another host is reported and receives nothing`() {
        val target = "http://${other.typed()}/login"
        http.enqueue(redirect(target))
        assertEquals(
            ConnectionResult.Failed(ServerError.RedirectsElsewhere(target)),
            connect(attempt(http.typed("http://"), "me", "secret")),
        )
        assertEquals(0, other.requestCount)
    }

    // Answers

    @Test
    fun `a server that is not running is unreachable`() {
        val port = ServerSocket(0).use { it.localPort }
        for (scheme in listOf("", "http://", "https://")) {
            assertEquals(
                ConnectionResult.Failed(ServerError.Unreachable("127.0.0.1")),
                connect(attempt("${scheme}127.0.0.1:$port")),
            )
        }
    }

    @Test
    fun `other pages and errors are reported`() {
        http.enqueue(MockResponse.Builder().setHeader("Content-Type", "text/html").body("<h1>Router</h1>").build())
        assertEquals(ConnectionResult.Failed(ServerError.NotMiniserve), connect(attempt(http.typed("http://"))))
        http.enqueue(MockResponse(code = 404))
        assertEquals(ConnectionResult.Failed(ServerError.NotFound), connect(attempt(http.typed("http://"))))
    }
}
