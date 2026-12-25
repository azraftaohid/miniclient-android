package me.azraftaohid.miniclient.ui.servers

import androidx.compose.foundation.text.input.TextFieldState
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import me.azraftaohid.miniclient.ServerRemover
import me.azraftaohid.miniclient.core.Scheme
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.editing.DraftStore
import me.azraftaohid.miniclient.files.RemoteFiles
import me.azraftaohid.miniclient.protocol.ApprovedCertificate
import me.azraftaohid.miniclient.protocol.HttpClients
import me.azraftaohid.miniclient.protocol.address
import me.azraftaohid.miniclient.protocol.approved
import me.azraftaohid.miniclient.protocol.file
import me.azraftaohid.miniclient.protocol.httpsServer
import me.azraftaohid.miniclient.protocol.redirect
import me.azraftaohid.miniclient.protocol.trusting
import me.azraftaohid.miniclient.servers.ConnectionResult
import me.azraftaohid.miniclient.servers.PasswordStore
import me.azraftaohid.miniclient.servers.PlainHttpServer
import me.azraftaohid.miniclient.servers.ServerBelongings
import me.azraftaohid.miniclient.servers.ServerConnector
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.servers.ServerSaver
import me.azraftaohid.miniclient.servers.ServerStore
import me.azraftaohid.miniclient.servers.folderHtml
import me.azraftaohid.miniclient.servers.folderPage
import me.azraftaohid.miniclient.servers.passwordNeeded
import me.azraftaohid.miniclient.servers.publicIp
import me.azraftaohid.miniclient.storage.JsonStore
import me.azraftaohid.miniclient.storage.SecretBox
import me.azraftaohid.miniclient.storage.SettingsStore
import me.azraftaohid.miniclient.storage.newKey
import me.azraftaohid.miniclient.storage.whileFull
import me.azraftaohid.miniclient.transfers.DownloadsInFolder
import me.azraftaohid.miniclient.transfers.SourcesInMemory
import me.azraftaohid.miniclient.transfers.TransferEngine
import me.azraftaohid.miniclient.transfers.TransferQueue
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Credentials
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Every outcome in `R-2`, as the Servers screen gets it, and managing the saved servers (`R-1`). */
@OptIn(ExperimentalCoroutinesApi::class)
class ServersViewModelTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val authority = HeldCertificate.Builder().certificateAuthority(0).build()
    private val certificate = HeldCertificate.Builder().commonName("nas").build()
    private val http = MockWebServer()
    private val https = httpsServer(certificate)

    private val scope = JsonStore.defaultScope()
    private val key = newKey()
    private var ip: InetAddress = InetAddress.getByName("192.168.1.5")

    private lateinit var servers: ServerStore
    private lateinit var passwords: PasswordStore
    private lateinit var viewModel: ServersViewModel

    @Before
    fun start() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        http.start()
        servers = ServerStore(folder.root, folder.root, scope)
        passwords = PasswordStore(folder.root, SecretBox { key }, scope)
        val clients = HttpClients(trusting(authority))
        val settings = SettingsStore(folder.root, folder.root, scope)
        val transfers = TransferEngine(
            TransferQueue(folder.root, scope), RemoteFiles(servers, passwords, clients),
            DownloadsInFolder(folder.root.resolve("downloads")), SourcesInMemory(), scope,
        )
        val remover = ServerRemover(
            servers, passwords, settings, clients, DraftStore(folder.root), transfers, folder.root.resolve("preview"),
            folder.root.resolve("damaged"),
        )
        viewModel = ServersViewModel(
            servers, passwords, ServerConnector(clients) { listOf(ip) },
            ServerSaver(servers, passwords, remover::forgetClient), { ServerBelongings(drafts = 1, transfers = 2) }, remover::remove,
        )
    }

    @After
    fun stop() {
        viewModel.cancelConnection()
        http.close()
        https.close()
        Dispatchers.resetMain()
    }

    private val MockWebServer.url get() = address().url

    private fun await(condition: (ServersState) -> Boolean): ServersState = runBlocking {
        withTimeout(10_000) { viewModel.state.first(condition) }
    }

    private fun awaitQuestion() = requireNotNull(await { it.question != null }.question)
    private fun awaitFailure() = requireNotNull(await { it.failure != null }.failure).error

    /** Waits until a server is connected, and returns it as it was saved. */
    private fun awaitConnected(): ServerProfile {
        val id = requireNotNull(await { it.connectedId != null }.connectedId)
        viewModel.onServerOpened()
        return saved(id)
    }

    private fun saved(id: String) = runBlocking { requireNotNull(servers.find(id)) }
    private fun allSaved() = runBlocking { servers.servers.first() }
    private fun passwordOf(id: String) = runBlocking { passwords.find(id) }

    private fun submit(
        address: String,
        name: String = "",
        user: String = "",
        password: String = "",
    ) {
        if (viewModel.state.value.form == null) viewModel.addServer()
        viewModel.changeForm {
            it.copy(address = address, name = name, user = user, password = TextFieldState(password))
        }
        viewModel.submitForm()
    }

    private fun save(
        server: MockWebServer = http,
        id: String = "a",
        user: String = "",
        password: String = "",
        approved: ApprovedCertificate? = null,
    ) = runBlocking {
        servers.save(ServerProfile(id, "NAS", server.address(), user, approved, createdAt = 1))
        if (password.isNotEmpty()) passwords.save(id, password)
        await { state -> state.servers.orEmpty().any { it.id == id } }
    }

    private fun edit(id: String = "a") {
        viewModel.editServer(id)
        await { it.form?.serverId == id }
    }

    private fun MockWebServer.takePasswords(): List<String?> =
        List(requestCount) { takeRequest().headers["Authorization"] }

    // Outcomes

    @Test
    fun `a folder, a single file and a website are saved and opened`() {
        val website = MockResponse.Builder().setHeader("Content-Type", "text/html")
            .setHeader("Content-Disposition", "inline; filename=\"index.html\"").body("<h1>Hi</h1>").build()
        for (answer in listOf(folderPage(), file("x"), website)) {
            http.enqueue(answer)
            submit(http.url, name = " Home ")
            val server = awaitConnected()
            assertEquals("Home", server.name)
            assertEquals(http.address(), server.address)
            assertNotNull(server.lastConnectedAt)
            assertNull(await { it.form == null }.connecting)
        }
        assertEquals(3, allSaved().size)
    }

    @Test
    fun `a server without a name is called by its address`() {
        http.enqueue(folderPage())
        submit(http.url)
        assertEquals("${http.hostName}:${http.port}", awaitConnected().name)
    }

    @Test
    fun `without a scheme, plain HTTP is found`() {
        PlainHttpServer(folderHtml()).use { server ->
            submit(server.typedAddress)
            assertEquals(Scheme.HTTP, awaitConnected().address.scheme)
        }
    }

    @Test
    fun `text that is not an address is refused until it changes`() {
        submit("ftp://nas")
        assertTrue(await { it.form?.isAddressInvalid == true }.connecting == null)
        viewModel.changeForm { it.copy(name = "x") }
        assertTrue(await { it.form?.name == "x" }.form!!.isAddressInvalid)
        viewModel.changeForm { it.copy(address = "nas") }
        assertFalse(await { it.form?.address == "nas" }.form!!.isAddressInvalid)
    }

    @Test
    fun `every failure is shown, and changes no saved server`() {
        save()
        val before = allSaved()
        fun check(expected: ServerError, address: String = http.url, answer: MockResponse? = null) {
            answer?.let(http::enqueue)
            submit(address, name = "New")
            assertEquals(expected, awaitFailure())
            val state = await { it.connecting == null }
            assertEquals("New", state.form?.name)
            assertNull(state.connectedId)
            assertEquals(before, allSaved())
            viewModel.closeForm()
        }

        val closedPort = ServerSocket(0).use { it.localPort }
        check(ServerError.Unreachable("127.0.0.1"), "http://127.0.0.1:$closedPort")
        check(ServerError.UnknownHost("no-such-host.invalid"), "https://no-such-host.invalid")
        PlainHttpServer(folderHtml()).use { check(ServerError.SecureConnectionFailed, "https://${it.typedAddress}") }
        check(ServerError.RedirectsElsewhere("http://other.example/x"), answer = redirect("http://other.example/x"))
        check(ServerError.NotFound, answer = MockResponse(code = 404))
        check(ServerError.Http(503, null), answer = MockResponse(code = 503))
        val page = MockResponse.Builder().setHeader("Content-Type", "text/html").body("<h1>Router</h1>").build()
        check(ServerError.NotMiniserve, answer = page)
    }

    @Test
    fun `a name that does not resolve is reported for HTTP too`() {
        val connector = ServerConnector(HttpClients(trusting(authority))) { emptyList() }
        viewModel = ServersViewModel(servers, passwords, connector, ServerSaver(servers, passwords) {}, { ServerBelongings(0, 0) }, {})
        submit("http://nas.invalid")
        assertEquals(ServerError.UnknownHost("nas.invalid"), awaitFailure())
    }

    @Test
    fun `HTTPS to HTTP is refused`() {
        https.enqueue(redirect(http.url))
        submit(https.url)
        assertTrue(awaitQuestion() is ConnectionResult.ApproveCertificate)
        viewModel.accept()
        assertEquals(ServerError.RedirectsToHttp, awaitFailure())
        assertEquals(0, http.requestCount)
        assertEquals(emptyList<ServerProfile>(), allSaved())
    }

    // Certificates

    @Test
    fun `an unknown certificate is saved after approval, and not asked about again`() {
        submit(https.url, user = "me", password = "secret")
        val question = awaitQuestion() as ConnectionResult.ApproveCertificate
        assertEquals(ServerError.UntrustedCertificate(certificate.approved().details), question.problem)
        assertEquals(0, https.requestCount)
        assertEquals(emptyList<ServerProfile>(), allSaved())

        https.enqueue(passwordNeeded)
        https.enqueue(folderPage())
        viewModel.accept()
        val server = awaitConnected()
        assertEquals(certificate.approved(), server.approvedCertificate)
        assertEquals("secret", passwordOf(server.id))

        https.enqueue(folderPage())
        viewModel.openServer(server.id)
        awaitConnected()
        val basic = Credentials.basic("me", "secret")
        assertEquals(listOf(null, basic, basic), https.takePasswords())
    }

    @Test
    fun `a changed certificate replaces the old one only after approval`() {
        val old = HeldCertificate.Builder().commonName("nas").build().approved()
        save(https, approved = old)
        viewModel.openServer("a")
        val question = awaitQuestion() as ConnectionResult.ApproveCertificate
        assertTrue(question.problem is ServerError.ChangedCertificate)

        viewModel.cancelConnection()
        assertNull(await { it.question == null }.connecting)
        assertEquals(old, saved("a").approvedCertificate)

        viewModel.openServer("a")
        awaitQuestion()
        https.enqueue(folderPage())
        viewModel.accept()
        assertEquals(certificate.approved(), awaitConnected().approvedCertificate)
        assertEquals("NAS", saved("a").name)
    }

    @Test
    fun `a trusted certificate for another host name is asked about`() {
        val wrong = HeldCertificate.Builder().signedBy(authority).addSubjectAlternativeName("nas.example.org").build()
        httpsServer(wrong).use { server ->
            submit(server.url)
            val question = awaitQuestion() as ConnectionResult.ApproveCertificate
            assertTrue(question.problem is ServerError.WrongHostCertificate)
            server.enqueue(folderPage())
            viewModel.accept()
            assertEquals(wrong.approved(), awaitConnected().approvedCertificate)
        }
    }

    @Test
    fun `an approval does not move to another host`() {
        save(https, approved = certificate.approved())
        val otherName = if (https.hostName == "localhost") "127.0.0.1" else "localhost"
        edit()
        submit("https://$otherName:${https.port}")
        val question = awaitQuestion() as ConnectionResult.ApproveCertificate
        assertTrue(question.problem is ServerError.UntrustedCertificate)
    }

    // Passwords

    @Test
    fun `a missing password is asked for, and the form shows it too`() {
        http.enqueue(passwordNeeded)
        submit(http.url)
        assertFalse((awaitQuestion() as ConnectionResult.EnterPassword).wasRefused)
        assertTrue(await { it.question != null }.form!!.showsCredentials)

        http.enqueue(passwordNeeded)
        http.enqueue(passwordNeeded)
        viewModel.enterPassword("me", "wrong")
        val refused = await { (it.question as? ConnectionResult.EnterPassword)?.wasRefused == true }
        assertEquals("me" to "wrong", refused.form!!.let { it.user to it.password.text.toString() })

        http.enqueue(passwordNeeded)
        http.enqueue(folderPage())
        viewModel.enterPassword("me", "secret")
        val server = awaitConnected()
        assertEquals("me" to "secret", server.user to passwordOf(server.id))
    }

    @Test
    fun `a saved server with a new password asks and remembers it`() {
        save(user = "me", password = "old")
        http.enqueue(passwordNeeded)
        viewModel.openServer("a")
        assertTrue((awaitQuestion() as ConnectionResult.EnterPassword).wasRefused)
        assertEquals("old", passwordOf("a"))
        http.enqueue(folderPage())
        viewModel.enterPassword("me", "new")
        awaitConnected()
        assertEquals("new", passwordOf("a"))
    }

    @Test
    fun `a password that was not in the backup is missing and not wrong`() {
        save(user = "me")
        http.enqueue(passwordNeeded)
        viewModel.openServer("a")
        val question = awaitQuestion() as ConnectionResult.EnterPassword
        assertFalse(question.wasRefused)
        assertEquals("me", question.attempt.user)
    }

    @Test
    fun `credentials in the address move to their fields`() {
        http.enqueue(MockResponse(code = 404))
        submit("http://me:secret@${http.hostName}:${http.port}")
        awaitFailure()
        val form = await { it.connecting == null }.form!!
        assertEquals("http://${http.hostName}:${http.port}", form.address)
        assertEquals("me" to "secret", form.user to form.password.text.toString())
        assertTrue(form.showsCredentials)
    }

    @Test
    fun `nothing that is printed contains the password`() {
        http.enqueue(passwordNeeded)
        http.enqueue(passwordNeeded)
        submit(http.url, user = "me", password = "secret")
        assertFalse("secret" in await { it.question != null }.toString())
    }

    // Public addresses without HTTPS (`INV-6`)

    private val MockWebServer.publicUrl get() = "http://localhost:$port/"

    @Test
    fun `a public address without HTTPS is asked about when it is added, and not when it is opened`() {
        ip = publicIp
        submit(http.publicUrl, user = "me", password = "old")
        assertTrue(awaitQuestion() is ConnectionResult.ConfirmPublicHttp)
        assertEquals(0, http.requestCount)
        assertEquals(emptyList<ServerProfile>(), allSaved())

        http.enqueue(folderPage())
        viewModel.accept()
        val server = awaitConnected()

        http.enqueue(folderPage())
        viewModel.openServer(server.id)
        awaitConnected()

        // Not after a wrong password either.
        http.enqueue(passwordNeeded)
        viewModel.openServer(server.id)
        assertTrue(awaitQuestion() is ConnectionResult.EnterPassword)
        http.enqueue(folderPage())
        viewModel.enterPassword("me", "new")
        awaitConnected()

        // Nor when only the name or the password changes.
        edit(server.id)
        viewModel.changeForm { it.copy(name = "New") }
        viewModel.submitForm()
        assertEquals("New", await { it.form == null }.servers?.single()?.name)
        edit(server.id)
        http.enqueue(folderPage())
        viewModel.changeForm { it.copy(password = TextFieldState("other")) }
        viewModel.submitForm()
        awaitConnected()
        assertEquals("other", passwordOf(server.id))
    }

    @Test
    fun `changing to a public address without HTTPS is asked about`() {
        save(https, approved = certificate.approved())
        ip = publicIp
        edit()
        submit(http.publicUrl)
        assertTrue(awaitQuestion() is ConnectionResult.ConfirmPublicHttp)
        viewModel.cancelConnection()
        assertEquals(https.address(), saved("a").address)
    }

    // Moving to HTTPS

    @Test
    fun `a saved server that now uses HTTPS is updated after asking`() {
        save(user = "me", password = "secret", approved = certificate.approved())
        http.enqueue(redirect(https.url))
        viewModel.openServer("a")
        assertEquals(ServerError.NowUsesHttps(https.address()), awaitFailure())
        assertEquals(0, https.requestCount)
        assertEquals(http.address(), saved("a").address)

        https.enqueue(passwordNeeded)
        https.enqueue(folderPage())
        viewModel.updateToHttps()
        assertEquals(https.address(), awaitConnected().address)
        assertEquals("NAS", saved("a").name)
        assertEquals(listOf(null, Credentials.basic("me", "secret")), https.takePasswords())
    }

    // Managing servers

    @Test
    fun `two servers can have the same address`() {
        for (user in listOf("a", "b")) {
            http.enqueue(folderPage())
            submit(http.url, name = user, user = user, password = "secret-$user")
            awaitConnected()
        }
        val (first, second) = allSaved()
        assertEquals(first.address, second.address)
        assertEquals("secret-a" to "secret-b", passwordOf(first.id) to passwordOf(second.id))

        // Editing one leaves the other alone.
        edit(first.id)
        http.enqueue(folderPage())
        viewModel.changeForm { it.copy(password = TextFieldState("")) }
        viewModel.submitForm()
        awaitConnected()
        assertEquals(2, allSaved().size)
        assertEquals(null to "secret-b", passwordOf(first.id) to passwordOf(second.id))
    }

    @Test
    fun `the form shows the password section only if there is something in it`() {
        save(id = "plain")
        save(id = "user", user = "me", password = "secret")
        save(id = "password", password = "secret")
        fun form(id: String) = edit(id).let { viewModel.state.value.form!! }
        assertFalse(form("plain").showsCredentials)
        assertTrue(form("password").showsCredentials)
        val form = form("user")
        assertTrue(form.showsCredentials)
        assertEquals("secret", form.password.text.toString())
        assertEquals(http.url, form.address)
    }

    @Test
    fun `changing only the name sends nothing`() {
        save(user = "me", password = "secret")
        edit()
        viewModel.changeForm { it.copy(name = "Attic") }
        viewModel.submitForm()
        assertEquals("Attic", await { it.form == null }.servers?.single()?.name)
        assertEquals(0, http.requestCount)
        assertEquals("secret", passwordOf("a"))
        assertNull(viewModel.state.value.connectedId)
    }

    @Test
    fun `deleting asks first and says what goes with it`() {
        save()
        viewModel.askToDelete("a")
        val (server, belongings) = await { it.deleting != null }.deleting!!
        assertEquals("NAS", server.name)
        assertEquals("This also deletes 1 draft and 2 transfers.", belongings.describe())
        viewModel.keepServer()
        await { it.deleting == null }
        assertEquals(1, allSaved().size)

        viewModel.askToDelete("a")
        await { it.deleting != null }
        viewModel.deleteServer()
        assertNull(await { it.servers?.isEmpty() == true }.deleting)
    }

    @Test
    fun `deleting the server in the form closes the form, and the next one is new`() {
        save(user = "me", password = "secret")
        edit()
        viewModel.askToDelete("a")
        await { it.deleting != null }
        viewModel.deleteServer()
        assertNull(await { it.servers?.isEmpty() == true }.form)

        http.enqueue(folderPage())
        submit(http.url)
        val server = awaitConnected()
        assertFalse(server.id == "a")
        assertEquals(listOf(server), allSaved())
    }

    @Test
    fun `deleting another server leaves the form alone`() {
        save(id = "a")
        save(id = "b")
        edit("a")
        viewModel.askToDelete("b")
        await { it.deleting != null }
        viewModel.deleteServer()
        assertEquals("a", await { it.servers?.size == 1 }.form?.serverId)
    }

    @Test
    fun `a server that is deleted while it connects does not come back`() {
        save()
        http.enqueue(folderPage().newBuilder().headersDelay(500, TimeUnit.MILLISECONDS).build())
        viewModel.openServer("a")
        await { it.connecting?.serverId == "a" }
        viewModel.askToDelete("a")
        await { it.deleting != null }
        viewModel.deleteServer()
        assertNull(await { it.servers?.isEmpty() == true }.connecting)
        Thread.sleep(800)
        assertEquals(emptyList<ServerProfile>(), allSaved())
        assertNull(viewModel.state.value.connectedId)
    }

    // A full phone

    private val serverFile get() = folder.root.resolve(ServerStore.PATH)
    private val passwordFile get() = folder.root.resolve(PasswordStore.PATH)

    @Test
    fun `a new server that cannot be stored stays in the form, and is added only once`() {
        repeat(3) { http.enqueue(folderPage()) }
        for (file in listOf(passwordFile, serverFile)) {
            file.whileFull {
                submit(http.url, user = "me", password = "secret")
                assertEquals(ServerError.CannotStore, awaitFailure())
            }
            assertEquals(emptyList<ServerProfile>(), allSaved())
            assertFalse("${file.name}: ${passwordFile.readTextOrEmpty()}", ":" in passwordFile.readTextOrEmpty())
            assertEquals(http.url, viewModel.state.value.form?.address)
        }
        viewModel.submitForm()
        val server = awaitConnected()
        assertEquals(listOf(server), allSaved())
        assertEquals("secret", passwordOf(server.id))
    }

    private fun File.readTextOrEmpty() = if (exists()) readText() else ""

    @Test
    fun `a saved server that cannot be changed or deleted says so`() {
        save(user = "me", password = "secret")
        val before = allSaved()
        edit()
        viewModel.changeForm { it.copy(name = "New") }
        serverFile.whileFull {
            viewModel.submitForm()
            assertEquals(ServerError.CannotStore, awaitFailure())
            viewModel.closeForm()

            viewModel.askToDelete("a")
            await { it.deleting != null }
            viewModel.deleteServer()
            val failure = requireNotNull(await { it.failure != null }.failure)
            assertEquals(ConnectionSource("a", newName = null) to ServerError.CannotStore, failure.source to failure.error)
        }
        assertEquals(before, allSaved())
        viewModel.askToDelete("a")
        await { it.deleting != null }
        viewModel.deleteServer()
        await { it.servers?.isEmpty() == true }
    }

    @Test
    fun `a stopped connection has no effect`() {
        http.enqueue(folderPage().newBuilder().headersDelay(500, TimeUnit.MILLISECONDS).build())
        submit(http.url, name = "Home")
        await { it.connecting != null }
        viewModel.cancelConnection()
        Thread.sleep(800)
        val state = await { it.connecting == null }
        assertEquals("Home", state.form?.name)
        assertNull(state.connectedId)
        assertEquals(emptyList<ServerProfile>(), allSaved())
    }
}
