package me.azraftaohid.miniclient.ui.settings

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.MainActivity
import me.azraftaohid.miniclient.MiniClientApp
import me.azraftaohid.miniclient.core.Scheme
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.servers.ConnectionAttempt
import me.azraftaohid.miniclient.servers.ConnectionResult
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.servers.VerifiedServer
import me.azraftaohid.miniclient.storage.Settings
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Custom CA trust, certificate rotation, removal via UI, and Android user CA toggle on a real device. */
@RunWith(AndroidJUnit4::class)
class CertificatesTest {

    @get:Rule
    val compose = createComposeRule()

    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as MiniClientApp
    private lateinit var originalSettings: Settings

    @Before
    fun setUp() = runBlocking {
        originalSettings = app.graph.settings.settings.first()
        app.graph.settings.update { Settings() }
        clearCertificates()
    }

    @After
    fun tearDown() = runBlocking {
        clearCertificates()
        app.graph.settings.update { originalSettings }
    }

    private suspend fun clearCertificates() {
        val all = app.graph.trustedCertificates.certificates.first()
        all.forEach { app.graph.trustedCertificates.remove(it.id) }
    }

    private fun waitFor(matcher: SemanticsMatcher) = compose.waitUntil(TIMEOUT) {
        compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitUntilGone(matcher: SemanticsMatcher) = compose.waitUntil(TIMEOUT) {
        compose.onAllNodes(matcher).fetchSemanticsNodes().isEmpty()
    }

    private fun openTab(tag: String) {
        waitFor(hasTestTag(tag))
        compose.onNodeWithTag(tag).performClick()
        waitFor(hasTestTag(tag) and isSelected())
    }

    private fun openCertificatesScreen() {
        openTab("nav_settings")
        waitFor(hasTestTag("settings_list"))
        compose.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("open_certificates"))
        compose.onNodeWithTag("open_certificates").performClick()
        waitFor(hasTestTag("import_certificate"))
        waitUntilGone(hasTestTag("settings_list"))
    }

    private fun leafSignedBy(ca: HeldCertificate, host: String, commonName: String): HeldCertificate =
        HeldCertificate.Builder()
            .signedBy(ca)
            .commonName(commonName)
            .addSubjectAlternativeName("localhost")
            .addSubjectAlternativeName("127.0.0.1")
            .apply {
                if (host != "localhost" && host != "127.0.0.1") addSubjectAlternativeName(host)
            }
            .build()

    private fun sslFactoryFor(leaf: HeldCertificate): SSLSocketFactory =
        HandshakeCertificates.Builder().heldCertificate(leaf).build().sslSocketFactory()

    private fun folderResponse(closeConnection: Boolean): MockResponse = MockResponse.Builder()
        .setHeader("Content-Type", "text/html")
        .apply { if (closeConnection) setHeader("Connection", "close") }
        .body("<h1 class=\"title\"><bdi>TLS Test</bdi></h1><table><tr><th class=\"name\"></th></tr></table>")
        .build()

