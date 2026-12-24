package me.azraftaohid.miniclient.servers

import java.net.InetAddress
import java.net.UnknownHostException
import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.protocol.HttpClients
import me.azraftaohid.miniclient.protocol.approved
import me.azraftaohid.miniclient.protocol.httpsServer
import mockwebserver3.MockWebServer
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** The user is asked before a public address is used without HTTPS (`INV-6`, `OD-9`, `A-1`). */
class PublicAddressTest {

    private val server = MockWebServer()

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.close()

    /** The name "localhost" stands for any host, because [ips] decide what the connector finds. */
    private fun connector(vararg ips: InetAddress) = ServerConnector(HttpClients()) { ips.toList() }

    private fun connect(connector: ServerConnector, attempt: ConnectionAttempt) =
        runBlocking { connector.connect(attempt) }

    private fun failureOf(connector: ServerConnector, attempt: ConnectionAttempt) =
        connect(connector, attempt).expect<ConnectionResult.Failed>().error

    private val address get() = "http://localhost:${server.port}"

    @Test
    fun `a public address without HTTPS is asked about once, before any request`() {
        val connector = connector(publicIp)
        val question = connect(connector, attempt(address, "me", "secret")).expect<ConnectionResult.ConfirmPublicHttp>()
        assertEquals(address, question.address.url.removeSuffix("/"))
        assertEquals(0, server.requestCount)

        // The password question follows, but not the same question again.
        server.enqueue(passwordNeeded)
        server.enqueue(passwordNeeded)
        val password = connect(connector, question.ifAccepted).expect<ConnectionResult.EnterPassword>()
        server.enqueue(passwordNeeded)
        server.enqueue(folderPage())
        connect(connector, password.answer("me", "right")).expect<VerifiedServer>()
    }

    @Test
    fun `one public address among private ones is enough`() {
        val connector = connector(InetAddress.getByName("192.168.1.5"), publicIp)
        connect(connector, attempt(address)).expect<ConnectionResult.ConfirmPublicHttp>()
    }

    @Test
    fun `private and VPN addresses are not asked about`() {
        for (ip in listOf("127.0.0.1", "192.168.1.5", "10.0.0.1", "100.64.0.1", "100.127.255.254", "fd00::1", "fe80::1")) {
            server.enqueue(folderPage())
            connect(connector(InetAddress.getByName(ip)), attempt(address)).expect<VerifiedServer>()
        }
    }

    @Test
    fun `a public address with HTTPS is not asked about`() {
        val certificate = HeldCertificate.Builder().build()
        httpsServer(certificate).use { https ->
            https.enqueue(folderPage())
            val attempt = attempt("https://localhost:${https.port}").copy(approvedCertificate = certificate.approved())
            connect(connector(publicIp), attempt).expect<VerifiedServer>()
        }
    }

    @Test
    fun `a name that does not resolve is unreachable, and not asked about`() {
        for (connector in listOf(
            connector(),
            ServerConnector(HttpClients()) { throw UnknownHostException(it) },
        )) {
            for (scheme in listOf("http://", "")) {
                assertEquals(
                    ServerError.UnknownHost("no-such-host.invalid"),
                    failureOf(connector, attempt("${scheme}no-such-host.invalid")),
                )
            }
        }
        assertEquals(
            ServerError.UnknownHost("no-such-host.invalid"),
            failureOf(ServerConnector(HttpClients()), attempt("https://no-such-host.invalid")),
        )
    }
}
