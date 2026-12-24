package me.azraftaohid.miniclient.ui.browse

import androidx.lifecycle.viewModelScope
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.RemoteRef
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.SortDirection
import me.azraftaohid.miniclient.core.SortField
import me.azraftaohid.miniclient.core.Sorting
import me.azraftaohid.miniclient.files.RemoteFiles
import me.azraftaohid.miniclient.files.RemotePage
import me.azraftaohid.miniclient.protocol.ApprovedCertificate
import me.azraftaohid.miniclient.protocol.HttpClients
import me.azraftaohid.miniclient.protocol.address
import me.azraftaohid.miniclient.protocol.approved
import me.azraftaohid.miniclient.protocol.httpsServer
import me.azraftaohid.miniclient.protocol.redirect
import me.azraftaohid.miniclient.protocol.trusting
import me.azraftaohid.miniclient.servers.ConnectionResult
import me.azraftaohid.miniclient.servers.PasswordStore
import me.azraftaohid.miniclient.servers.ServerConnector
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.servers.ServerSaver
import me.azraftaohid.miniclient.servers.ServerStore
import me.azraftaohid.miniclient.servers.accessTo
import me.azraftaohid.miniclient.servers.passwordNeeded
import me.azraftaohid.miniclient.storage.JsonStore
import me.azraftaohid.miniclient.storage.SecretBox
import me.azraftaohid.miniclient.storage.SettingsStore
import me.azraftaohid.miniclient.storage.newKey
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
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

