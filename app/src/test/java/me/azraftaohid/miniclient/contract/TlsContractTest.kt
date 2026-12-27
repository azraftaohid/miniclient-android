package me.azraftaohid.miniclient.contract

import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.Scheme
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.protocol.ChangeResult
import me.azraftaohid.miniclient.protocol.HttpClients
import me.azraftaohid.miniclient.protocol.MiniserveApi
import me.azraftaohid.miniclient.protocol.UploadFile
import me.azraftaohid.miniclient.protocol.approved
import me.azraftaohid.miniclient.protocol.serverErrorOf
import me.azraftaohid.miniclient.protocol.trusting
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Certificates presented by miniserve itself (`INV-4`, `--tls-cert`). */
@RunWith(Parameterized::class)
class TlsContractTest(private val version: MiniserveVersion) {

    @get:Rule
    val folder = TemporaryFolder()

    @get:Rule
    val keys = TemporaryFolder()

    private val authority = HeldCertificate.Builder().certificateAuthority(0).build()
    private val certificate = serverCertificate().commonName("nas").build()

    @Before
    fun writeFile() {
        folder.root.write("a.txt")
    }

    private fun start(certificate: HeldCertificate, vararg options: String) =
        MiniserveProcess.start(version, folder.root, *certificate.writeTo(keys.root), *options)

    private fun api(server: MiniserveProcess, approved: HeldCertificate? = null) =
        MiniserveApi(HttpClients(trusting(authority)), server.access().copy(approvedCertificate = approved?.approved()))

    @Test
    fun `a self-signed certificate works once it is approved`() {
        start(certificate, "-u").use { server ->
            assertEquals(
                ServerError.UntrustedCertificate(certificate.approved().details),
                serverErrorOf { api(server).openAddress() },
            )
            runBlocking {
                val api = api(server, certificate)
                assertEquals(listOf("a.txt"), api.openAddress().asFolder().entries.map { it.name })
                assertEquals("hello\n", api.readFile(pathOf("a.txt"), 100).bytes.decodeToString())
                val file = UploadFile.of("b.txt", "new".toByteArray())
                assertEquals(ChangeResult.CONFIRMED, api.upload(RemotePath.ROOT, file))
            }
        }
    }

    @Test
    fun `a new certificate is not covered by the old approval`() {
        val rotated = serverCertificate().commonName("nas").build()
        start(rotated).use { server ->
            assertEquals(
                ServerError.ChangedCertificate(rotated.approved().details),
                serverErrorOf { api(server, certificate).openAddress() },
            )
        }
    }

    @Test
    fun `a trusted certificate is checked against the host name`() {
        val wrong = serverCertificate().signedBy(authority).addSubjectAlternativeName("nas.example.org").build()
        start(wrong).use { server ->
            assertEquals(
                ServerError.WrongHostCertificate("127.0.0.1", wrong.approved().details),
                serverErrorOf { api(server).openAddress() },
            )
            runBlocking { api(server, wrong).openAddress().asFolder() }
        }
        val right = serverCertificate().signedBy(authority).addSubjectAlternativeName("127.0.0.1").build()
        start(right).use { server -> runBlocking { api(server).openAddress().asFolder() } }
    }

    @Test
    fun `rotating a server certificate under the same custom CA succeeds`() {
        val customCa = serverCertificate().certificateAuthority(0).commonName("Homelab CA").build()
        val leaf1 = serverCertificate().signedBy(customCa).commonName("nas")
            .addSubjectAlternativeName("127.0.0.1").build()
        val leaf2 = serverCertificate().signedBy(customCa).commonName("nas")
            .addSubjectAlternativeName("127.0.0.1").build()

        val clients = HttpClients()
        clients.updateAdditionalAuthorities(listOf(customCa.certificate))

        start(leaf1).use { server ->
            runBlocking {
                val api = MiniserveApi(clients, server.access())
                assertEquals(listOf("a.txt"), api.openAddress().asFolder().entries.map { it.name })
                assertEquals("hello\n", api.readFile(pathOf("a.txt"), 100).bytes.decodeToString())
                assertFalse(api.usedApprovedCertificate)
            }
        }

        // Rotate to a brand new leaf cert signed by the same custom CA, even with a stale pin from leaf1.
        start(leaf2).use { server ->
            runBlocking {
                val api = MiniserveApi(clients, server.access().copy(approvedCertificate = leaf1.approved()))
                assertEquals(listOf("a.txt"), api.openAddress().asFolder().entries.map { it.name })
                assertEquals("hello\n", api.readFile(pathOf("a.txt"), 100).bytes.decodeToString())
                assertFalse(api.usedApprovedCertificate)
            }
            // Removing the custom CA immediately rejects the rotated certificate.
            clients.updateAdditionalAuthorities(emptyList())
            assertEquals(
                ServerError.UntrustedCertificate(leaf2.approved().details),
                serverErrorOf { MiniserveApi(clients, server.access()).openAddress() },
            )
        }
    }

    @Test
    fun `a server without HTTPS presents no certificate`() {
        MiniserveProcess.start(version, folder.root).use { server ->
            val plain = server.access()
            val https = plain.copy(address = plain.address.copy(scheme = Scheme.HTTPS))
            val api = MiniserveApi(HttpClients(), https)
            assertEquals(ServerError.SecureConnectionFailed, serverErrorOf { api.openAddress() })
            assertFalse(api.hasSeenCertificate)
        }
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun versions() = MiniserveVersion.entries
    }
}
