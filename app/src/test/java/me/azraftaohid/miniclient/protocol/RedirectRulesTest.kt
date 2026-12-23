package me.azraftaohid.miniclient.protocol

import javax.net.ssl.HostnameVerifier
import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.Scheme
import me.azraftaohid.miniclient.core.ServerError
import mockwebserver3.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** Where redirects may lead (`INV-3`, `INV-19`). */
class RedirectRulesTest {

    private val http = MockWebServer()
    private val https = MockWebServer()
    private val other = MockWebServer()
    private val file = RemotePath(listOf("a.txt"))

    private val certificate = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
    private val trust = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()

    @Before
    fun start() {
        https.useHttps(HandshakeCertificates.Builder().heldCertificate(certificate).build().sslSocketFactory())
        http.start()
        https.start()
        other.start()
    }

    @After
    fun stop() {
        http.close()
        https.close()
        other.close()
    }

    private fun api(server: MockWebServer): MiniserveApi {
        val rule = CertificateRule(trust.trustManager, HostnameVerifier { _, _ -> true })
        return MiniserveApi(HttpClients(), ServerAccess(server.address("pre"), "me", "secret", rule))
    }

    private fun readError(server: MockWebServer) = serverErrorOf { api(server).readFile(file, 100) }

    @Test
    fun `HTTP to HTTPS on the same host is reported and not followed`() {
        http.enqueue(redirect(https.url("/pre/a.txt").newBuilder().host(http.hostName).build().toString()))
        val expected = http.address("pre").copy(scheme = Scheme.HTTPS, port = https.port)
        assertEquals(ServerError.NowUsesHttps(expected), readError(http))
        assertEquals(0, https.requestCount)
    }

    @Test
    fun `HTTPS to HTTP is refused`() {
        https.enqueue(redirect(http.url("/pre/a.txt").newBuilder().host(https.hostName).build().toString()))
        https.enqueue(redirect("http://example.org/"))
        assertEquals(ServerError.RedirectsToHttp, readError(https))
        assertEquals(ServerError.RedirectsToHttp, readError(https))
        assertEquals(0, http.requestCount)
    }

    @Test
    fun `another host or port is reported and receives nothing`() {
        val target = other.url("/login?next=a").toString()
        http.enqueue(redirect(target))
        assertEquals(ServerError.RedirectsElsewhere(target), readError(http))
        assertEquals(0, other.requestCount)
    }

    @Test
    fun `a password in the redirect is not shown`() {
        http.enqueue(redirect("http://user:pw@example.org/x"))
        assertEquals(ServerError.RedirectsElsewhere("http://example.org/x"), readError(http))
    }

    @Test
    fun `a redirect that is not a web address is reported`() {
        http.enqueue(redirect("app://login"))
        assertEquals(ServerError.RedirectsElsewhere("app://login"), readError(http))
    }

    @Test
    fun `five redirects are followed, but not six`() {
        repeat(5) { http.enqueue(redirect("/pre/x/", 307)) }
        http.enqueue(file(""))
        runBlocking { api(http).isFolder(file) }
        assertEquals(6, http.requestCount)

        repeat(6) { http.enqueue(redirect("/pre/x/", 307)) }
        assertEquals(ServerError.TooManyRedirects, serverErrorOf { api(http).isFolder(file) })
        assertEquals(12, http.requestCount)
    }

    @Test
    fun `a file from another path is not the requested file`() {
        http.enqueue(redirect("/pre/other.txt"))
        http.enqueue(file("other"))
        assertEquals(ServerError.NotAFile, readError(http))
    }
}