    @Test
    fun importedCaAllowsConnectionAndLeafRotationAndRemovalRevokesTrust() {
        val caName = "MiniClient Test Root CA"
        val customCa = HeldCertificate.Builder()
            .certificateAuthority(0)
            .commonName(caName)
            .build()
        val closeConnections = AtomicBoolean(true)
        val activeFactory = AtomicReference<SSLSocketFactory>()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = folderResponse(closeConnections.get())
        }
        server.useHttps(DelegatingSslSocketFactory(activeFactory))
        server.start()
        try {
            val leaf1 = leafSignedBy(customCa, server.hostName, "leaf-one.local")
            val leaf2 = leafSignedBy(customCa, server.hostName, "leaf-two.local")
            activeFactory.set(sslFactoryFor(leaf1))

            val address = ServerAddress(Scheme.HTTPS, server.hostName, server.port)
            val attempt = ConnectionAttempt(address)

            // Before importing the custom CA, the server certificate is untrusted.
            val beforeImport = runBlocking { app.graph.connector.connect(attempt) }
            assertTrue(
                "Expected ApproveCertificate(UntrustedCertificate), got $beforeImport",
                beforeImport is ConnectionResult.ApproveCertificate &&
                    beforeImport.problem is ServerError.UntrustedCertificate,
            )

            // Import the custom CA into TrustedCertificateStore.
            runBlocking {
                app.graph.trustedCertificates.add(customCa.certificate.encoded)
            }

            // Wait for AppGraph to propagate the new CA to HttpClients, then verify connection with leaf #1.
            var firstVerified: VerifiedServer? = null
            compose.waitUntil(TIMEOUT) {
                val result = runBlocking { app.graph.connector.connect(attempt) }
                if (result is VerifiedServer) {
                    firstVerified = result
                    true
                } else {
                    false
                }
            }
            assertNull(firstVerified!!.approvedCertificate)

            // Rotate the server certificate to leaf #2 on the same host/port and reconnect seamlessly.
            closeConnections.set(false)
            activeFactory.set(sslFactoryFor(leaf2))
            val savedProfile = ServerProfile(
                id = "ca-rotation-test",
                name = "TLS Test",
                address = address,
                createdAt = 1L,
            )
            val rotated = runBlocking { app.graph.connector.reconnect(savedProfile, "") }
            assertTrue(
                "Expected seamless reconnect with rotated leaf #2, got $rotated",
                rotated is VerifiedServer && rotated.approvedCertificate == null,
            )

            // Remove the custom CA through the CertificatesScreen UI.
            ActivityScenario.launch(MainActivity::class.java).use {
                openCertificatesScreen()
                compose.onNodeWithTag("nav_settings").assertIsSelected()
                waitFor(hasText(caName))

                compose.onNode(hasContentDescription("Remove $caName")).performClick()
                waitFor(hasTestTag("remove_certificate_dialog"))
                compose.onNode(
                    hasText("Remove") and hasAnyAncestor(hasTestTag("remove_certificate_dialog")),
                ).performClick()

                waitFor(hasTestTag("certificates_empty"))
                compose.waitUntil(TIMEOUT) {
                    runBlocking { app.graph.trustedCertificates.certificates.first().isEmpty() }
                }
            }

            // Next connection must immediately fail with UntrustedCertificate once trust invalidation completes.
            var afterRemoval: ConnectionResult? = null
            compose.waitUntil(TIMEOUT) {
                val result = runBlocking { app.graph.connector.reconnect(savedProfile, "") }
                afterRemoval = result
                result is ConnectionResult.ApproveCertificate &&
                    result.problem is ServerError.UntrustedCertificate
            }
            val approval = afterRemoval as ConnectionResult.ApproveCertificate
            assertTrue(approval.problem is ServerError.UntrustedCertificate)
        } finally {
            server.close()
        }
    }

    @Test
    fun trustAndroidUserCasTogglePersistsAndSurvivesNavigation() {
        ActivityScenario.launch(MainActivity::class.java).use {
            openTab("nav_settings")
            waitFor(hasTestTag("settings_list"))
            compose.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("trust_user_certs"))
            compose.onNodeWithTag("trust_user_certs").assertIsOn()
            assertTrue(runBlocking { app.graph.settings.settings.first().trustUserCertificates })

            // Toggle OFF and verify persistence.
            compose.onNodeWithTag("trust_user_certs").performClick()
            compose.waitUntil(TIMEOUT) {
                runBlocking { !app.graph.settings.settings.first().trustUserCertificates }
            }
            compose.onNodeWithTag("trust_user_certs").assertIsOff()

            // Navigate to Trusted certificates, pop back via Settings tab re-tap, and verify state survives.
            compose.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("open_certificates"))
            compose.onNodeWithTag("open_certificates").performClick()
            waitFor(hasTestTag("import_certificate"))
            waitUntilGone(hasTestTag("settings_list"))
            compose.onNodeWithTag("nav_settings").assertIsSelected()

            // Re-tapping Settings pops back to SettingsScreen.
            compose.onNodeWithTag("nav_settings").performClick()
            waitFor(hasTestTag("settings_list"))
            waitUntilGone(hasTestTag("import_certificate"))

            // Switch to another tab and back to Settings.
            openTab("nav_servers")
            openTab("nav_settings")
            waitFor(hasTestTag("settings_list"))
            compose.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("trust_user_certs"))
            compose.onNodeWithTag("trust_user_certs").assertIsOff()
            assertFalse(runBlocking { app.graph.settings.settings.first().trustUserCertificates })

            // Toggle back ON and verify persistence.
            compose.onNodeWithTag("trust_user_certs").performClick()
            compose.waitUntil(TIMEOUT) {
                runBlocking { app.graph.settings.settings.first().trustUserCertificates }
            }
            compose.onNodeWithTag("trust_user_certs").assertIsOn()
            assertEquals(true, runBlocking { app.graph.settings.settings.first().trustUserCertificates })
        }
    }

    private companion object {
        const val TIMEOUT = 15_000L
    }
}

private class DelegatingSslSocketFactory(
    private val delegate: AtomicReference<SSLSocketFactory>,
) : SSLSocketFactory() {
    override fun getDefaultCipherSuites(): Array<String> = delegate.get().defaultCipherSuites

    override fun getSupportedCipherSuites(): Array<String> = delegate.get().supportedCipherSuites

    override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket =
        delegate.get().createSocket(s, host, port, autoClose)

    override fun createSocket(host: String, port: Int): Socket =
        delegate.get().createSocket(host, port)

    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        delegate.get().createSocket(host, port, localHost, localPort)

    override fun createSocket(host: InetAddress, port: Int): Socket =
        delegate.get().createSocket(host, port)

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
        delegate.get().createSocket(address, port, localAddress, localPort)
}