@OptIn(ExperimentalCoroutinesApi::class)
class BrowseViewModelTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val authority = HeldCertificate.Builder().certificateAuthority(0).build()
    private val certificate = HeldCertificate.Builder().commonName("nas").build()
    private val http = MockWebServer()
    private val https = httpsServer(certificate)

    private val scope = JsonStore.defaultScope()
    private val key = newKey()
    private val clients = HttpClients(trusting(authority))
    private val opened = mutableListOf<BrowseViewModel>()

    private lateinit var servers: ServerStore
    private lateinit var passwords: PasswordStore
    private lateinit var settings: SettingsStore
    private lateinit var files: RemoteFiles

    @Before
    fun start() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        http.start()
        servers = ServerStore(folder.root, folder.root, scope)
        passwords = PasswordStore(folder.root, SecretBox { key }, scope)
        settings = SettingsStore(folder.root, folder.root, scope)
        files = RemoteFiles(servers, passwords, clients)
    }

    @After
    fun stop() {
        opened.forEach { it.viewModelScope.cancel() }
        http.close()
        https.close()
        Dispatchers.resetMain()
    }

    private fun save(
        server: MockWebServer = http,
        path: String = "",
        user: String = "",
        password: String = "",
        approved: ApprovedCertificate? = null,
    ) = runBlocking {
        servers.save(ServerProfile("a", "NAS", server.address(path), user, approved, createdAt = 1))
        if (password.isNotEmpty()) passwords.save("a", password)
    }

    private fun open(path: RemotePath? = null, serverId: String? = "a") = BrowseViewModel(
        serverId, path, files, servers, passwords, settings,
        ServerConnector(clients) { listOf(InetAddress.getByName("192.168.1.5")) },
        ServerSaver(servers, passwords) { clients.evict(passwords.accessTo(it)) },
    ).also(opened::add)

    private fun BrowseViewModel.await(condition: (BrowseState) -> Boolean): BrowseState = runBlocking {
        withTimeout(10_000) { state.first(condition) }
    }

    private fun BrowseViewModel.awaitLoaded() = await { it.page != null && !it.isLoading }
    private fun BrowseViewModel.awaitFailure() = await { it.failure != null && !it.isLoading }
    private fun BrowseState.names() = visibleEntries().map { it.name }

    private fun MockWebServer.next(): RecordedRequest = requireNotNull(takeRequest(10, TimeUnit.SECONDS))

    /** Answers every request with [answer], depending on the path. */
    private fun MockWebServer.serve(answer: (RecordedRequest) -> MockResponse) {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = answer(request)
        }
    }

    private val rootPage = page("b.txt", "Sub/", "a.md")

    // Opening

    @Test
    fun `a folder opens at the saved address and its place below the root is found`() {
        save(path = "/pre/docs")
        http.enqueue(page("x", root = "/pre/"))
        val viewModel = open()
        val state = viewModel.awaitLoaded()
        assertEquals(RemotePath(listOf("docs")), state.path)
        assertEquals(state.path, state.startPath)
        assertEquals("/pre/docs/", http.next().url.encodedPath)

        http.enqueue(page("y", root = "/pre/"))
        assertEquals(listOf("y"), open(RemotePath(listOf("other"))).awaitLoaded().names())
        assertEquals("/pre/other/", http.next().url.encodedPath)
        assertNotNull(runBlocking { servers.find("a") }?.lastConnectedAt)
    }

    @Test
    fun `after a restart a deeper folder finds the root by itself`() {
        save(path = "/pre")
        http.serve { page(it.url.encodedPath.trim('/'), root = "/pre/".takeIf { _ -> it.url.encodedPath != "/pre/" }) }
        val state = open(RemotePath(listOf("docs"))).awaitLoaded()
        assertEquals("/pre/", http.next().url.encodedPath)
        assertEquals("/pre/docs/", http.next().url.encodedPath)
        assertEquals(RemotePath.ROOT, state.startPath)
    }

    @Test
    fun `a single file has its real name and a website its address`() {
        save()
        http.enqueue(
            MockResponse.Builder().setHeader("Content-Type", "application/pdf")
                .setHeader("Content-Disposition", "inline; filename=\"report.pdf\"").body("12345").build(),
        )
        val viewModel = open()
        assertEquals(RemotePage.SingleFile("report.pdf", "application/pdf", 5), viewModel.awaitLoaded().page)

        http.enqueue(
            MockResponse.Builder().setHeader("Content-Type", "text/html")
                .setHeader("Content-Disposition", "inline; filename=\"index.html\"").body("<h1>Hi</h1>").build(),
        )
        viewModel.refresh()
        assertEquals(RemotePage.Website(http.address().url), viewModel.await { it.page is RemotePage.Website }.page)
    }

    @Test
    fun `an address of a file opens although it is not a folder`() {
        save(path = "/docs/a.txt")
        http.serve { if (it.url.encodedPath.endsWith("/")) MockResponse(code = 404) else fileAnswer }
        assertEquals("a.txt", (open().awaitLoaded().page as RemotePage.SingleFile).name)
    }

    @Test
    fun `without a server nothing is open, also after it is deleted`() {
        assertTrue(open(serverId = null).state.value.isClosed)
        assertTrue(open(serverId = "gone").await { it.isClosed }.isClosed)
        save()
        http.enqueue(rootPage)
        val viewModel = open()
        viewModel.awaitLoaded()
        runBlocking { servers.delete("a") }
        assertNull(viewModel.await { it.isClosed }.page)
    }

    // Sorting and filtering

    @Test
    fun `sorting is asked from the server in the order that the label says`() {
        save()
        http.serve { rootPage }
        val viewModel = open()
        viewModel.awaitLoaded()
        assertEquals("sort=name&order=desc", http.next().url.query)

        viewModel.setSorting { it.copy(direction = SortDirection.DESC) }
        assertEquals("sort=name&order=asc", http.next().url.query)
        viewModel.setSorting { it.copy(field = SortField.SIZE) }
        assertEquals("sort=size&order=desc", http.next().url.query)
        viewModel.setSorting { it.copy(direction = SortDirection.ASC) }
        assertEquals("sort=size&order=asc", http.next().url.query)
        viewModel.setSorting { it.copy(field = SortField.DATE) }
        assertEquals("sort=date&order=asc", http.next().url.query)
        assertEquals(Sorting(SortField.DATE), runBlocking { settings.settings.first() }.sorting)
    }

    @Test
    fun `folders first is saved and needs no request`() {
        save()
        http.serve { rootPage }
        val viewModel = open()
        assertEquals(listOf("Sub", "b.txt", "a.md"), viewModel.awaitLoaded().names())
        viewModel.setSorting { it.copy(foldersFirst = false) }
        assertEquals(listOf("b.txt", "Sub", "a.md"), viewModel.await { it.sorting?.foldersFirst == false }.names())
        assertFalse(runBlocking { settings.settings.first() }.sorting.foldersFirst)

        // The settings screen can change it too.
        runBlocking { settings.update { it.copy(sorting = Sorting()) } }
        assertEquals("Sub", viewModel.await { it.sorting?.foldersFirst == true }.names().first())
        assertEquals(1, http.requestCount)
    }

    @Test
    fun `an empty filter always shows everything, and no filter needs a request`() {
        save()
        http.serve { rootPage }
        val viewModel = open()
        val all = viewModel.awaitLoaded().names()
        fun shown() = viewModel.state.value.names()

        viewModel.toggleFilter()
        assertEquals(all, shown())
        viewModel.setFilter("S")
        assertEquals(listOf("Sub"), shown())
        viewModel.setFilter("SUBx")
        assertEquals(emptyList<String>(), shown())
        // Backspace, one letter at a time.
        for (text in listOf("SUB", "SU", "S")) {
            viewModel.setFilter(text)
            assertEquals(listOf("Sub"), shown())
        }
        viewModel.setFilter("")
        assertEquals(all, shown())
        viewModel.setFilter("a.md")
        assertEquals(listOf("a.md"), shown())
        viewModel.toggleFilter()
        assertEquals(all, shown())
        assertEquals(1, http.requestCount)
    }

    // Loading

    @Test
    fun `an older load neither ends the newer one nor replaces its result`() {
        save()
        http.enqueue(page("first"))
        val viewModel = open()
        viewModel.awaitLoaded()

        http.enqueue(page("old").newBuilder().headersDelay(1, TimeUnit.SECONDS).build())
        http.enqueue(page("new").newBuilder().headersDelay(2, TimeUnit.SECONDS).build())
        repeat(2) {
            http.next()
            viewModel.refresh()
        }
        http.next()
        // By now the first answer would have arrived.
        Thread.sleep(1_300)
        assertTrue(viewModel.state.value.isLoading)
        assertTrue(viewModel.state.value.isRefreshing)
        assertEquals(listOf("first"), viewModel.state.value.names())
        assertEquals(listOf("new"), viewModel.await { !it.isLoading }.names())
    }

    @Test
    fun `a failed refresh keeps the list, and trying again removes the error`() {
        save()
        http.enqueue(rootPage)
        val viewModel = open()
        viewModel.awaitLoaded()
        http.enqueue(MockResponse(code = 404))
        viewModel.refresh()
        val failed = viewModel.awaitFailure()
        assertEquals(ServerError.NotFound, failed.failure?.error)
        assertEquals(3, failed.names().size)
        assertFalse(failed.isRefreshing)
        http.enqueue(rootPage)
        viewModel.refresh()
        viewModel.await { !it.isLoading && it.failure == null }
    }

    @Test
    fun `only the views of a changed folder load again`() {
        save()
        http.serve { if (it.url.encodedPath == "/") rootPage else page("x", root = "/") }
        val root = open()
        root.awaitLoaded()
        val sub = open(RemotePath(listOf("Sub")))
        sub.awaitLoaded()
        repeat(2) { http.next() }

        runBlocking {
            files.announceChange(RemoteRef("other", RemotePath.ROOT))
            files.announceChange(RemoteRef("a", RemotePath(listOf("Sub", "deep"))))
            files.announceChange(RemoteRef("a", RemotePath(listOf("Sub"))))
        }
        assertEquals("/Sub/", http.next().url.encodedPath)
        runBlocking { files.announceChange(RemoteRef("a", RemotePath.ROOT)) }
        assertEquals("/", http.next().url.encodedPath)
        root.await { !it.isLoading }
        sub.await { !it.isLoading }
        assertEquals(4, http.requestCount)
    }

    // Questions

    @Test
    fun `a new password is saved once the server accepts it`() {
        save(user = "me", password = "old")
        http.serve { if (it.headers["Authorization"] == Credentials.basic("you", "new")) rootPage else passwordNeeded }
        val viewModel = open()
        fun awaitQuestion() = viewModel.await { it.question != null }.question as ConnectionResult.EnterPassword
        val question = awaitQuestion()
        assertTrue(question.wasRefused)
        assertEquals("me", question.attempt.user)

        viewModel.enterPassword("you", "wrong")
        assertTrue(awaitQuestion().wasRefused)
        assertEquals("old", runBlocking { passwords.find("a") })

        viewModel.enterPassword("you", "new")
        assertNull(viewModel.awaitLoaded().failure)
        assertEquals("new", runBlocking { passwords.find("a") })
        assertEquals("you", runBlocking { servers.find("a") }?.user)
    }

    @Test
    fun `a dismissed password question returns when trying again`() {
        save(user = "me")
        http.serve { passwordNeeded }
        val viewModel = open()
        val question = viewModel.await { it.question != null }.question as ConnectionResult.EnterPassword
        assertFalse("Nothing was refused, because there is no password", question.wasRefused)
        viewModel.dismissQuestion()
        assertNotNull(viewModel.awaitFailure().failure)
        viewModel.refresh()
        viewModel.await { it.question != null }
    }

    @Test
    fun `a server that moved to HTTPS is updated only when asked`() {
        save(user = "me", password = "secret")
        http.serve { redirect(https.url("/").toString(), 301) }
        https.serve { if (it.headers["Authorization"] == null) passwordNeeded else rootPage }
        val viewModel = open()
        assertEquals(ServerError.NowUsesHttps(https.address().copy(host = http.hostName)), viewModel.awaitFailure().failure?.error)
        assertEquals(0, https.requestCount)

        viewModel.updateToHttps()
        assertTrue(viewModel.await { it.question != null }.question is ConnectionResult.ApproveCertificate)
        assertEquals(http.address(), runBlocking { servers.find("a") }?.address)

        viewModel.accept()
        val state = viewModel.await { it.page != null && !it.isLoading }
        assertNull(state.failure)
        val saved = requireNotNull(runBlocking { servers.find("a") })
        assertEquals(https.address(), saved.address)
        assertEquals(certificate.approved(), saved.approvedCertificate)
        assertNull("The first request has no password", https.next().headers["Authorization"])
    }

    @Test
    fun `a changed certificate is asked about`() {
        save(https, approved = HeldCertificate.Builder().build().approved())
        https.serve { rootPage }
        val viewModel = open()
        val question = viewModel.await { it.question != null }.question as ConnectionResult.ApproveCertificate
        assertTrue(question.problem is ServerError.ChangedCertificate)
        assertEquals(0, https.requestCount)
        viewModel.accept()
        viewModel.awaitLoaded()
        assertEquals(certificate.approved(), runBlocking { servers.find("a") }?.approvedCertificate)
    }
}
